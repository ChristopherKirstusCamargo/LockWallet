package com.lockwallet.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.lockwallet.app.ui.App
import com.lockwallet.app.ui.Platform
import com.lockwallet.app.ui.S
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalCustody
import com.lockwallet.custody.local.RecoveryDocumentIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import com.lockwallet.data.price.PriceService
import javax.crypto.Cipher
import kotlin.coroutines.resume

/**
 * Single activity. Window hardening applied before any content (spec §4.1, v2.2 §8.3):
 *  - FLAG_SECURE: no screenshots/recording, hidden in recents.
 *  - filterTouchesWhenObscured: drops touches delivered while another window covers this one.
 *  - setHideOverlayWindows(true): hides non-system overlays (tapjacking) while the app is visible.
 * Leaving the app (onStop) locks the vault and discards secrets, except while the system file picker is up.
 * Defense in depth, not proof of a clean UI on a compromised system.
 */
open class MainActivity : FragmentActivity() {
    protected lateinit var controller: AppController
    private var onOpened: ((ByteArray?) -> Unit)? = null
    private var pendingPermission: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    /**
     * Touches that pass through a window partly covered by another one (overlay, accessibility overlay) are dropped
     * on screens that authorize or sign. filterTouchesWhenObscured only covers fully obscured touches.
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        val obscured = (ev.flags and (android.view.MotionEvent.FLAG_WINDOW_IS_OBSCURED or
            android.view.MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) != 0
        if (ev.flags and android.view.MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED != 0 && ::controller.isInitialized &&
            sensitiveScreen(controller.screen)) {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) controller.error = S.OBSCURED_TOUCH
            return true
        }
        // IDLE-SYN: only physical input devices (deviceId > 0) and unobscured events reset the idle lock timer.
        if (::controller.isInitialized && ev.deviceId > 0 && !obscured) {
            controller.touch()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (::controller.isInitialized && event != null && event.deviceId > 0) {
            controller.touch()
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!screenCaptureAllowed(BuildConfig.SCREENSHOT_CAPTURE_ALLOWED, BuildConfig.DEBUG, BuildConfig.APPLICATION_ID)) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        // Normal permission, granted at install; if a ROM refuses it we keep running and say so in the Security Center.
        val overlaysHidden = try { window.setHideOverlayWindows(true); true } catch (_: SecurityException) { false }
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        // Android 14+: only services declared as accessibility tools (screen readers, switch access) can read or act on
        // the wallet's views; other accessibility services see nothing and cannot inject taps.
        if (android.os.Build.VERSION.SDK_INT >= 34) window.decorView.setAccessibilityDataSensitive(android.view.View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        installLaunchSplash(coldStart = savedInstanceState == null)

        val provider = LocalCustody.create(this)
        // Local data of features that are no longer part of the app is removed, never read.
        for (retired in listOf("connect", "seedvault")) java.io.File(noBackupFilesDir, retired).takeIf { it.exists() }?.deleteRecursively()
        val docs = RecoveryDocumentIo(contentResolver, provider)
        val prefs = Prefs(this, com.lockwallet.custody.local.keystore.SealedRecords(com.lockwallet.custody.local.keystore.AndroidAppDataKeys()))
        com.lockwallet.app.ui.I18n.syncFromContext(this, prefs.languageTag)
        com.lockwallet.app.ui.C.dark = prefs.dark
        com.lockwallet.app.ui.Motion.enabled = prefs.animations
        val price = priceOverride ?: PriceService.default { android.os.SystemClock.elapsedRealtime() }
        val rpc = rpcOverride.let { f -> if (f != null) f() else com.lockwallet.data.rpc.HttpsRpcTransport() }
        val caps = DeviceSecurityCapabilityManager(this, provider)
        controller = AppController(provider, caps, lifecycleScope, prefs, price, ::authenticate,
            transport = rpc, dataDir = noBackupFilesDir)
        controller.biometricWithContext = ::authenticateContextual
        caps.clusterLabel = { controller.chain.config.cluster.label }
        controller.overlaysHidden = overlaysHidden
        controller.start()

        setContent {
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
                pendingPermission?.complete(ok); pendingPermission = null
            }
            controller.permissionRunner = { perm ->
                if (ContextCompat.checkSelfPermission(this, perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) true else {
                    val d = kotlinx.coroutines.CompletableDeferred<Boolean>()
                    pendingPermission?.cancel(); pendingPermission = d
                    controller.externalPicker = true
                    try { permission.launch(perm); d.await() } finally { controller.externalPicker = false }
                }
            }
            val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                controller.externalPicker = false
                val bytes = uri?.let { runCatching { docs.readBounded(it, MAX_IMPORT_BYTES) }.getOrNull() }
                onOpened?.invoke(bytes)
            }
            val onProfilePhotoPicked = androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf<((ByteArray?) -> Unit)?>(null)
            }
            val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
                val callback = onProfilePhotoPicked.value
                onProfilePhotoPicked.value = null
                if (uri == null) {
                    callback?.invoke(null)
                } else {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val read = readProfilePhotoBounded(uri)
                        withContext(Dispatchers.Main) {
                            when (read) {
                                is BoundedPhotoRead.Ok -> callback?.invoke(read.bytes)
                                BoundedPhotoRead.TooLarge -> {
                                    controller.error = com.lockwallet.app.ui.tr(
                                        en = "Image exceeds the 10 MB limit.",
                                        zh = "图片超过 10 MB 限制。",
                                        hi = "छवि 10 MB की सीमा से अधिक है।",
                                        es = "La imagen supera el límite de 10 MB.",
                                        ar = "تتجاوز الصورة حد 10 ميغابايت.",
                                        fr = "L’image dépasse la limite de 10 Mo.",
                                        bn = "ছবিটি ১০ মেগাবাইট সীমা অতিক্রম করেছে।",
                                        pt = "A imagem ultrapassa o limite de 10 MB.",
                                        id = "Gambar melebihi batas 10 MB.",
                                        ur = "تصویر 10 MB کی حد سے زیادہ ہے۔",
                                    )
                                    callback?.invoke(null)
                                }
                                BoundedPhotoRead.Failed -> callback?.invoke(null)
                            }
                        }
                    }
                }
            }
            val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
                val expected = controller.opened?.session?.info?.address
                if (uri == null || expected == null) { controller.externalPicker = false; controller.clearExport() }
                else controller.onExportDestination { bytes, pw -> docs.exportAndVerify(uri, bytes, pw, expected) }
            }
            val platform = Platform(
                openDocument = { cb -> onOpened = cb; controller.externalPicker = true; open.launch(arrayOf("*/*")) },
                createDocument = { name -> create.launch(name) },
                copyAddress = { addr ->
                    // Public address only (never a secret: the phrase/keys have no copy action anywhere).
                    val cm = getSystemService(ClipboardManager::class.java)
                    // M-42: EXTRA_IS_SENSITIVE (API 33+) keeps the copied address — including
                    // the shielded address — out of keyboard clipboard history/suggestions.
                    // The flag is a compile-time String constant, safe on older APIs.
                    val clip = ClipData.newPlainText("Endereço Solana", addr).apply {
                        description.extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                    cm?.setPrimaryClip(clip)
                    // CLPR: schedule via application-scoped main Handler so Activity recreation never drops cleanup.
                    scheduleClipboardClear(applicationContext, addr)
                    // Android 13+ shows its own copy confirmation; a toast would duplicate it.
                    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, S.COPIED, Toast.LENGTH_SHORT).show()
                },
                copySensitiveAddress = { addr ->
                    // Shielded address (M-46): marked sensitive so it is not shown in clipboard
                    // previews/history, and auto-cleared like any copied address below.
                    copyToClipboard(addr, sensitive = true)
                    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, S.COPIED, Toast.LENGTH_SHORT).show()
                },
                openUrl = { url ->
                    // Only https explorer links built by the app itself; leaving the app locks it (onStop).
                    if (url.startsWith("https://explorer.solana.com/")) {
                        runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))) }
                    }
                },
                paste = {
                    getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.take(128)
                },
                pasteSecret = { readAndClearClipboard(this, 400) },
                haptics = { controller.prefs.haptics },
                pickProfilePhoto = { walletId, callback ->
                    // The picker may background the app; return to the profile only after fresh biometric or PIN authentication.
                    controller.profilePhotoReturnWalletId = walletId
                    onProfilePhotoPicked.value = { bytes -> callback(bytes) }
                    try {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: Exception) {
                        onProfilePhotoPicked.value = null
                        controller.profilePhotoReturnWalletId = null
                        callback(null)
                    }
                },
            )
            App(controller, platform)
        }
    }

    /**
     * M-46: a sensitive (shielded) address is copied with `ClipDescription.EXTRA_IS_SENSITIVE`
     * (API 33+; ignored on older releases) so the system copy UI and keyboards do not surface it
     * in previews or history. Every copied address is still auto-cleared after [CLIPBOARD_CLEAR_MS].
     */
    private fun copyToClipboard(addr: String, sensitive: Boolean) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(if (sensitive) sensitiveAddressClip(addr) else ClipData.newPlainText("Endereço Solana", addr))
        // CLPR: schedule via application-scoped main Handler so Activity recreation never drops cleanup.
        scheduleClipboardClear(applicationContext, addr)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        // IDLE-SYN: idle timer is refreshed strictly by physical non-synthetic input in dispatchTouchEvent/onKeyDown.
    }

    override fun onStart() {
        super.onStart()
        controller.onStart()
    }

    override fun onPause() {
        super.onPause()
        if (::controller.isInitialized) controller.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (::controller.isInitialized) controller.onStop()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Exported launcher activity accepts no external data, extras, or installer callbacks (R1).
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::controller.isInitialized) {
            com.lockwallet.app.ui.I18n.syncFromContext(this, controller.prefs.languageTag)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::controller.isInitialized) {
            com.lockwallet.app.ui.I18n.syncFromContext(this, controller.prefs.languageTag)
            controller.onResume()
        }
        flushExpiredClipboardIfDue(applicationContext)
        com.lockwallet.app.update.AppUpdater.resumeIfPermissionGranted(this)
    }

    /** BiometricPrompt bound to the Keystore cipher (CryptoObject): success unlocks exactly this operation. */
    private suspend fun authenticate(cipher: Cipher, title: String): Boolean =
        authenticateContextual(cipher, title, S.PROMPT_SUB, null)

    private suspend fun authenticateContextual(
        cipher: Cipher,
        title: String,
        subtitle: String,
        description: String?,
    ): Boolean = try {
        // The system prompt may pause the activity on some ROMs; that is not a user leaving the app.
        if (::controller.isInitialized) controller.authPromptActive = true
        suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (cont.isActive) cont.resume(result.cryptoObject?.cipher != null)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (cont.isActive) cont.resume(false)
                }
            })
            val builder = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setAllowedAuthenticators(BIOMETRIC_STRONG)
                .setNegativeButtonText(S.USE_PIN)
                .setConfirmationRequired(true)
            if (!description.isNullOrBlank()) {
                builder.setDescription(description)
            }
            prompt.authenticate(builder.build(), BiometricPrompt.CryptoObject(cipher))
            cont.invokeOnCancellation { prompt.cancelAuthentication() }
        }
    } finally {
        if (::controller.isInitialized) {
            controller.authPromptActive = false
            // Left the app while the prompt was up: lock now so the vault never stays unlocked off-screen.
            controller.authPromptEnded()
        }
    }

    /**
     * Launch (Android 12+ platform SplashScreen; theme sets background = system day/night colour and the padlock).
     * Cold start: the padlock is held until the first frame is ready AND at least [SPLASH_MIN_MS] have passed, so it
     * never flashes; then it lifts slightly and fades while the splash dissolves into the app. Purely visual; any
     * platform quirk just falls back to the default splash (never blocks the app).
     */
    private fun installLaunchSplash(coldStart: Boolean) {
        val splash = runCatching { splashScreen }.getOrNull() ?: return
        if (coldStart && android.os.Build.FINGERPRINT != "robolectric") {
            val start = android.os.SystemClock.uptimeMillis()
            val content = findViewById<android.view.View>(android.R.id.content)
            content.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val left = SPLASH_MIN_MS - (android.os.SystemClock.uptimeMillis() - start)
                    if (left > 0) { content.postDelayed({ content.invalidate() }, left); return false }
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            })
        }
        runCatching {
            splash.setOnExitAnimationListener { view ->
                val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                runCatching { view.iconView?.animate()?.scaleX(1.08f)?.scaleY(1.08f)?.translationY(-view.height * 0.015f)?.alpha(0f)
                    ?.setDuration(360)?.setInterpolator(ease)?.start() }
                view.animate().alpha(0f).setStartDelay(60).setDuration(420).setInterpolator(ease)
                    .withEndAction { runCatching { view.remove() } }.start()
            }
        }
    }

    companion object {
        /** Inspection package; the only one where screen capture may ever be allowed. */
        const val INSPECTION_APPLICATION_ID = "com.lockwallet.app.test"
        /**
         * Screen capture policy. Allowed only when all three hold: the inspection flag compiled in, a debuggable build
         * and the separate inspection package. Release builds compile the flag as false, so FLAG_SECURE is always set.
         */
        fun screenCaptureAllowed(inspectionFlag: Boolean, debugBuild: Boolean, applicationId: String): Boolean =
            inspectionFlag && debugBuild && applicationId == INSPECTION_APPLICATION_ID

        /** Minimum time the launch padlock stays up on a cold start (no 100 ms "flash"). */
        private const val SPLASH_MIN_MS = 450L
        /** Tests inject an offline service so no test ever touches the network. */
        @androidx.annotation.VisibleForTesting internal var priceOverride: PriceService? = null
        /** Tests: a factory returning a fake transport, or null for offline. */
        @androidx.annotation.VisibleForTesting internal var rpcOverride: (() -> com.lockwallet.data.rpc.RpcTransport?)? = null

        /** Largest accepted import (keypair JSON); LWRP files are ≤ 174 bytes and size-checked exactly later. */
        const val MAX_IMPORT_BYTES = 1024

        private const val CLIPBOARD_CLEAR_MS = 120_000L
        // M-42: the pending clear is persisted (wall-clock deadline) so it survives
        // process death and reboot — the previous in-memory-only timer lost the clear
        // entirely when the process died within the 120 s window. The value is a
        // public address, not a secret, so plain SharedPreferences is appropriate.
        private const val CLIPBOARD_CLEAR_PREFS = "clipboard-clear"
        private const val CLIPBOARD_CLEAR_ADDR = "addr"
        private const val CLIPBOARD_CLEAR_DEADLINE_WALL_MS = "deadlineWallMs"
        private val appClipboardHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        @Volatile private var pendingClipboardAddr: String? = null
        @Volatile private var pendingClipboardDeadlineMs: Long = 0L
        @Volatile private var pendingClipboardRunnable: Runnable? = null

        internal fun scheduleClipboardClear(appCtx: android.content.Context, addr: String) {
            persistClipboardClear(appCtx, addr, System.currentTimeMillis() + CLIPBOARD_CLEAR_MS)
            armClipboardClear(appCtx, addr, CLIPBOARD_CLEAR_MS)
        }

        private fun armClipboardClear(appCtx: android.content.Context, addr: String, delayMs: Long) {
            pendingClipboardRunnable?.let { appClipboardHandler.removeCallbacks(it) }
            pendingClipboardAddr = addr
            pendingClipboardDeadlineMs = android.os.SystemClock.elapsedRealtime() + delayMs
            val r = Runnable {
                clearClipboardIfMatch(appCtx, addr)
                if (pendingClipboardAddr == addr) {
                    pendingClipboardAddr = null
                    pendingClipboardDeadlineMs = 0L
                }
                clearPersistedClipboardClear(appCtx)
            }
            pendingClipboardRunnable = r
            appClipboardHandler.postDelayed(r, delayMs)
        }

        internal fun flushExpiredClipboardIfDue(appCtx: android.content.Context) {
            val addr = pendingClipboardAddr
            if (addr != null) {
                val deadline = pendingClipboardDeadlineMs
                if (deadline > 0L && android.os.SystemClock.elapsedRealtime() >= deadline) {
                    clearClipboardIfMatch(appCtx, addr)
                    pendingClipboardAddr = null
                    pendingClipboardDeadlineMs = 0L
                    clearPersistedClipboardClear(appCtx)
                }
                return
            }
            // Restarted process: recover the persisted deadline (wall clock, so it
            // also survives a reboot, unlike elapsedRealtime). If already due, clear
            // now; otherwise re-arm the in-process timer for the remaining time.
            val persisted = readPersistedClipboardClear(appCtx) ?: return
            val (persistedAddr, persistedDeadlineWallMs) = persisted
            val remainingMs = persistedDeadlineWallMs - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                clearClipboardIfMatch(appCtx, persistedAddr)
                clearPersistedClipboardClear(appCtx)
            } else {
                armClipboardClear(appCtx, persistedAddr, remainingMs)
            }
        }

        private fun persistClipboardClear(appCtx: android.content.Context, addr: String, deadlineWallMs: Long) {
            runCatching {
                appCtx.getSharedPreferences(CLIPBOARD_CLEAR_PREFS, android.content.Context.MODE_PRIVATE).edit()
                    .putString(CLIPBOARD_CLEAR_ADDR, addr)
                    .putLong(CLIPBOARD_CLEAR_DEADLINE_WALL_MS, deadlineWallMs)
                    .apply()
            }
        }

        private fun readPersistedClipboardClear(appCtx: android.content.Context): Pair<String, Long>? = runCatching {
            val sp = appCtx.getSharedPreferences(CLIPBOARD_CLEAR_PREFS, android.content.Context.MODE_PRIVATE)
            val addr = sp.getString(CLIPBOARD_CLEAR_ADDR, null) ?: return@runCatching null
            val deadline = sp.getLong(CLIPBOARD_CLEAR_DEADLINE_WALL_MS, 0L)
            if (deadline <= 0L) null else addr to deadline
        }.getOrNull()

        private fun clearPersistedClipboardClear(appCtx: android.content.Context) {
            runCatching {
                appCtx.getSharedPreferences(CLIPBOARD_CLEAR_PREFS, android.content.Context.MODE_PRIVATE).edit().clear().apply()
            }
        }

        private fun clearClipboardIfMatch(appCtx: android.content.Context, addr: String) {
            runCatching {
                val cm = appCtx.getSystemService(ClipboardManager::class.java)
                val now = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                if (now == addr) cm.clearPrimaryClip()
            }
        }
    }
}

