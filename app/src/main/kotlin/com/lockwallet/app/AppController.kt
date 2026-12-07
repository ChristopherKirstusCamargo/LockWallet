package com.lockwallet.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lockwallet.app.ui.S
import com.lockwallet.custody.local.CustodyException
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.KekTicket
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.PinVerification
import com.lockwallet.custody.local.UnlockResult
import com.lockwallet.custody.local.UnlockedWallet
import com.lockwallet.custody.local.api.RecoveryException
import com.lockwallet.custody.local.api.CustodyProviderId
import com.lockwallet.custody.local.api.WalletInfo
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.AccountProfile
import com.lockwallet.custody.local.material.DiscoveredAccount
import com.lockwallet.custody.local.material.MaterialException
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.material.QuizQuestion
import com.lockwallet.custody.local.storage.WalletState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.price.PriceState

enum class FlowMode { CREATE, RESTORE }
enum class RestoreKind { PHRASE, LWRP, PRIVATE_KEY, KEYPAIR_JSON }

/** What an Authorize screen unlocks the vault for. */
sealed interface AuthPurpose {
    /** Verify the PIN of the existing vault, then seal the draft. */
    data object SealDraft : AuthPurpose
    data class RevealPhrase(val walletId: String) : AuthPurpose
    data class ExportLwrp(val walletId: String) : AuthPurpose
    data class AddAccount(val walletId: String) : AuthPurpose
    /** Sign the prepared transaction shown on the Review screen (exact bytes, bound by hash). */
    data class Sign(val walletId: String) : AuthPurpose
    /** Open the PIN-authorized Default Ring session. */
    data class PrivacyOpen(val walletId: String) : AuthPurpose
    /** Re-authorize the exact prepared Default Ring message for signing. */
    data class PrivacySign(val walletId: String) : AuthPurpose
    /** Delete a local wallet: PIN only, never biometrics (not in [biometricAllowed]). */
    data class DeleteWallet(val walletId: String) : AuthPurpose
    /**
     * Remove a quarantined wallet entry: PIN only, never biometrics. The PIN session that authorizes
     * it belongs to any *other* active wallet of the vault (a quarantined wallet cannot be unlocked
     * itself); when no active wallet is left the removal goes direct (see [AppController.removeQuarantined]).
     */
    data class RemoveQuarantined(val walletId: String) : AuthPurpose
    /** Turn on biometric unlock: needs the PIN right now (ADR 0021). */
    data object EnableBiometric : AuthPurpose
    /** H-01: migrate a legacy PIN_ONLY vault to a per-use BIOMETRIC_STRONG KEK. Needs the PIN right now. */
    data object MigrateKek : AuthPurpose
    /** Lengthen the max time without the PIN (shortening needs no PIN). PIN only — never biometrics. */
    data class SetBioWindow(val hours: Int) : AuthPurpose
    /** Loosen a send protection (Ajustes > Segurança). PIN only; the change itself waits 24 h where it applies. */
    data class LoosenPolicy(val change: PolicyChange) : AuthPurpose
    /** Open Envio Relâmpago settings: requires PIN + Biometric (when device supports biometrics). */
    data object OpenLightningSettings : AuthPurpose
    /** Register a new trusted address in Envio Relâmpago: PIN + Biometric + 1h cooldown.
     *  [networkMs] carries the dual-endpoint verified network time captured at validation so the
     *  save after authentication survives a transient RPC failure without weakening the anchor. */
    data class AddLightningAddress(val address: String, val label: String, val networkMs: Long = 0L) : AuthPurpose
    /** Rename a trusted address in Envio Relâmpago: PIN + Biometric. */
    data class RenameLightningAddress(val address: String, val label: String) : AuthPurpose
    /** Remove a trusted address in Envio Relâmpago: PIN + Biometric. */
    data class RemoveLightningAddress(val address: String) : AuthPurpose
    /** Change Envio Relâmpago multiplier (2x..5x): PIN + Biometric. */
    data class SetLightningMultiplier(val multiplier: com.lockwallet.data.rpc.LightningMultiplier) : AuthPurpose
    /** Sign a prepared Envio Relâmpago transfer with a PIN session (0.5 SOL cap per transfer applies in both modes). */
    data class LightningSign(val walletId: String) : AuthPurpose
    /** V-02 CTSW (red team 5.6.0, nota 7,2): the contact book IS a send protection — creating, renaming or
     *  removing a contact changes where money can go, so it always requires the PIN, exactly like loosening
     *  any other protection (a biometric view session must never rewrite the address book). */
    data class AddContact(val address: String, val name: String) : AuthPurpose
    /** Renaming a contact re-arms its 24 h "fresh contact" window. PIN only — never biometrics. */
    data class RenameContact(val address: String, val name: String) : AuthPurpose
    /** Removing a contact only tightens the policy, but still requires the PIN so a brief unlocked moment
     *  cannot silently delete the address a user was trained to trust. */
    data class RemoveContact(val address: String) : AuthPurpose
}

/** Send-protection changes that weaken the policy and therefore need the PIN first. */
sealed interface PolicyChange {
    data object AllowlistOff : PolicyChange
    /** Raise or remove (0) the daily SOL limit, in lamports. */
    data class Limit(val lamports: Long) : PolicyChange
    data object ConfirmNewOff : PolicyChange
    /** Raise (or set the first) per-mint daily token cap, in native token units (M-15). */
    data class TokenLimit(val mint: String, val units: Long) : PolicyChange
}

/** Biometrics replace the PIN only for view unlock; every explicit authorization purpose requires the PIN. */
fun AuthPurpose?.biometricAllowed(): Boolean = this == null

/** Envio Relâmpago administrative purposes: they hop from the (authorized) Lightning settings screen to the
 *  Authorize screen and back, so the settings session must survive the round trip (§3.1–3.3). */
fun AuthPurpose?.isLightningAdminPurpose(): Boolean =
    this is AuthPurpose.OpenLightningSettings ||
        this is AuthPurpose.AddLightningAddress ||
        this is AuthPurpose.RenameLightningAddress ||
        this is AuthPurpose.RemoveLightningAddress ||
        this is AuthPurpose.SetLightningMultiplier

enum class Tab { HOME, STAKE, PRIVACY, SETTINGS }

sealed interface Screen {
    data object Home : Screen
    data object Receive : Screen
    data object Lock : Screen
    data object SecurityCenter : Screen
    data object Length : Screen
    data object Warning : Screen
    data object ShowPhrase : Screen
    data object Quiz : Screen
    data object RestoreMethod : Screen
    data class RestoreInput(val kind: RestoreKind) : Screen
    data object Name : Screen
    data object PinCreate : Screen
    data object BioChoice : Screen
    data class Authorize(val purpose: AuthPurpose) : Screen
    data class Detail(val walletId: String) : Screen
    data class Reveal(val walletId: String) : Screen
    data class Export(val walletId: String) : Screen
    /** Send SOL ([tokenAccount] null) or the token held in [tokenAccount]. */
    data class Send(val tokenAccount: String? = null) : Screen
    /** Envio Relâmpago (Carga Rápida) — trusted recipients only. */
    data object LightningSend : Screen
    data object Review : Screen
    /** M-24: Envio Relâmpago review — the same evidence as the traditional Review (decoded ops,
     *  simulation, binding hash, analyzer warnings) before the biometric/PIN authorization. */
    data object LightningReview : Screen
    data object Privacy : Screen
    data class TxStatus(val signature: String) : Screen
    data object Network : Screen
    data class Token(val account: String) : Screen
    data object StakeNew : Screen
    data class StakeAccount(val address: String) : Screen
    /** Address book (Ajustes > Segurança). */
    data object Contacts : Screen
    /** One group of Ajustes, opened from the main list. */
    data class Settings(val section: SettingsSection) : Screen
}

enum class SettingsSection { SECURITY, LIGHTNING, CURRENCY, PRIVACY, WALLETS, APPEARANCE, ABOUT }

/** In-progress create/restore. Holds secret material only until sealed or discarded. */
class Draft(val mode: FlowMode) {
    var words: Int = 12
    var material: PendingMaterial? = null
    var quiz: List<QuizQuestion> = emptyList()
    var account: DiscoveredAccount? = null
    var name: String = ""
    var newPin: CharArray? = null

    /**
     * M-31: quiz brute-force guard. Guessing 3 questions × 4 options is 1/64 per try, so unlimited
     * retries would pass by chance (~64 tries expected). Consecutive failures therefore lock the quiz
     * with an escalating delay (elapsed-realtime clock, so the device clock cannot shorten it). The
     * guard lives on the draft: discarding it generates a *new* phrase, so resetting the counter there
     * cannot help guess the old quiz. A passed quiz resets the counter.
     */
    var quizFailures: Int = 0
        private set
    var quizLockedUntilElapsedMs: Long = 0L
        private set

