package com.lockwallet.app

import android.content.ClipData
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
        // LW-03 / LW-P2: on every API level (31+), phrase and secret screens are hidden from accessibility services
        // that are not part of the system image. A self-declared "accessibility tool" flag is not trusted.
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { if (::controller.isInitialized) controller.screen else null }
                .collect { s -> applyAccessibilityShield(s != null && phraseOrSecretScreen(s)) }
        }

        val provider = LocalCustody.create(this)
        // Local data of features that are no longer part of the app is removed, never read.
        for (retired in listOf("connect", "seedvault")) java.io.File(noBackupFilesDir, retired).takeIf { it.exists() }?.deleteRecursively()
        val docs = RecoveryDocumentIo(contentResolver, provider)
        val prefs = Prefs(this, com.lockwallet.custody.local.keystore.SealedRecords(com.lockwallet.custody.local.keystore.AndroidAppDataKeys()))
        com.lockwallet.app.ui.I18n.syncFromContext(this, prefs.languageTag)
        com.lockwallet.app.ui.C.dark = prefs.dark
        com.lockwallet.app.ui.Motion.enabled = prefs.animations
        com.lockwallet.app.ui.Motion.systemOff = !android.animation.ValueAnimator.areAnimatorsEnabled()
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
            controller.browserRunner = { url ->
                require(url.startsWith("https://"))
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            val googleConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
                controller.externalPicker = false
                pendingGoogleConsent?.complete(r); pendingGoogleConsent = null
            }
            controller.googleAuthorizer = {
                GoogleDriveAuth.authorize(this@MainActivity) { req ->
                    val d = kotlinx.coroutines.CompletableDeferred<androidx.activity.result.ActivityResult>()
                    pendingGoogleConsent?.cancel(); pendingGoogleConsent = d
                    // Google's account picker / consent sheet is a system screen over the wallet, not a departure.
                    controller.externalPicker = true
                    try { googleConsent.launch(req); d.await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
                        controller.externalPicker = false; pendingGoogleConsent = null; null
                    }
                }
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
                // If the activity was recreated while the gallery was open, the in-composition callback is gone:
                // the controller still knows which profile asked, so the photo is never dropped.
                val pendingWallet = controller.endProfilePhotoPick()
                val callback = onProfilePhotoPicked.value
                    ?: pendingWallet?.let { id -> { bytes: ByteArray? -> if (bytes != null) controller.prepareProfilePhoto(id, bytes) } }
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
                    cm?.setPrimaryClip(ClipData.newPlainText(com.lockwallet.app.ui.OS.SOLANA_ADDRESS, addr))
                    // CLPR: schedule via application-scoped main Handler so Activity recreation never drops cleanup.
                    scheduleClipboardClear(applicationContext, addr)
                    // Android 13+ shows its own copy confirmation; a toast would duplicate it.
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
                    // The system gallery is a picker over the wallet, not a departure: the session is kept within the
                    // same bounded LW-02 ceiling as the document picker (abandoned ⇒ locked by the watchdog).
                    controller.beginProfilePhotoPick(walletId)
                    onProfilePhotoPicked.value = { bytes -> callback(bytes) }
                    try {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: Exception) {
                        onProfilePhotoPicked.value = null
                        controller.endProfilePhotoPick()
                        controller.profilePhotoReturnWalletId = null
                        callback(null)
                    }
                },
            )
            App(controller, platform)
        }
    }

    private fun applyAccessibilityShield(sensitive: Boolean) {
        val shield = sensitive && untrustedAccessibilityServiceActive(this)
        window.decorView.importantForAccessibility = if (shield) {
            android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    private var pendingGoogleConsent: kotlinx.coroutines.CompletableDeferred<androidx.activity.result.ActivityResult>? = null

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
        // Exported launcher activity accepts no external data, extras, or installer callbacks (R1). The only
        // exception is the OneDrive sign-in return, honoured solely while that sign-in is pending and its PKCE
        // state matches (checked in CloudBackupFlow / MicrosoftOAuth); anything else is dropped.
        val uri = oneDriveReturn(intent)
        if (uri != null && ::controller.isInitialized) controller.cloud.onRedirect(uri)
        setIntent(android.content.Intent())
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::controller.isInitialized) {
            com.lockwallet.app.ui.I18n.syncFromContext(this, controller.prefs.languageTag)
        }
    }

    override fun onResume() {
        com.lockwallet.app.ui.Motion.systemOff = !android.animation.ValueAnimator.areAnimatorsEnabled()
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
        private val appClipboardHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        @Volatile private var pendingClipboardAddr: String? = null
        @Volatile private var pendingClipboardDeadlineMs: Long = 0L
        @Volatile private var pendingClipboardRunnable: Runnable? = null

        internal fun scheduleClipboardClear(appCtx: android.content.Context, addr: String) {
            pendingClipboardRunnable?.let { appClipboardHandler.removeCallbacks(it) }
            pendingClipboardAddr = addr
            pendingClipboardDeadlineMs = android.os.SystemClock.elapsedRealtime() + CLIPBOARD_CLEAR_MS
            val r = Runnable {
                clearClipboardIfMatch(appCtx, addr)
                if (pendingClipboardAddr == addr) {
                    pendingClipboardAddr = null
                    pendingClipboardDeadlineMs = 0L
                }
            }
            pendingClipboardRunnable = r
            appClipboardHandler.postDelayed(r, CLIPBOARD_CLEAR_MS)
        }

        internal fun flushExpiredClipboardIfDue(appCtx: android.content.Context) {
            val addr = pendingClipboardAddr ?: return
            val deadline = pendingClipboardDeadlineMs
            if (deadline > 0L && android.os.SystemClock.elapsedRealtime() >= deadline) {
                clearClipboardIfMatch(appCtx, addr)
                pendingClipboardAddr = null
                pendingClipboardDeadlineMs = 0L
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
/**
 * Screens where a tap authorizes, signs, reveals or types a secret: touches through partial overlays are refused there.
 * LW-11: phrase display, quiz, restore input, PIN creation, send, new stake and contacts are covered too.
 */
/** The OneDrive sign-in return, or null for any other intent. The PKCE state is still checked by the flow. */
internal fun oneDriveReturn(intent: android.content.Intent?): String? {
    val data = intent?.data ?: return null
    if (intent.action != android.content.Intent.ACTION_VIEW) return null
    if (data.scheme != "lockwallet" || data.host != "oauth" || data.path != "/onedrive" || data.port != -1 || data.userInfo != null) return null
    return data.toString().takeIf { it.length <= 4096 }
}

internal fun sensitiveScreen(s: Screen): Boolean =
    s is Screen.Authorize || s == Screen.Lock || s == Screen.Review || s == Screen.Privacy ||
        s == Screen.LightningSend || (s is Screen.Settings && s.section == SettingsSection.LIGHTNING) ||
        s is Screen.Reveal || s is Screen.Export || phraseOrSecretScreen(s) ||
        s == Screen.PinCreate || s is Screen.Send || s == Screen.StakeNew || s == Screen.Contacts || s == Screen.CloudRestore ||
        s == Screen.CloudOnboard

/** Screens that show or accept a recovery phrase or private key (LW-03 accessibility shield, LW-11 overlay guard). */
internal fun phraseOrSecretScreen(s: Screen): Boolean =
    s == Screen.ShowPhrase || s == Screen.Quiz || s is Screen.Reveal || s is Screen.RestoreInput || s is Screen.Export ||
        s == Screen.CloudRestore || s == Screen.CloudOnboard

internal fun readAndClearClipboard(ctx: android.content.Context, max: Int): String? {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return null
    val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.take(max)
    if (t != null) runCatching { cm.clearPrimaryClip() }
    return t
}

/**
 * LW-03 / LW-P2: true when an enabled accessibility service comes from an app outside the system image
 * (or cannot be identified). Such a service could read the phrase field or tap on the PIN pad on Android 12/13,
 * and on 14+ it can bypass the data-sensitive filter by declaring itself a tool.
 */
internal fun untrustedAccessibilityServiceActive(ctx: android.content.Context): Boolean = try {
    val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    if (am == null || !am.isEnabled) false else {
        am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info -> !systemImageApp(info.resolveInfo?.serviceInfo?.applicationInfo) }
    }
} catch (_: Exception) {
    true // fail towards hiding secrets
}

internal fun systemImageApp(app: android.content.pm.ApplicationInfo?): Boolean =
    app != null && (app.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
        android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