private sealed interface BoundedPhotoRead {
    class Ok(val bytes: ByteArray) : BoundedPhotoRead
    data object TooLarge : BoundedPhotoRead
    data object Failed : BoundedPhotoRead
}

/** Bounded read from the system Photo Picker; never allocates above [MAX_PROFILE_PHOTO_INPUT_BYTES] (§24.6). */
private const val MAX_PROFILE_PHOTO_INPUT_BYTES = 10 * 1024 * 1024

private fun MainActivity.readProfilePhotoBounded(uri: Uri): BoundedPhotoRead = try {
    contentResolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > MAX_PROFILE_PHOTO_INPUT_BYTES) {
                return BoundedPhotoRead.TooLarge
            }
            out.write(buffer, 0, n)
        }
        BoundedPhotoRead.Ok(out.toByteArray())
    } ?: BoundedPhotoRead.Failed
} catch (_: Exception) { BoundedPhotoRead.Failed }

/**
 * Secret paste (recovery phrase / private key): read the clipboard once, then wipe it so other apps and the keyboard's
 * clipboard history cannot read the secret again.
 */
/** Screens where a tap authorizes, signs or reveals: touches through partial overlays are refused there.
 *  ShowPhrase, Quiz and RestoreInput reveal the recovery phrase, exactly like Reveal/Export. */
internal fun sensitiveScreen(s: Screen): Boolean =
    s is Screen.Authorize || s == Screen.Lock || s == Screen.Review || s == Screen.LightningReview || s == Screen.Privacy ||
        s == Screen.LightningSend || (s is Screen.Settings && s.section == SettingsSection.LIGHTNING) ||
        s is Screen.Reveal || s is Screen.Export ||
        s == Screen.ShowPhrase || s == Screen.Quiz || s is Screen.RestoreInput

/** M-46: builds the clip for a shielded address, marked sensitive on API 33+. */
internal fun sensitiveAddressClip(addr: String): ClipData {
    val clip = ClipData.newPlainText("Endereço confidencial", addr)
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        clip.description.extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    return clip
}

internal fun readAndClearClipboard(ctx: android.content.Context, max: Int): String? {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return null
    val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.take(max)
    if (t != null) runCatching { cm.clearPrimaryClip() }
    return t
}