    fun quizLocked(nowElapsedMs: Long): Boolean = nowElapsedMs < quizLockedUntilElapsedMs

    fun recordQuizFailure(nowElapsedMs: Long) {
        quizFailures++
        val delayMs = when {
            quizFailures < QUIZ_FREE_FAILURES -> 0L
            quizFailures == QUIZ_FREE_FAILURES -> 30_000L
            quizFailures == QUIZ_FREE_FAILURES + 1 -> 60_000L
            quizFailures == QUIZ_FREE_FAILURES + 2 -> 300_000L
            else -> 900_000L
        }
        quizLockedUntilElapsedMs = if (delayMs > 0L) nowElapsedMs + delayMs else 0L
        quiz.forEach { it.wipe() }
        quiz = emptyList()
    }

    fun resetQuizFailures() {
        quizFailures = 0
        quizLockedUntilElapsedMs = 0L
    }

    fun discard() {
        material?.close(); material = null
        quiz.forEach { it.wipe() }; quiz = emptyList()
        newPin?.fill('\u0000'); newPin = null
        resetQuizFailures()
    }

    companion object {
        /** Wrong answers before any lockout. */
        const val QUIZ_FREE_FAILURES = 3
    }
}

/** L-53: the LWRP export filename is a fixed generic name. The wallet display name is personal metadata
 *  (it used to be embedded in the filename and leaked to the destination directory / cloud backups). */
internal fun lwrpExportFileName(): String = "lock-wallet-backup.lwrp"

/** Opened wallet handed to a screen (reveal/export). The screen closes it. */
class OpenedSession(val session: UnlockedWallet)

/**
 * Single-activity state machine. All custody calls run on Dispatchers.Default; the UI only sees public
 * data, display CharArrays and opaque tickets. Leaving the app (onStop) locks and discards every secret.
 */
class AppController(
    val provider: LocalSecureProvider,
    val capabilities: DeviceSecurityCapabilityManager,
    internal val scope: CoroutineScope,
    val prefs: Prefs,
    private val price: PriceService?,
    private val biometric: suspend (Cipher, String) -> Boolean,
    /** Null = offline (tests): every chain call reports "sem conexão"; nothing is invented. */
    transport: com.lockwallet.data.rpc.RpcTransport? = null,
    dataDir: java.io.File? = null,
) {
    /** Requests a runtime permission at use time (camera). Installed by MainActivity. */
    var permissionRunner: (suspend (String) -> Boolean)? = null

    val chain = ChainModel(this, prefs, transport, dataDir)

    /** Length is persisted with the vault and read from the registry; six is the legacy default. */
    val pinLength: Int get() = runCatching { provider.pinLength() }.getOrDefault(6)

    var tab by mutableStateOf(Tab.HOME)
    /** Home: 0 = Tokens, 1 = Atividade. */
    var homeSegment by mutableStateOf(0)
    /** Open the QR scanner as soon as the Send screen appears (home scan shortcut). */
    var scanOnOpen = false
    /** True between onStart and onStop: price polling only runs while visible. */
    var foreground by mutableStateOf(true)
    var priceState by mutableStateOf<PriceState>(PriceState.Loading)
    var priceEnabled by mutableStateOf(prefs.priceEnabled)
    var fiat by mutableStateOf(prefs.fiat)

    /** One poll (off the main thread). Never fabricates: failures keep the last real quote, labelled by age. */
    suspend fun pollPrice() {
        val svc = price ?: run { priceState = PriceState.Unavailable; return }
        priceState = withContext(Dispatchers.IO) { svc.refresh() }
    }
    fun tickPrice() { price?.let { priceState = it.state() } }

    fun setDarkTheme(dark: Boolean) { prefs.dark = dark; com.lockwallet.app.ui.C.dark = dark }
    fun setPriceOn(on: Boolean) { prefs.priceEnabled = on; priceEnabled = on; if (!on) priceState = PriceState.Unavailable }
    fun setFiatPref(f: Fiat) { prefs.fiat = f; fiat = f }
    var hideBalance by mutableStateOf(prefs.hideBalance)
        private set
    fun setHideBalancePref(on: Boolean) { prefs.hideBalance = on; hideBalance = on }

    var balanceInSol by mutableStateOf(prefs.balanceInSol)
        private set
    fun setBalanceInSolPref(on: Boolean) { prefs.balanceInSol = on; balanceInSol = on }
    fun toggleBalanceUnit() = setBalanceInSolPref(!balanceInSol)

    var animations by mutableStateOf(prefs.animations)
        private set
    var compactAmounts by mutableStateOf(prefs.compactAmounts)
        private set
    var languageTag by mutableStateOf(prefs.languageTag)
        private set
    init {
        com.lockwallet.app.ui.Compact.enabled = prefs.compactAmounts
        if (prefs.languageTag != null) com.lockwallet.app.ui.I18n.applyLanguage(prefs.languageTag, null)
    }
    fun setCompactAmountsPref(on: Boolean) { prefs.compactAmounts = on; compactAmounts = on; com.lockwallet.app.ui.Compact.enabled = on }
    fun setAnimationsPref(on: Boolean) { prefs.animations = on; animations = on; com.lockwallet.app.ui.Motion.enabled = on }
    fun setLanguagePref(tag: String?, context: android.content.Context? = null) {
        val normalized = com.lockwallet.app.ui.AppLanguage.fromTag(tag)?.tag
        prefs.languageTag = normalized
        languageTag = normalized
        com.lockwallet.app.ui.I18n.applyLanguage(normalized, context)
    }

    /** Optional contextual biometric authenticator wired by MainActivity (passes recipient & amount into PromptInfo). */
    var biometricWithContext: (suspend (Cipher, String, String, String?) -> Boolean)? = null
    /** Recorded last contextual prompt subtitle/description for Envio Relâmpago (verified in tests). */
    var lastLightningPromptContext: Pair<String, String>? = null
        internal set

    var profilePhotoRevision by mutableStateOf(0)
        private set
    var pendingProfilePhoto by mutableStateOf<Pair<String, ByteArray>?>(null)
        private set

    fun profilePhotoPath(walletId: String): String? = prefs.profilePhotos.path(walletId)

    /** Normalize an untrusted image before preview; raw input bytes are wiped after processing. */
    fun prepareProfilePhoto(walletId: String, source: ByteArray) {
        if (busy) { source.fill(0); return }
        val requestEpoch = lifecycleEpoch
        launchOp {
            try {
                val normalized = io { prefs.profilePhotos.prepare(source) }
                if (requestEpoch != lifecycleEpoch) {
                    normalized.fill(0)
                    return@launchOp
                }
                discardPendingProfilePhoto()
                pendingProfilePhoto = walletId to normalized
            } finally {
                source.fill(0)
            }
        }
    }

    fun savePendingProfilePhoto(walletId: String) {
        val pending = pendingProfilePhoto?.takeIf { it.first == walletId } ?: return
        if (busy) return
        val bytes = pending.second.copyOf()
        launchOp {
            try {
                io { prefs.profilePhotos.savePrepared(walletId, bytes) }
                profilePhotoRevision++
            } finally {
                bytes.fill(0)
                pending.second.fill(0)
                if (pendingProfilePhoto?.second === pending.second) pendingProfilePhoto = null
            }
        }
    }

    fun discardPendingProfilePhoto() {
        pendingProfilePhoto?.second?.fill(0)
        pendingProfilePhoto = null
    }

    fun removeProfilePhoto(walletId: String) {
        if (busy) return
        launchOp {
            io { prefs.profilePhotos.remove(walletId) }
            profilePhotoRevision++
        }
    }
    var haptics by mutableStateOf(prefs.haptics)
        private set
    fun setHapticsPref(on: Boolean) { prefs.haptics = on; haptics = on }
    var backedUp by mutableStateOf(prefs.backedUp)
        private set
    /** True when this wallet has no recovery outside this device yet (imported key without a verified LWRP export). */
    fun needsBackup(w: WalletInfo): Boolean =
        w.state == WalletState.ACTIVE && !w.isMnemonic && w.provider == CustodyProviderId.LOCAL_SECURE && w.id !in backedUp

    var screen by mutableStateOf<Screen>(Screen.Home)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var wallets by mutableStateOf<List<WalletInfo>>(emptyList())
    var unlocked by mutableStateOf(false)
    /**
     * Set while the system document picker / permission dialog / OS installer screen is in front, so onStop does
     * not lock mid-export/import. V-05 EXTU (red team 5.6.0, nota 7,8): the two update-flow buttons raised this
     * flag and nothing cleared it on return, so one cancelled install left the wallet forever without background
     * or inactivity locking. Now the raise time is tracked: [onResume] always drops the flag (any external screen
     * is over once we are back) and [checkIdle] stops honouring it after [EXTERNAL_PICKER_STALE_MS] in the
     * foreground — a stuck flag can never disable locking indefinitely.
     *
     * H-04 (audit 5.12.0): that was not enough. [checkIdle] only runs in the foreground, so a flag raised and
     * then abandoned (Home / app switch while the picker is up) was never re-evaluated: the vault sat unlocked
     * in the background past the ceiling and reopening the app days later resumed the live session without a
     * PIN, with `pendingExport` (LWRP bytes + password) still in memory. Two nets now close it, mirroring the
     * `authPromptActive` watchdog: raising the flag starts a watchdog [Job] that locks the vault ([lockNow],
     * which wipes `pendingExport` via [clearExport]) once the flag has been up for [EXTERNAL_PICKER_STALE_MS],
     * even off-screen; and [onResume] locks immediately if it finds a stale flag, so a return after the ceiling
     * never renders unlocked content. The lock only fires for a live unlocked session: with no vault yet (e.g.
     * restore-from-file during onboarding) there is nothing to lock and [lockNow] would discard the in-progress
     * restore draft, so the watchdog then only drops the flag.
     */
    @Volatile private var externalPickerFlag = false
    @Volatile private var externalPickerSinceMs = 0L
    private var externalPickerWatchdog: kotlinx.coroutines.Job? = null
    var externalPicker: Boolean
        get() = externalPickerFlag
        set(value) {
            externalPickerWatchdog?.cancel(); externalPickerWatchdog = null
            externalPickerFlag = value
            if (value) {
                externalPickerSinceMs = android.os.SystemClock.elapsedRealtime()
                val delayMs = externalPickerWatchdogMs
                externalPickerWatchdog = scope.launch {
                    kotlinx.coroutines.delay(delayMs)
                    if (externalPickerFlag) {
                        externalPickerFlag = false
                        if (vaultPresent && unlocked) lockNow()
                    }
                }
            }
        }
    /** Whether Window.setHideOverlayWindows took effect (shown in the Security Center). */
    var overlaysHidden = true
    var draft: Draft? = null
    var opened: OpenedSession? = null
    /** Encrypted LWRP bytes awaiting a destination (not secret). Password kept only until verification. */
    var pendingExport: Pair<ByteArray, CharArray>? = null
    /** Changes on every lock so late authentication results cannot restore an obsolete session. */
    private var lifecycleEpoch: Long = 0L
    /**
     * Read-only view of [lifecycleEpoch] for ops that suspend (M-12): capture it before the first
     * suspension and abort if it moved — a move means [lockNow] ran while the op was in flight.
     * Only [lockNow] bumps the epoch, so this also subsumes a [locked] recheck.
     */
    internal val lifecycleEpochSnapshot: Long get() = lifecycleEpoch

    fun start() {
        refresh()
        screen = if (hasVault()) Screen.Lock else Screen.Home
    }

    fun hasVault(): Boolean = runCatching { provider.hasVault() }.getOrDefault(false)


    /** True when a vault exists on this device (snapshot, refreshed with the wallet list). Drives the lock gate. */
    var vaultPresent by mutableStateOf(false)
        private set
    /** Locked = a vault exists and no session is open. While locked only the lock screen and the Security Center render. */
    val locked: Boolean get() = vaultPresent && !unlocked

    /** Biometric unlock state (refreshed with the wallet list; the custody gate is authoritative). */
    var bioEnabled by mutableStateOf(false)
        private set
    var bioReady by mutableStateOf(false)
        private set
    /** While checking the current device policy, never offer a possibly stale biometric unlock. */
    var biometricPolicyRefreshing by mutableStateOf(false)
        private set
    private var biometricRefreshGeneration = 0L

    /** Manual emergency lockdown suppresses biometrics while its PIN-only policy is persisted. */
    private var manualLockPersisting = false
    private var manualLockFailClosed = false
    var finalizingManualLock by mutableStateOf(false)
        private set
    val canUseBiometric: Boolean get() =
        bioReady && !biometricPolicyRefreshing && !finalizingManualLock && !manualLockFailClosed

    /** The photo picker returns to this wallet's profile only after fresh authentication. */
    var profilePhotoReturnWalletId: String? = null
        internal set

    /** Durable KDF status is derived from each authenticated local envelope, not a transient UI flag. */
    var legacyKdfWalletCount by mutableStateOf(-1)
        private set
    var legacyKekPinOnly by mutableStateOf(false)
        private set
    /** A legacy PIN_ONLY vault can be migrated to a per-use biometric KEK right now (all envelopes v2, no upgrade pending). */
    var kekMigrationAvailable by mutableStateOf(false)
        private set
    var migrationWarning by mutableStateOf<String?>(null)
        private set

    /**
     * M-03: true when the vault KEK lives in a software-only Keystore (no StrongBox/TEE). The level is
     * read back from KeyInfo on every refresh, so a vault created (or restored) on such a device is
     * flagged on the Home screen instead of being silently accepted as hardware-backed.
     */
    var vaultKeySoftware by mutableStateOf(false)
        private set

    fun refreshKdfMigrationStatus() {
        scope.launch {
            val (count, pinOnlyKek, kekAvailable) = io {
                Triple(
                    runCatching { provider.legacyKdfWalletCount() }.getOrDefault(-1),
                    runCatching {
                        provider.vaultAuthMode() == com.lockwallet.custody.local.keystore.AuthMode.PIN_ONLY
                    }.getOrDefault(false),
                    runCatching { provider.kekMigrationAvailable() }.getOrDefault(false),
                )
            }
            legacyKdfWalletCount = count
            legacyKekPinOnly = pinOnlyKek
            kekMigrationAvailable = kekAvailable
            if (count == 0) migrationWarning = null
        }
    }

    /** A BIOMETRIC_STRONG sensor with an enrolled biometric exists (the toggle is only offered then). */
    val bioCapable: Boolean get() = runCatching { capabilities.biometricAvailability() == com.lockwallet.custody.local.BiometricAvailability.AVAILABLE }.getOrDefault(false)

    /** Keystore lookups + HMAC check run off the main thread (no jank/ANR on slow keystores). */
    fun refreshBiometric() {
        val generation = ++biometricRefreshGeneration
        biometricPolicyRefreshing = true
        scope.launch {
            try {
                val (on, ready, window) = io {
                    val on = runCatching { provider.biometricEnabled() }.getOrDefault(false)
                    val ready = on && runCatching {
                        provider.biometricGate() == com.lockwallet.custody.local.bio.BioGate.READY
                    }.getOrDefault(false)
                    Triple(on, ready, if (on) provider.biometricWindowHours() else null)
                }
                if (generation != biometricRefreshGeneration) return@launch
                bioWindowHours = window
                bioEnabled = on
                bioReady = ready
            } catch (_: Exception) {
                if (generation == biometricRefreshGeneration) bioReady = false
            } finally {
                if (generation == biometricRefreshGeneration) biometricPolicyRefreshing = false
            }
        }
    }

    fun refresh() {
        vaultPresent = hasVault()
        refreshBiometric()
        refreshKdfMigrationStatus()
        scope.launch {
            vaultKeySoftware = io {
                runCatching { provider.keySecurityLevel() }.getOrNull() ==
                    com.lockwallet.custody.local.keystore.KeySecurityLevel.SOFTWARE
            }
        }
        val local = try { provider.wallets() } catch (e: CustodyException) { error = S.reason(e.reason); emptyList() }
        wallets = local
    }

    /** CAMERA is requested only here, when the user taps "Ler QR" (never at install or start). */
    fun requestCamera(onGranted: () -> Unit) {
        scope.launch {
            val ok = permissionRunner?.invoke(android.Manifest.permission.CAMERA) == true
            if (ok) onGranted() else error = S.CAMERA_DENIED
        }
    }

    /** True only after explicit PIN+biometric authorization for Envio Relâmpago settings; cleared on lock/leave. */
    var lightningSettingsAuthorized by mutableStateOf(false)
        private set

    /** Address/label of the last add attempt, so a failed save after authentication does not wipe the form. */
    var pendingLightningForm by mutableStateOf<Pair<String, String>?>(null)
        internal set

    fun openLightningSettings() {
        error = null
        chain.notice = null
        lightningSettingsAuthorized = false
        go(Screen.Authorize(AuthPurpose.OpenLightningSettings))
    }

    fun requestAddLightningAddress(address: String, label: String) = launchOp {
        val netMs = chain.validateNewLightningAddress(address, label)
        pendingLightningForm = address.trim() to label.trim()
        go(Screen.Authorize(AuthPurpose.AddLightningAddress(address.trim(), label.trim(), netMs)))
    }

    fun requestRenameLightningAddress(address: String, label: String) = launchOp {
        chain.validateLightningLabel(label)
        go(Screen.Authorize(AuthPurpose.RenameLightningAddress(address, label.trim())))
    }

    fun requestRemoveLightningAddress(address: String) {
        error = null
        go(Screen.Authorize(AuthPurpose.RemoveLightningAddress(address)))
    }

    fun requestSetLightningMultiplier(m: com.lockwallet.data.rpc.LightningMultiplier) {
        error = null
        go(Screen.Authorize(AuthPurpose.SetLightningMultiplier(m)))
    }

    /**
     * Persists a new Envio Relâmpago multiplier inside an already-authorized Lightning settings session
     * (PIN + Biometric already verified on entry) without navigating away or clearing authorization (§3.1–3.3).
     */
    fun setLightningMultiplierInSettings(m: com.lockwallet.data.rpc.LightningMultiplier) {
        if (!lightningSettingsAuthorized) {
            requestSetLightningMultiplier(m)
            return
        }
        launchOp {
            io { chain.applyLightningMultiplier(m) }
            chain.refreshLightningAllEstimates(chain.lightningSelectedDest)
        }
    }

    /** True when Envio Relâmpago can authorize transfers directly via hardware-backed biometrics (no PIN per tx; each transfer still capped at 0.5 SOL). */
    val lightningBiometricReady: Boolean get() = bioCapable && bioEnabled && canUseBiometric

    fun authorizeLightningSend() {
        launchOp { authorizeLightningSendInOp() }
    }

    internal suspend fun authorizeLightningSendInOp() {
        // M-12: never prompt for biometrics (or navigate to the PIN screen) after the vault locked.
        // A stale authorize call must not resurrect a send over the lock screen.
        if (locked) {
            error = "Sessão encerrada por segurança. Confirme de novo."
            return
        }
        val w = chain.wallet() ?: run { error = S.NO_WALLET; return }
        val p = chain.lightningPrepared ?: run { error = "Prepare a transferência antes de confirmar."; return }
        if (!p.signable || p.intent.wallet != w.address) {
            error = "Transferência não autorizável."
            return
        }
        if (lightningBiometricReady) {
            authorizeLightningWithBiometric(w.id)
        } else {
            // Device without usable biometrics: PIN confirmation required on every transfer (0.5 SOL hard cap).
            go(Screen.Authorize(AuthPurpose.LightningSign(w.id)))
        }
    }

    private suspend fun authorizeLightningWithBiometric(walletId: String) {
        val p = chain.lightningPrepared ?: run { error = "Prepare a transferência antes de confirmar."; return }
        val dest = chain.lightningSelectedDest ?: run { error = "Destinatário inválido."; return }
        val trusted = chain.lightningPolicy.trustedAddress(dest) ?: run { error = "O destinatário não consta nos Endereços confiáveis."; return }
        val amountLamports = p.intent.amountUnits ?: 0L
        val feeLamports = p.feeLamports ?: 0L
        val promptSub = "${com.lockwallet.app.ui.Fmt.sol(amountLamports)} SOL → ${trusted.label}"
        // H-07: Lightning has no Review screen, so the single-source warning must be inside the
        // biometric prompt itself — this is the last text the user reads before authenticating.
        // H-08: the lookalike warning (already shown and acknowledged on the send screen) is repeated
        // in the biometric prompt — the last approval gesture — so it is in front of the user at signing time.
        val verifiedWarning = chain.lightningVerifiedWarning
        val lookalikeWarning = chain.lightningDestWarnings.firstOrNull()
            ?.takeIf { chain.lightningDestChecksAddress == dest }
        val promptDesc = "${com.lockwallet.app.ui.groupedAddress(dest)}\nTaxa: ${com.lockwallet.app.ui.Fmt.sol(feeLamports)} SOL" +
            (verifiedWarning?.let { "\n$it" } ?: "") +
            (lookalikeWarning?.let { "\n$it" } ?: "")
        lastLightningPromptContext = promptSub to promptDesc
        val requestEpoch = lifecycleEpoch
        val t = try {
            io { provider.beginBiometricUnlock(walletId) }
        } catch (e: CustodyException) {
            refreshBiometric()
            when (e.reason) {
                CustodyException.Reason.BIO_INVALIDATED -> error = S.BIO_INVALIDATED
                CustodyException.Reason.BIO_PIN_REQUIRED, CustodyException.Reason.BIO_NOT_ENROLLED -> {
                    error = "Biometria indisponível agora. Confirme com PIN (limite de 0,5 SOL)."
                }
                else -> throw e
            }
            return
        }
        val approved = biometricWithContext?.invoke(t.cipher, S.PROMPT_LIGHTNING_SEND, promptSub, promptDesc)
            ?: biometric(t.cipher, S.PROMPT_LIGHTNING_SEND)
        if (!approved) {
            error = S.BIO_CANCELLED
            return
        }
        val session = try {
            io { provider.completeBiometricUnlock(t) }
        } catch (e: CustodyException) {
            refreshBiometric()
            error = S.reason(e.reason)
            return
        }
        if (requestEpoch != lifecycleEpoch) {
            session.close()
            return
        }
        chain.signLightningAndSubmit(session, pinOnlyMode = false)
    }

    fun go(s: Screen) {
        error = null
        // A Lightning admin hop (add/rename/remove/multiplier) leaves the authorized settings session intact:
        // it returns to Settings(LIGHTNING) right after the PIN+bio confirmation. Clearing the flag here made the
        // still-composed settings screen re-issue openLightningSettings() mid-transition, silently replacing the
        // pending purpose (the “asks PIN+biometrics forever and never saves” loop).
        val lightningAdminHop = s is Screen.Authorize && s.purpose.isLightningAdminPurpose()
        if (!lightningAdminHop && (s !is Screen.Settings || s.section != SettingsSection.LIGHTNING)) {
            lightningSettingsAuthorized = false
        }
        if (s is Screen.Authorize || s is Screen.Lock) bioAutoPrompted = false
        val isPhraseScreen = s == Screen.ShowPhrase || s == Screen.Quiz || s is Screen.Reveal || s is Screen.RestoreInput
        // L-48: the 10-minute phrase ceiling runs per phrase-display session, not per visit: navigating
        // between phrase screens (ShowPhrase <-> Quiz) must not restart it. Leaving phrase screens
        // entirely (a non-phrase destination) resets it for the next session.
        phraseScreenEnteredAtMs = if (isPhraseScreen) {
            if (phraseScreenEnteredAtMs == 0L) android.os.SystemClock.elapsedRealtime() else phraseScreenEnteredAtMs
        } else 0L
        screen = s
    }

    /** RF-01 (audit 5.9.0): going home must not carry the pending export secrets (password + LWRP bytes). */
    fun home() { discardDraft(); closeOpened(); clearExport(); chain.leavePrivacy(); chain.cancelLightning(); chain.discardPrepared(); lightningSettingsAuthorized = false; go(Screen.Home); refresh() }

    fun lockNow() {
        lifecycleEpoch++
        lightningSettingsAuthorized = false
        discardDraft(); closeOpened(); clearExport(); discardPendingProfilePhoto()
        chain.onLock()
        unlocked = false
        bioAutoPrompted = false
        refresh()
        screen = if (hasVault()) Screen.Lock else Screen.Home
    }

    /**
     * “Bloquear agora” is an explicit emergency action: the session closes immediately and the
     * authenticated biometric policy is changed to PIN-only until the next correct PIN.
     * Bounds the wait on any in-flight operation (BF-11) and fails closed until persisted.
     */
    private fun lockAndRequirePin() {
        if (manualLockPersisting) return
        manualLockPersisting = true
        finalizingManualLock = true
        manualLockFailClosed = true
        bioReady = false
        lockNow()
        scope.launch {
            try {
                kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                    while (busy) kotlinx.coroutines.delay(16)
                }
                io { provider.biometricLockdown() }
                manualLockFailClosed = false
            } catch (_: Exception) {
                // Fail closed in this process even if a subsequent gate refresh still reports READY.
                manualLockFailClosed = true
                bioReady = false
                error = "Não foi possível gravar o bloqueio biométrico. A carteira permanece bloqueada nesta sessão."
            } finally {
                manualLockPersisting = false
                finalizingManualLock = false
                refreshBiometric()
            }
        }
    }

    /**
     * Leaving the foreground always ends the in-memory session. It does not alter the biometric policy:
     * on return, the Lock screen requests fresh authentication. A READY biometric gate can unlock the
     * view; otherwise the existing custody policy requires the PIN.
     */
    private fun lockForBackground() {
        if (externalPicker) return
        // onPause and onStop can both arrive for one transition; avoid repeated invalidation.
        if (locked && !busy) {
            bioAutoPrompted = false
            return
        }
        lockNow()
    }

    var idleLockMinutes by mutableStateOf(prefs.idleLockMinutes)
        private set
    fun setIdleLockPref(min: Int) { prefs.idleLockMinutes = min; idleLockMinutes = min; touch() }
    @Volatile private var lastInteraction = android.os.SystemClock.elapsedRealtime()
    @Volatile private var phraseScreenEnteredAtMs = 0L
    /** Any real touch or key on the window. */
    fun touch() { lastInteraction = android.os.SystemClock.elapsedRealtime() }
    /**
     * Inactivity lock: an unlocked wallet left untouched in the foreground for [idleLockMinutes] locks exactly as when
     * leaving the app. Never interrupts an operation in flight (signing, sealing) or the system pickers.
     */
    fun checkIdle(now: Long = android.os.SystemClock.elapsedRealtime()) {
        // V-05 EXTU safety net: a real picker/installer pauses the activity, so a flag still raised while we
        // remain in the foreground for minutes is stale (ROM quirk or a flow that never launched). Stop
        // honouring it: the inactivity lock must stay able to fire.
        if (externalPicker && now - externalPickerSinceMs > EXTERNAL_PICKER_STALE_MS) externalPicker = false
        if (!foreground || locked || busy || externalPicker) return
        val s = screen
        val isPhraseScreen = s == Screen.ShowPhrase || s == Screen.Quiz || s is Screen.Reveal || s is Screen.RestoreInput
        if (isPhraseScreen) {
            if (phraseScreenEnteredAtMs == 0L) phraseScreenEnteredAtMs = now
            // H-05: the configured idle lock also bounds phrase screens. The 10 min ceiling is a
            // *grace* for copying the phrase by hand, never a floor: the effective limit is the
            // smaller of the configured idle lock and the ceiling, measured from entering the
            // phrase screen. The poll loop must never renew this timer (no touch() here): only
            // real physical input renews lastInteraction (MainActivity.dispatchTouchEvent).
            val phraseLimitMs = minOf(idleLockMinutes * 60_000L, PHRASE_MAX_IDLE_MS)
            if (now - phraseScreenEnteredAtMs >= phraseLimitMs) {
                lockNow(); touch()
            }
            return
        }
        // M-13: the idle lock below needs a vault; without one there is nothing to lock — but the phrase
        // ceiling above must still apply during the first onboarding, when no vault exists yet.
        if (!vaultPresent) return
        if (now - lastInteraction >= idleLockMinutes * 60_000L) { lockNow(); touch() }
    }

    fun onPause() { foreground = false; if (!authPromptActive) lockForBackground() }
    fun onStop() { foreground = false; if (!authPromptActive) lockForBackground() }

    /**
     * True while the app's own BiometricPrompt is on screen. On some ROMs the system prompt pauses the
     * activity; that is not a user departure, so the in-flight authorization is not invalidated.
     *
     * V-14 ARPS (red team 5.6.0, nota 5,8): if a ROM bug leaves the prompt callback undelivered and the user
     * left the app with the prompt up, nothing ever locked the vault. A watchdog now locks it after
     * [AUTH_PROMPT_BG_WATCHDOG_MS] off-screen: a late biometric success cannot restore the session because
     * lockNow() bumps [lifecycleEpoch].
     */
    @Volatile private var authPromptFlag = false
    private var authPromptWatchdog: kotlinx.coroutines.Job? = null
    var authPromptActive: Boolean
        internal set(value) {
            if (authPromptFlag == value) return
            authPromptFlag = value
            authPromptWatchdog?.cancel(); authPromptWatchdog = null
            if (value) {
                val bgDelay = authPromptBgWatchdogMs
                val maxDelay = authPromptMaxMs
                authPromptWatchdog = scope.launch {
                    val firstDelay = minOf(bgDelay, maxDelay)
                    kotlinx.coroutines.delay(firstDelay)
                    if (authPromptFlag && (!foreground || maxDelay <= bgDelay)) {
                        authPromptFlag = false
                        lockNow()
                        return@launch
                    }
                    if (maxDelay > bgDelay) {
                        kotlinx.coroutines.delay(maxDelay - bgDelay)
                        // BIO-ARPS: fire unconditionally after ceiling even if a buggy ROM suppresses onPause/onStop.
                        if (authPromptFlag) {
                            authPromptFlag = false
                            lockNow()
                        }
                    }
                }
            }
        }
        get() = authPromptFlag

    /** Called by the activity when its biometric prompt ends: if the app is no longer in the foreground
     *  (user left while the prompt was up), the vault locks now — never stays unlocked in the background. */
    fun authPromptEnded() { if (!foreground && !authPromptActive) lockForBackground() }
    fun onStart() {
        if (locked) refreshBiometric()
        foreground = true
    }
    fun onResume() {
        if (locked) refreshBiometric()
        foreground = true
        // V-05 EXTU: back from any system screen (document picker, permission dialog, OS installer)? That screen
        // is over; a flag left raised here disabled background and inactivity locking forever after a cancelled
        // update. It is always safe to drop on resume: nothing legitimately keeps an external screen "in front"
        // while our own activity is resumed, and the launcher callbacks clear it themselves anyway.
        // H-04 (audit 5.12.0): a STALE flag means the external screen was abandoned (Home / app switch) and the
        // vault sat unlocked in the background past the ceiling — the watchdog is the first net, this is the
        // second, in case its Job never fired (scope torn down, timer deferred). Dropping the flag is not enough
        // here: the session must lock before any content renders, or the app reopens days later without a PIN.
        // A fresh flag keeps the old behaviour: the in-progress flow (export/import/update) continues unlocked.
        // With no vault yet there is no session to lock and lockNow() would discard an in-progress restore
        // draft, so only a live unlocked session locks here.
        val stalePicker = externalPicker &&
            android.os.SystemClock.elapsedRealtime() - externalPickerSinceMs > externalPickerWatchdogMs
        externalPicker = false
        if (stalePicker && vaultPresent && unlocked) lockNow()
    }

    fun discardDraft() { draft?.discard(); draft = null }
    private fun closeOpened() { opened?.session?.close(); opened = null }
    /** RF-01 (audit 5.9.0): wipes the pending export secrets in place — the encrypted LWRP bytes too, not just the password. */
    fun clearExport() { pendingExport?.first?.fill(0); pendingExport?.second?.fill('\u0000'); pendingExport = null }

    internal fun launchOp(block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { block() }
            catch (e: CustodyException) { error = S.reason(e.reason) }
            catch (e: MaterialException) { error = S.material(e.error, e.wordPosition) }
            catch (e: RecoveryException) { error = S.recovery(e.reason) }
            catch (e: com.lockwallet.data.rpc.RpcException) { error = S.rpc(e) }
            catch (e: ChainModel.UserError) { error = e.message }
            catch (e: ProfilePhotoException) { error = e.message }
            catch (e: com.lockwallet.core.solana.MalformedException) { error = "Dados inválidos recebidos da rede. Nada foi assinado." }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            // Last line of defence: an unexpected answer (hostile/garbled RPC, platform quirk) must never crash the
            // wallet mid-flow. Nothing is signed on this path; the message carries no secret.
            catch (e: Exception) { error = S.UNEXPECTED }
            finally { busy = false }
        }
    }

    internal suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.Default) { block() }

    // ---------------------------------------------------------------- create / restore

    fun startFlow(mode: FlowMode) { discardDraft(); draft = Draft(mode); go(if (mode == FlowMode.CREATE) Screen.Length else Screen.RestoreMethod) }

    fun generatePhrase() = launchOp {
        val d = draft ?: return@launchOp
        d.material?.close()
        d.material = io { PendingMaterial.generate(d.words) }
        go(Screen.ShowPhrase)
    }

    fun beginQuiz() = launchOp {
        val d = draft ?: return@launchOp
        // M-31: a locked-out quiz cannot be restarted until the delay expires.
        if (d.quizLocked(android.os.SystemClock.elapsedRealtime())) { error = S.QUIZ_LOCKED; return@launchOp }
        d.quiz.forEach { it.wipe() }
        d.quiz = io { d.material!!.quiz() }
        go(Screen.Quiz)
    }

    fun quizPassed() {
        val d = draft ?: return
        d.account = d.material!!.account(AccountProfile.PRIMARY, 0)
        d.quiz.forEach { it.wipe() }; d.quiz = emptyList()
        d.resetQuizFailures()
        go(Screen.Name)
    }

    /** M-31: a wrong quiz answer restarts the quiz from the phrase screen and counts toward the lockout. */
    fun quizFailed() {
        val d = draft ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        d.recordQuizFailure(now)
        val locked = d.quizLocked(now)
        go(Screen.ShowPhrase)
        // NB: go() clears error, so the message is set after it.
        error = if (locked) S.QUIZ_LOCKED else S.QUIZ_WRONG
    }

    /** Takes ownership of [input] and wipes it. */
    /**
     * Takes ownership of [input] and wipes it, plus [passphrase]/[passphraseConfirm] when given.
     * [passphrase] is only meaningful for [RestoreKind.PHRASE] (BIP-39 "25th word", M-30): when non-null
     * the phrase is restored with that passphrase and sealed as the derived PRIMARY/0 keypair; when null
     * the empty-passphrase derivation is unchanged. A passphrase is never stored or kept past this call.
     */
    fun submitRestore(kind: RestoreKind, input: CharArray, passphrase: CharArray? = null, passphraseConfirm: CharArray? = null) = launchOp {
        try {
            val d = draft ?: return@launchOp
            d.material?.close()
            val restored = io {
                val material = when (kind) {
                    RestoreKind.PHRASE -> if (passphrase != null) PendingMaterial.fromPhraseWithPassphrase(input, passphrase, passphraseConfirm)
                        else PendingMaterial.fromPhrase(input)
                    RestoreKind.PRIVATE_KEY -> PendingMaterial.fromBase58PrivateKey(input)
                    RestoreKind.KEYPAIR_JSON -> PendingMaterial.fromKeypairJson(input)
                    RestoreKind.LWRP -> throw IllegalStateException("LWRP uses submitLwrp")
                }
                try {
                    val profile = if (material.isMnemonic) AccountProfile.PRIMARY else AccountProfile.NONE
                    material to material.account(profile, 0)
                } catch (e: Exception) {
                    material.close()
                    throw e
                }
            }
            d.material = restored.first
            d.account = restored.second
            go(Screen.Name)
        } finally {
            input.fill('\u0000')
            passphrase?.fill('\u0000')
            passphraseConfirm?.fill('\u0000')
        }
    }

    /** Assigns an explicitly selected derived address to a draft; the restore UI uses only the default account. */
    fun chooseAccount(a: DiscoveredAccount) { draft?.account = a; go(Screen.Name) }

    fun submitLwrp(file: ByteArray, password: CharArray) = launchOp {
        val d = draft ?: return@launchOp
        try {
            d.material?.close()
            val m = io { provider.openRecoveryPackage(file, password) }
            d.material = m
            d.account = m.suggested
            go(Screen.Name)
        } finally {
            password.fill('\u0000')
        }
    }

    fun submitName(name: String) {
        val d = draft ?: return
        val t = name.trim()
        if (t.isEmpty() || t.length > 32) { error = S.reason(CustodyException.Reason.BAD_NAME); return }
        d.name = t
        go(if (hasVault()) Screen.Authorize(AuthPurpose.SealDraft) else Screen.PinCreate)
    }

    fun setNewPin(pin: CharArray) { draft?.newPin?.fill('\u0000'); draft?.newPin = pin; go(Screen.BioChoice) }

    /** First vault: create KEK with [mode], biometric if required, seal. */
    fun sealNewVault(mode: AuthMode) = launchOp {
        // PIN_ONLY is retained by custody solely for legacy-file compatibility and test fixtures.
        // The application entry point may create new wallets only with auth-per-use strong biometrics.
        require(mode == AuthMode.PIN_AND_BIOMETRIC) { "new local vaults require BIOMETRIC_STRONG per use" }
        val d = draft ?: return@launchOp
        val ticket = io { provider.beginNewVault(mode) }
        if (!passBiometric(ticket, S.PROMPT_SEAL)) { io { provider.cancel(ticket) }; return@launchOp }
        val info = try {
            io { provider.seal(ticket, d.material!!, d.account!!, d.name, newPin = d.newPin, enableBiometric = mode == AuthMode.PIN_AND_BIOMETRIC) }
        } catch (e: CustodyException) { io { provider.cancel(ticket) }; throw e }
        // L-07: seal() swallows a biometric-enrolment failure, so the wallet is sealed but the user would
        // believe biometrics are on. Verify the enrolment now (enabled + record written) and say so on the
        // detail screen instead. No warning when biometrics were never attempted (no BioKeyStore / device
        // without strong biometrics). Keystore/disk reads stay off the main thread.
        val bioEnrolled = if (!bioCapable || !provider.hasBiometricStore()) true else io {
            runCatching { provider.biometricEnabled() }.getOrDefault(false) &&
                runCatching { provider.hasBiometricRecord(info.id) }.getOrDefault(false)
        }
        finished(info)
        if (!bioEnrolled) error = S.BIO_ENABLE_FAILED
    }

    private suspend fun sealWithVerification(v: PinVerification) {
        val d = draft ?: return
        val ticket = io { provider.beginSealExisting() }
        if (!passBiometric(ticket, S.PROMPT_SEAL)) { v.close(); return }
        val info = io { provider.seal(ticket, d.material!!, d.account!!, d.name, verification = v) }
        finished(info)
    }

    private fun finished(info: WalletInfo) {
        discardDraft(); unlocked = true; refresh(); go(Screen.Detail(info.id))
    }

    private suspend fun passBiometric(ticket: KekTicket, title: String): Boolean {
        if (!ticket.needsBiometric) return true
        val ok = biometric(ticket.cipher!!, title)
        if (!ok) error = S.BIO_CANCELLED
        return ok
    }

    // ---------------------------------------------------------------- unlock / authorize

    var lockMessage by mutableStateOf<String?>(null)
    var lockoutMs by mutableStateOf(0L)

    fun refreshLockout() { lockoutMs = runCatching { provider.attempts.lockoutRemainingMs() }.getOrDefault(0L) }

    /** PIN typed on the lock or authorize screen. Takes ownership of [pin]. */
    /** PIN typed on the lock or authorize screen. Takes ownership of [pin]. */
    fun submitPin(pin: CharArray, purpose: AuthPurpose?) {
        val requestEpoch = lifecycleEpoch
        launchOp {
            try {
                val walletId = when (purpose) {
                    is AuthPurpose.RevealPhrase -> purpose.walletId
                    is AuthPurpose.ExportLwrp -> purpose.walletId
                    is AuthPurpose.DeleteWallet -> purpose.walletId
                    is AuthPurpose.AddAccount -> purpose.walletId
                    is AuthPurpose.Sign -> purpose.walletId
                    is AuthPurpose.LightningSign -> purpose.walletId
                    is AuthPurpose.PrivacyOpen -> purpose.walletId
                    is AuthPurpose.PrivacySign -> purpose.walletId
                    else -> null
                }
                val ticket = io { if (walletId != null) provider.beginUnlock(walletId) else provider.beginUnlockAny() }
                if (!passBiometric(ticket, S.PROMPT_UNLOCK)) return@launchOp
                // Hygiene (red team 5.6.0, auditoria de regressão): keep a single source of truth so a future
                // admin purpose can never be added to one list and forgotten in the other.
                val isLightningAdmin = purpose.isLightningAdminPurpose()
                if (isLightningAdmin && !ticket.needsBiometric && bioCapable && bioEnabled && canUseBiometric) {
                    val bioTicket = io { provider.beginBiometricUnlock(null) }
                    if (!biometric(bioTicket.cipher, S.PROMPT_LIGHTNING_ADMIN)) {
                        error = S.BIO_CANCELLED
                        return@launchOp
                    }
                    io { provider.completeBiometricUnlock(bioTicket) }.close()
                }
                when (val r = io { provider.completeUnlock(ticket, pin) }) {
                    is UnlockResult.Failed -> {
                        if (requestEpoch != lifecycleEpoch) return@launchOp
                        lockMessage = S.wrongPin(r.attemptsBeforeLockout); refreshLockout()
                    }
                    is UnlockResult.LockedOut -> {
                        if (requestEpoch != lifecycleEpoch) return@launchOp
                        lockoutMs = r.remainingMs; lockMessage = null
                    }
                    is UnlockResult.Success -> {
                        if (requestEpoch != lifecycleEpoch) {
                            r.session.close()
                            // A lock happened mid-confirmation (e.g. the app went to the background). The user
                            // already typed PIN+bio and deserves a clear reason instead of silence.
                            if (purpose != null) error = "Sessão encerrada por segurança. Confirme de novo."
                            return@launchOp
                        }
                        lockMessage = null; lockoutMs = 0
                        val migration = r.migration
                        if (migration != null) {
                            val migrated = try {
                                val authorized = !migration.needsUserAuth ||
                                    (migration.cipher != null && biometric(migration.cipher!!, S.PROMPT_UPGRADE))
                                if (authorized) io { provider.completeKdfMigration(migration, r.session) }
                                else { migration.close(); false }
                            } catch (_: Exception) {
                                migration.close()
                                false
                            }
                            migrationWarning = if (migrated) null else
                                "A atualização da proteção não foi concluída. A proteção anterior continua valendo e a atualização será tentada de novo no próximo desbloqueio por PIN."
                        }
                        refreshKdfMigrationStatus()
                        // A pause can occur during migration/biometric confirmation. Never reopen a stale session.
                        if (requestEpoch != lifecycleEpoch) {
                            r.session.close()
                            return@launchOp
                        }
                        onUnlocked(r.session, purpose)
                    }
                }
            } catch (e: CustodyException) {
                refresh(); throw e
            } finally {
                pin.fill('\u0000')
            }
        }
    }

    /**
     * Biometric authentication for unlock is view-only: every authorization purpose handled here
     * (including all signing through [AuthPurpose]) requires the PIN. The single exception is
     * Envio Relâmpago, which authorizes one capped (0.5 SOL) transfer to a pre-registered trusted
     * address directly from a biometric prompt (see [authorizeLightningWithBiometric]).
     * A cancelled or refused biometric prompt leaves the lock screen unchanged.
     */
    fun submitBiometric(purpose: AuthPurpose?) {
        if (!purpose.biometricAllowed() || !canUseBiometric) return
        val requestEpoch = lifecycleEpoch
        launchOp {
            try {
                val t = io { provider.beginBiometricUnlock(null) }
                if (!biometric(t.cipher, S.PROMPT_UNLOCK)) return@launchOp
                val session = io { provider.completeBiometricUnlock(t) }
                if (requestEpoch != lifecycleEpoch) {
                    session.close()
                    return@launchOp
                }
                lockMessage = null
                onUnlocked(session, null)
            } catch (e: CustodyException) {
                refreshBiometric()
                when (e.reason) {
                    CustodyException.Reason.BIO_INVALIDATED -> lockMessage = S.BIO_INVALIDATED
                    CustodyException.Reason.BIO_PIN_REQUIRED, CustodyException.Reason.BIO_NOT_ENROLLED, CustodyException.Reason.AUTH_REQUIRED -> {}
                    else -> throw e
                }
            }
        }
    }

    /** Auto prompt only once per lock/authorize screen: cancelling it must leave the PIN pad, not re-prompt in a loop. */
    private var bioAutoPrompted = false
    fun autoBiometric(purpose: AuthPurpose?) { if (bioAutoPrompted) return; bioAutoPrompted = true; submitBiometric(purpose) }

    /** Current max hours without the PIN (null = biometrics off). Read off the main thread in [refreshBiometric]. */
    var bioWindowHours by mutableStateOf<Int?>(null)
        private set

    /** Shorter window: applied now. Longer: asks for the PIN first (a coerced finger cannot extend its own window). */
    fun setBioWindow(hours: Int) {
        val cur = bioWindowHours ?: return
        if (hours == cur) return
        if (hours < cur) launchOp { io { provider.setBiometricWindow(hours, null) }; refreshBiometric() }
        else go(Screen.Authorize(AuthPurpose.SetBioWindow(hours)))
    }

    /** Explicit emergency action: persist PIN-only biometric lockdown until the next correct PIN. */
    fun lockdown() = lockAndRequirePin()

    /** Settings toggle: on ⇒ PIN screen (EnableBiometric); off ⇒ immediate. */
    fun setBiometricUnlock(on: Boolean) {
        if (on) go(Screen.Authorize(AuthPurpose.EnableBiometric))
        else launchOp { io { provider.disableBiometricUnlock() }; refreshBiometric() }
    }

    /**
     * H-01: migrates a legacy PIN_ONLY vault to a per-use BIOMETRIC_STRONG KEK. Explicit user action
     * only (Security Center button → PIN screen → one BiometricPrompt per wallet). The session proves
     * the PIN; each prompt authorises one envelope's re-seal under the new KEK. Any cancellation or
     * failure leaves the old vault exactly as it was — the new KEK is deleted and the migration can
     * be retried at the next unlock.
     */
    private suspend fun migrateLegacyKek(s: UnlockedWallet): Boolean {
        val ticket = io { provider.beginKekMigration(s) } ?: return false
        var completed = false
        try {
            for (cipher in ticket.ciphers) {
                if (cipher != null && !biometric(cipher, S.PROMPT_UPGRADE)) {
                    error = S.BIO_CANCELLED
                    return false
                }
            }
            completed = io { provider.completeKekMigration(ticket, s) }
            return completed
        } finally {
            if (!completed) io { provider.cancelKekMigration(ticket) }
        }
    }

    private suspend fun onUnlocked(s: UnlockedWallet, purpose: AuthPurpose?) {
        if (s.viaPin) manualLockFailClosed = false
        unlocked = true
        when (purpose) {
            is AuthPurpose.SetBioWindow -> {
                try { io { provider.setBiometricWindow(purpose.hours, s) } } finally { s.close() }
                refresh(); tab = Tab.SETTINGS; go(Screen.Home)
            }
            AuthPurpose.EnableBiometric -> {
                try { io { provider.enableBiometricUnlock(s) } } finally { s.close() }
                refresh(); tab = Tab.SETTINGS; go(Screen.Home)
            }
            AuthPurpose.MigrateKek -> {
                val ok = try { migrateLegacyKek(s) } finally { s.close() }
                refresh()
                if (!ok) error = S.KEK_MIGRATE_FAILED
                tab = Tab.SETTINGS; go(Screen.SecurityCenter)
            }
            null -> {
                s.close()
                refresh()
                val returnWallet = profilePhotoReturnWalletId
                profilePhotoReturnWalletId = null
                if (returnWallet != null && wallets.any { it.id == returnWallet }) go(Screen.Detail(returnWallet))
                else go(Screen.Home)
            }
            AuthPurpose.SealDraft -> { val v = s.pinVerification(); s.close(); sealWithVerification(v) }
            is AuthPurpose.RevealPhrase -> { closeOpened(); opened = OpenedSession(s); go(Screen.Reveal(purpose.walletId)) }
            is AuthPurpose.ExportLwrp -> { closeOpened(); opened = OpenedSession(s); go(Screen.Export(purpose.walletId)) }
            is AuthPurpose.DeleteWallet -> {
                val address = s.info.address.toBase58()
                try { io { provider.removeWallet(s) } } finally { s.close() }
                purgeDeletedWalletTraces(purpose.walletId, address)
                // Security review: re-select so no balance/activity of the deleted wallet stays on screen.
                closeOpened(); refresh(); chain.wallet()?.let { chain.select(it.id) }; go(Screen.Home)
            }
            is AuthPurpose.RemoveQuarantined -> {
                val address = wallets.firstOrNull { it.id == purpose.walletId }?.address?.toBase58()
                try { io { provider.removeQuarantined(s, purpose.walletId) } } finally { s.close() }
                purgeDeletedWalletTraces(purpose.walletId, address)
                refresh(); go(Screen.Home)
            }
            is AuthPurpose.LoosenPolicy -> {
                s.close()
                try { chain.applyPolicyLoosening(purpose.change) } finally { tab = Tab.SETTINGS; go(Screen.Home) }
            }
            is AuthPurpose.AddContact -> {
                s.close()
                var opError: String? = null
                try { chain.applyAddContact(purpose.address, purpose.name) }
                catch (e: ChainModel.UserError) { opError = e.message }
                catch (_: Exception) { opError = S.UNEXPECTED }
                go(Screen.Contacts)
                if (opError != null) error = opError
            }
            is AuthPurpose.RenameContact -> {
                s.close()
                chain.applyRenameContact(purpose.address, purpose.name)
                go(Screen.Contacts)
            }
            is AuthPurpose.RemoveContact -> {
                s.close()
                chain.applyRemoveContact(purpose.address)
                go(Screen.Contacts)
            }
            AuthPurpose.OpenLightningSettings -> {
                s.close()
                lightningSettingsAuthorized = true
                go(Screen.Settings(SettingsSection.LIGHTNING))
            }
            is AuthPurpose.AddLightningAddress -> {
                s.close()
                var opError: String? = null
                try {
                    chain.applyAddLightningAddress(purpose.address, purpose.label, purpose.networkMs)
                    pendingLightningForm = null
                } catch (e: ChainModel.UserError) {
                    opError = e.message
                } catch (e: Exception) {
                    opError = S.UNEXPECTED
                }
                lightningSettingsAuthorized = true
                go(Screen.Settings(SettingsSection.LIGHTNING))
                if (opError != null) error = opError
            }
            is AuthPurpose.RenameLightningAddress -> {
                s.close()
                var opError: String? = null
                try {
                    io { chain.applyRenameLightningAddress(purpose.address, purpose.label) }
                } catch (e: ChainModel.UserError) {
                    opError = e.message
                } catch (e: Exception) {
                    opError = S.UNEXPECTED
                }
                lightningSettingsAuthorized = true
                go(Screen.Settings(SettingsSection.LIGHTNING))
                if (opError != null) error = opError
            }
            is AuthPurpose.RemoveLightningAddress -> {
                s.close()
                var opError: String? = null
                try {
                    io { chain.applyRemoveLightningAddress(purpose.address) }
                } catch (e: ChainModel.UserError) {
                    opError = e.message
                } catch (e: Exception) {
                    opError = S.UNEXPECTED
                }
                lightningSettingsAuthorized = true
                go(Screen.Settings(SettingsSection.LIGHTNING))
                if (opError != null) error = opError
            }
            is AuthPurpose.SetLightningMultiplier -> {
                s.close()
                var opError: String? = null
                try {
                    io { chain.applyLightningMultiplier(purpose.multiplier) }
                } catch (e: ChainModel.UserError) {
                    opError = e.message
                } catch (e: Exception) {
                    opError = S.UNEXPECTED
                }
                lightningSettingsAuthorized = true
                go(Screen.Settings(SettingsSection.LIGHTNING))
                if (opError != null) error = opError
            }
            is AuthPurpose.LightningSign -> chain.signLightningAndSubmit(s, pinOnlyMode = true)
            is AuthPurpose.Sign -> chain.signAndSubmit(s)
            is AuthPurpose.PrivacyOpen -> chain.openPrivacy(s)
            is AuthPurpose.PrivacySign -> chain.signPrivacyAndSubmit(s)
            is AuthPurpose.AddAccount -> {
                val src = s.info
                val v = s.pinVerification()
                val pending = s.toPending()
                s.close()
                val used = wallets.filter { it.seedGroup == src.seedGroup && it.profile == src.profile && it.state == WalletState.ACTIVE }.map { it.accountIndex }
                val next = (used.maxOrNull() ?: -1) + 1
                val d = Draft(FlowMode.CREATE).apply {
                    material = pending; account = io { pending.account(src.profile, next) }
                    name = (src.name.take(24) + " #" + (next + 1))
                }
                discardDraft(); draft = d
                sealWithVerification(v)
            }
        }
    }

    // ---------------------------------------------------------------- export

    /** Seals the opened wallet into an LWRP with [password] (ownership taken), then asks for a destination. */
    fun prepareExport(password: CharArray, launchPicker: (String) -> Unit) = launchOp {
        val s = opened?.session ?: return@launchOp
        val bytes = try { io { s.exportLwrp(password) } } catch (e: RecoveryException) { password.fill('\u0000'); throw e }
        clearExport()
        pendingExport = bytes to password
        val fileName = lwrpExportFileName()
        externalPicker = true
        try {
            launchPicker(fileName)
        } catch (e: android.content.ActivityNotFoundException) {
            // RF-01 (audit 5.9.0): a ROM without any document creator cannot start the SAF picker. The export
            // secrets must not stay referenced until some later lock: drop the flag, wipe them now and explain
            // why nothing was saved.
            externalPicker = false
            clearExport()
            error = "Nenhum aplicativo de documentos disponível para salvar o backup."
        }
    }

    var exportResult by mutableStateOf<String?>(null)

    fun onExportDestination(write: (ByteArray, CharArray) -> com.lockwallet.custody.local.ExportState) = launchOp {
        externalPicker = false
        val (bytes, pw) = pendingExport ?: return@launchOp
        try {
            val st = io { write(bytes, pw) }
            if (st == com.lockwallet.custody.local.ExportState.VERIFIED) opened?.session?.info?.id?.let { id -> backedUp = backedUp + id; prefs.backedUp = backedUp }
            exportResult = when (st) {
                com.lockwallet.custody.local.ExportState.VERIFIED -> S.EXPORT_VERIFIED
                com.lockwallet.custody.local.ExportState.FAILED -> S.EXPORT_FAILED
                else -> S.EXPORT_UNVERIFIED
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // RF-01 (audit 5.9.0): a hostile/crashing SAF provider must not keep the export password and the
            // LWRP bytes referenced (the old trailing clearExport() never ran on this path) and must not
            // fabricate a success: the secrets are wiped in finally and the failure is surfaced instead.
            error = S.EXPORT_FAILED
        } finally {
            clearExport()
        }
    }

    fun rename(id: String, name: String) = launchOp {
        io { provider.rename(id, name) }
        refresh()
    }
    fun removeQuarantined(id: String) {
        // M-08: while an active wallet exists, deleting a quarantined entry needs a live PIN session
        // (any active wallet vouches for the vault PIN) — route through the Authorize screen. Only
        // when no active wallet is left is the removal direct: there is nothing to prove against,
        // and the entry would otherwise be undeletable.
        if (wallets.any { it.state == WalletState.ACTIVE }) { go(Screen.Authorize(AuthPurpose.RemoveQuarantined(id))); return }
        launchOp { io { provider.removeQuarantined(null, id) }; purgeDeletedWalletTraces(id, null); refresh(); go(Screen.Home) }
    }

    /**
     * M-09: removes the traces a deleted wallet leaves outside custody — its profile photo, its
     * transaction journal records (signed transactions, counterparties, amounts), its verified-backup
     * mark — and, when no active wallet is left, the app-wide residue that belonged to the vault:
     * the Lightning policy (trusted recipients + cooldown anchor), the recipient history and the
     * selected-wallet pointer. Deliberately kept: the address book and the SendPolicy spend ledger —
     * both are the user's own protections, not per-wallet data, and clearing them would weaken the
     * remaining wallets' limits. Best effort throughout: the wallet is already deleted at this point.
     */
    private suspend fun purgeDeletedWalletTraces(walletId: String, addressBase58: String?) {
        io { runCatching { prefs.profilePhotos.remove(walletId) } }
        if (addressBase58 != null) io { runCatching { chain.forgetWallet(addressBase58) } }
        io { runCatching { prefs.backedUp = prefs.backedUp - walletId } }
        // The controller's cached wallet list is stale here (refresh() has not run yet), so the
        // "last wallet" check reads the provider's live registry.
        val noActiveLeft = io { runCatching { provider.wallets().none { it.state == WalletState.ACTIVE } }.getOrDefault(false) }
        if (noActiveLeft) {
            io { runCatching { chain.lightningPolicy.clear() } }
            io { runCatching { prefs.recipients = emptySet() } }
            io { runCatching { prefs.selectedWallet = null } }
        }
    }

    companion object {
        /** V-05 EXTU: how long a raised externalPicker flag is honoured while the app stays in the foreground
         *  (a real picker/installer pauses the activity; one that never does is a ROM quirk and the flag is stale). */
        internal const val EXTERNAL_PICKER_STALE_MS = 3 * 60_000L

        /** PHRS-IDLE: hard ceiling (10 minutes) for phrase-display screens in the foreground. */
        internal const val PHRASE_MAX_IDLE_MS = 10L * 60_000L

        /** V-14 ARPS: how long an orphaned biometric prompt may keep the vault unlocked off-screen. */
        internal const val AUTH_PROMPT_BG_WATCHDOG_MS = 60_000L

        /** BIO-ARPS: unconditional ceiling even if foreground callbacks were suppressed by a ROM quirk. */
        internal const val AUTH_PROMPT_MAX_MS = 3L * 60_000L

        /** Tests shrink the watchdog instead of waiting a real minute. */
        @androidx.annotation.VisibleForTesting
        @Volatile internal var authPromptBgWatchdogMs = AUTH_PROMPT_BG_WATCHDOG_MS

        /** Tests shrink the unconditional ceiling instead of waiting three minutes. */
        @androidx.annotation.VisibleForTesting
        @Volatile internal var authPromptMaxMs = AUTH_PROMPT_MAX_MS

        /**
         * H-04 (audit 5.12.0): the ceiling for a raised `externalPicker` flag, shared by its watchdog and by
         * the stale-flag check in [onResume]. Same value as [EXTERNAL_PICKER_STALE_MS] in production; tests
         * shrink it instead of waiting three minutes. [checkIdle] keeps the const because it takes a fake
         * `now` in tests.
         */
        @androidx.annotation.VisibleForTesting
        @Volatile internal var externalPickerWatchdogMs = EXTERNAL_PICKER_STALE_MS
    }
}
