package com.lockwallet.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lockwallet.app.ui.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Private, non-exported BroadcastReceiver (`android:exported="false"`) dedicated exclusively to
 * Android [PackageInstaller] session status callbacks (R1 / R7).
 */
class UpdateStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        AppUpdater.handleInstallerBroadcast(context, intent)
    }
}

/**
 * Cryptographically verified self-updater against the official GitHub repository, with
 * Play Store-style background progress and hardened private installer callback routing (R1 / R7).
 *
 * Security model:
 *  1. Strict HTTPS + pinned GitHub hosts (`api.github.com`, `github.com`,
 *     `objects.githubusercontent.com`, `release-assets.githubusercontent.com`),
 *     with manual redirect checking so redirects cannot escape the pinned host set.
 *     Every connection additionally requires TLS certificate pinning (M-33):
 *     the presented chain must contain a pinned CA public key (SPKI SHA-256)
 *     for that host, so a compromised or coerced system CA alone can no longer
 *     MITM the release metadata, the `.sha256` digest, or the APK. The default
 *     trust manager still performs full chain/hostname validation first;
 *     pinning is an extra check, never a replacement. Hostname verification
 *     is left at the platform default.
 *  2. SHA-256 verification of the downloaded APK against `LockWallet.apk.sha256`
 *     using constant-time comparison (`MessageDigest.isEqual`), re-verified while streaming
 *     into `PackageInstaller.Session` (zero TOCTOU).
 *  3. Anti-downgrade check (`archiveVersionCode > installedVersionCode`), single-signer enforcement,
 *     and exact package-name pinning (`com.lockwallet.app`).
 *  4. Signing-certificate pinning: the downloaded APK's signing certificate SHA-256
 *     must match the currently installed app's signing certificate SHA-256 in constant time.
 *  5. Private callback isolation (R1 / R7): `PackageInstaller.Session.commit()` targets the explicit,
 *     non-exported [UpdateStatusReceiver] class (`Context.applicationContext`, never `context.javaClass`)
 *     carrying a 128-bit per-session random token. Any confirmation `EXTRA_INTENT` is sanitized
 *     (no URI grant flags, no ClipData, system-only activity resolution via `MATCH_SYSTEM_ONLY`).
 *  6. Tag/asset/version binding (M-34): a release is only offered when its tag is a plain dotted
 *     version strictly newer than the installed `versionName`; draft/prerelease flags are rejected
 *     even though `/releases/latest` already excludes them server-side; asset URLs must be exactly
 *     the canonical `releases/download/<tag>/<asset>` URL of this repo; a `knownRelease` is
 *     revalidated before download; and the downloaded APK's manifest `versionName` must equal the
 *     tag while its `versionCode` must stay strictly above the installed one.
 */
object AppUpdater {
    const val REPO_OWNER = "ChristopherKirstusCamargo"
    const val REPO_NAME = "LockWallet"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val APK_ASSET_NAME = "LockWallet.apk"
    const val SHA256_ASSET_NAME = "LockWallet.apk.sha256"
    const val OFFICIAL_SIGNING_CERT_SHA256 = "1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a"

    /**
     * M-33 — TLS certificate (SPKI) pins for the updater's GitHub hosts.
     *
     * Each value is `Base64(SHA-256(SubjectPublicKeyInfo))` of an issuing CA
     * certificate, HPKP-style. Two pins per host group (issuing intermediate +
     * cross-signed root) so a routine intermediate rotation under the same root
     * keeps updates working, while a certificate from any other CA — including
     * a compromised/coerced system CA — is rejected.
     *
     * The short-lived leaf certificates (~90 days, ACME-rotated) are deliberately
     * NOT pinned: pinning them would break the updater on every GitHub rotation.
     *
     * Pins captured 2026-12-06 from the live chains and cross-checked against
     * independent SSL checkers (intermediate/root SHA-256 fingerprints match):
     *  - `api.github.com` / `github.com`: Sectigo Public Server Authentication
     *    CA DV E36 (intermediate, to 2036-03-21) + Sectigo Public Server
     *    Authentication Root E46 (cross-signed root, to 2038-01-18).
     *  - `objects.githubusercontent.com` / `release-assets.githubusercontent.com`:
     *    Let's Encrypt YR1 (intermediate, to 2028-09-02) + ISRG Root YR
     *    (cross-signed root, to 2032-09-02).
     *
     * Rotation duty: if GitHub changes CA or the pinned roots approach expiry,
     * update these pins in the same release that ships the new chain and keep
     * the old pin until the new chain is live (never ship a release with only
     * an unverified pin). A pin mismatch fails CLOSED: the update check fails
     * and the user keeps the installed version — it can never install code
     * from an unpinned channel.
     */
    private const val SECTIGO_E36_SPKI_PIN = "ZSagvDzjltLkewXEBuDxIzpW/dpVw1Juvvmd0hhkzdY="
    private const val SECTIGO_E46_SPKI_PIN = "sLVjNUaFYfW7n6EtgBeEpjOlcnBdNPMrZDRF36iwBdE="
    private const val LETSENCRYPT_YR1_SPKI_PIN = "LoMHBotttiDko50Gi13uXW71eIy7LAttI+rYT8wXF4w="
    private const val LETSENCRYPT_ROOT_YR_SPKI_PIN = "fk6IOKit1ild5647BH06ujSIq5XbCgqlbYl6ANhhi88="

    internal val TLS_SPKI_PINS: Map<String, Set<String>> = mapOf(
        "api.github.com" to setOf(SECTIGO_E36_SPKI_PIN, SECTIGO_E46_SPKI_PIN),
        "github.com" to setOf(SECTIGO_E36_SPKI_PIN, SECTIGO_E46_SPKI_PIN),
        "objects.githubusercontent.com" to setOf(LETSENCRYPT_YR1_SPKI_PIN, LETSENCRYPT_ROOT_YR_SPKI_PIN),
        "release-assets.githubusercontent.com" to setOf(LETSENCRYPT_YR1_SPKI_PIN, LETSENCRYPT_ROOT_YR_SPKI_PIN),
    )

    /** SPKI pins for [host] (case-insensitive), or null if the host is not a pinned update host. */
    internal fun pinsForHost(host: String): Set<String>? = TLS_SPKI_PINS[host.lowercase()]

    /**
     * HPKP-style pin of [cert]: Base64(SHA-256(DER SubjectPublicKeyInfo)).
     * `cert.publicKey.encoded` is exactly the SPKI encoding.
     */
    internal fun spkiSha256Pin(cert: X509Certificate): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
        Base64.getEncoder().encodeToString(digest)
    }.getOrNull()

    /** True if any certificate in [chain] carries a public key in [pins]. */
    internal fun chainMatchesPins(chain: Array<X509Certificate>, pins: Set<String>): Boolean =
        chain.any { cert -> spkiSha256Pin(cert)?.let { it in pins } == true }

    /**
     * M-33: trust manager that first runs the platform default validation
     * (chain building, expiry, revocation as configured, trust anchors) and
     * then requires a pinned CA public key in the presented chain. Pinning is
     * additive — it never bypasses or weakens default validation — and fails
     * closed with [CertificateException] on mismatch. Hostname verification is
     * untouched (platform default `HttpsURLConnection` verifier).
     */
    private class PinningTrustManager(
        private val delegate: X509TrustManager,
        private val host: String,
        private val pins: Set<String>,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            delegate.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            delegate.checkServerTrusted(chain, authType)
            if (!chainMatchesPins(chain, pins)) {
                throw CertificateException(
                    "TLS pin mismatch for $host: presented chain carries none of the pinned CA keys",
                )
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
    }

    private val pinnedSocketFactories = ConcurrentHashMap<String, javax.net.ssl.SSLSocketFactory>()

    /**
     * M-33: `SSLSocketFactory` for [host] whose trust manager enforces the host's
     * SPKI pins on top of default validation. Cached per host. Throws [IOException]
     * (fail closed) when no pins are configured or no default trust manager exists.
     */
    internal fun pinnedSocketFactoryFor(host: String): javax.net.ssl.SSLSocketFactory {
        val normalized = host.lowercase()
        val pins = pinsForHost(normalized)
            ?: throw IOException("No TLS pins configured for update host $host")
        return pinnedSocketFactories.getOrPut(normalized) {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val defaultTm = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                ?: throw IOException("No default X509TrustManager available for TLS pinning")
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf<javax.net.ssl.TrustManager>(PinningTrustManager(defaultTm, normalized, pins)), SecureRandom())
            ctx.socketFactory
        }
    }

    const val ACTION_UPDATE_STATUS = "com.lockwallet.app.action.PACKAGE_UPDATE_STATUS"
    internal const val EXTRA_SESSION_TOKEN = "com.lockwallet.app.extra.SESSION_TOKEN"
    const val MAX_JSON_BYTES = 512 * 1024
    const val MAX_SHA_BYTES = 4096
    const val MAX_APK_BYTES = 128L * 1024L * 1024L
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 5
    private const val SESSION_TTL_MS = 30L * 60_000L
    // L-61: a per-read timeout does not bound a slow drip; these bound the whole transfer.
    private const val DOWNLOAD_DEADLINE_MS = 10L * 60_000L
    private const val METADATA_DEADLINE_MS = 60_000L

    private const val FORBIDDEN_URI_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rng = SecureRandom()
    @Volatile private var activeJob: Job? = null
    /** L-61: connection of the in-flight download/check, disconnected by [cancelUpdate]. */
    @Volatile private var activeConnection: HttpURLConnection? = null
    /** L-61: set by [cancelUpdate] so the coroutine failure path reports "cancelled". */
    @Volatile private var cancelRequested = false
    /** L-60: seam for post-install verification (production reads live package info). */
    internal var installedInfoProvider: (Context) -> ApkArchiveInfo? = { ctx -> installedArchiveInfo(ctx) }
    /** R4-S2: one background check/update at a time (the phase flag is only set inside the coroutine). */
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Test hook: whether a background check/update currently holds the single-flight guard. */
    internal val isBusyForTest: Boolean get() = busy.get()

    internal data class ActiveSession(
        val sessionId: Int,
        val token: String,
        val versionCode: Long,
        val tagName: String,
        val createdAtElapsedMs: Long,
    )

    private val activeSessions = ConcurrentHashMap<Int, ActiveSession>()

    sealed interface Phase {
        val progressFraction: Float? get() = null
        val isRunningInBackground: Boolean get() = false

        data object Idle : Phase
        data object Checking : Phase {
            override val progressFraction: Float = 0.06f
            override val isRunningInBackground: Boolean = true
        }
        data class UpToDate(val installedCode: Long, val releaseTag: String) : Phase
        data class Available(val release: ReleaseInfo, val installedCode: Long) : Phase
        data class PermissionRequired(val release: ReleaseInfo) : Phase
        data class Downloading(
            val release: ReleaseInfo,
            val bytesRead: Long,
            val totalBytes: Long,
        ) : Phase {
            override val progressFraction: Float
                get() = if (totalBytes > 0L) {
                    (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) * 0.82f + 0.06f
                } else 0.35f
            override val isRunningInBackground: Boolean = true
        }
        data class Verifying(val release: ReleaseInfo) : Phase {
            override val progressFraction: Float = 0.91f
            override val isRunningInBackground: Boolean = true
        }
        data class Installing(val release: ReleaseInfo, val versionCode: Long) : Phase {
            override val progressFraction: Float = 0.97f
            override val isRunningInBackground: Boolean = true
        }
        data class AwaitingConfirmation(
            val release: ReleaseInfo,
            val versionCode: Long,
            val confirmIntent: Intent,
        ) : Phase {
            override val progressFraction: Float = 0.99f
        }
        data class Installed(val tagName: String, val versionCode: Long) : Phase {
            override val progressFraction: Float = 1f
        }
        data class Failed(val message: String, val release: ReleaseInfo? = null) : Phase
    }

    sealed interface BroadcastOutcome {
        data object Accepted : BroadcastOutcome
        data class LaunchedConfirmation(val intent: Intent) : BroadcastOutcome
        data class Rejected(val reason: String) : BroadcastOutcome
    }

    /** Live Play Store-style background state observed by Settings / UpdateSheet. */
    var phase by mutableStateOf<Phase>(Phase.Idle)
        internal set

    /** Latest status reported back by Android's PackageInstaller callback. */
    var latestInstallStatus by mutableStateOf<String?>(null)

    val ALLOWED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    data class ReleaseInfo(
        val tagName: String,
        val apkUrl: String,
        val sha256Url: String,
        val expectedSha256Hex: String?,
        val notes: String,
    )

    data class ApkArchiveInfo(
        val packageName: String,
        val longVersionCode: Long,
        val signingCertSha256Hex: String,
        /** Manifest versionName (e.g. "5.13.0"); "" when the inspector could not read it. M-34: bound to the release tag. */
        val versionName: String = "",
    )

    fun interface ArchiveInspector {
        fun inspect(apkFile: File): ApkArchiveInfo?
    }

    sealed interface VerifyResult {
        data class Verified(
            val apkSha256Hex: String,
            val archiveInfo: ApkArchiveInfo,
        ) : VerifyResult

        data class Rejected(val reason: String) : VerifyResult
    }

    /** Builds the explicit, package-pinned callback Intent targeting the private [UpdateStatusReceiver] (R7). */
    internal fun buildStatusCallbackIntent(context: Context, sessionToken: String): Intent {
        val appCtx = context.applicationContext ?: context
        return Intent(appCtx, UpdateStatusReceiver::class.java)
            .setAction(ACTION_UPDATE_STATUS)
            .setPackage(appCtx.packageName)
            .putExtra(EXTRA_SESSION_TOKEN, sessionToken)
    }

    internal fun registerSessionForTest(
        sessionId: Int,
        token: String,
        versionCode: Long = 26L,
        tagName: String = "v5.5.0",
    ) {
        activeSessions[sessionId] = ActiveSession(sessionId, token, versionCode, tagName, SystemClock.elapsedRealtime())
    }

    internal fun clearSessionsForTest() {
        busy.set(false)
        activeSessions.clear()
        phase = Phase.Idle
        latestInstallStatus = null
        cancelRequested = false
        installedInfoProvider = { ctx -> installedArchiveInfo(ctx) }
    }

    /**
     * Validates and sanitizes the `EXTRA_INTENT` confirmation activity supplied by Android's
     * [PackageInstaller] on `STATUS_PENDING_USER_ACTION` (R1).
     *
     * Rejects any intent carrying URI grant flags, ClipData, non-package/content data schemes,
     * or resolving outside system-installed apps (`MATCH_SYSTEM_ONLY`).
     */
    internal fun sanitizeConfirmationIntent(context: Context, rawConfirm: Intent?): Intent? {
        if (rawConfirm == null) return null
        if ((rawConfirm.flags and FORBIDDEN_URI_FLAGS) != 0) return null
        if (rawConfirm.clipData != null) return null
        val scheme = rawConfirm.data?.scheme?.lowercase()
        if (scheme != null && scheme != "package" && scheme != "content") return null

        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val resolved = pm.resolveActivity(rawConfirm, PackageManager.MATCH_SYSTEM_ONLY) ?: return null
        val actInfo = resolved.activityInfo ?: return null
        val appFlags = actInfo.applicationInfo?.flags ?: 0
        val isSystem = (appFlags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        if (!isSystem) return null
        if (actInfo.packageName.isNullOrBlank() || actInfo.name.isNullOrBlank()) return null

        return Intent(rawConfirm).apply {
            component = ComponentName(actInfo.packageName, actInfo.name)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    /** Processes callbacks arriving at the private [UpdateStatusReceiver] (R1). */
    internal fun handleInstallerBroadcast(context: Context, intent: Intent?): BroadcastOutcome {
        if (intent == null || intent.action != ACTION_UPDATE_STATUS) {
            return BroadcastOutcome.Rejected("unexpected action")
        }
        val expectedComponent = ComponentName(context.packageName, UpdateStatusReceiver::class.java.name)
        if (intent.component != null && intent.component != expectedComponent) {
            return BroadcastOutcome.Rejected("unexpected component")
        }
        pruneExpiredSessions()
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val active = activeSessions[sessionId]
            ?: return BroadcastOutcome.Rejected("unknown or expired session id")
        val token = intent.getStringExtra(EXTRA_SESSION_TOKEN) ?: ""
        if (!MessageDigest.isEqual(active.token.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))) {
            return BroadcastOutcome.Rejected("session token mismatch")
        }
        val pkgName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
        if (!pkgName.isNullOrEmpty() && pkgName != context.packageName) {
            return BroadcastOutcome.Rejected("package mismatch")
        }

        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
        return when {
            status == PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val rawConfirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                val safeConfirm = sanitizeConfirmationIntent(context, rawConfirm)
                if (safeConfirm == null) {
                    activeSessions.remove(sessionId)
                    val msg = tr(
                        en = "Blocked invalid installer confirmation intent.",
                        zh = "已拦截无效的系统安装确认请求。",
                        hi = "अमान्य इंस्टॉलर पुष्टिकरण अनुरोध रोका गया।",
                        es = "Se bloqueó una solicitud de confirmación inválida.",
                        ar = "تم حظر طلب تأكيد تثبيت غير صالح.",
                        fr = "Intention de confirmation d’installation invalide bloquée.",
                        bn = "অবৈধ ইনস্টলার নিশ্চিতকরণ অনুরোধ ব্লক করা হয়েছে।",
                        pt = "Intenção de confirmação inválida bloqueada por segurança.",
                        id = "Permintaan konfirmasi penginstal tidak valid diblokir.",
                        ur = "غیر معتبر انسٹالر تصدیقی درخواست بلاک کر دی گئی۔",
                    )
                    latestInstallStatus = msg
                    phase = Phase.Failed(msg)
                    BroadcastOutcome.Rejected("unsafe confirmation intent")
                } else {
                    val currentRel = (phase as? Phase.Installing)?.release
                        ?: ReleaseInfo(active.tagName, "", "", null, "")
                    phase = Phase.AwaitingConfirmation(currentRel, active.versionCode, safeConfirm)
                    runCatching { context.startActivity(safeConfirm) }
                    BroadcastOutcome.LaunchedConfirmation(safeConfirm)
                }
            }
            status == PackageInstaller.STATUS_SUCCESS -> {
                // L-60: do not trust the session metadata alone — confirm the package
                // actually installed is ours, at the expected versionCode. When the
                // installed info is unavailable the session token + session checks
                // above are the only verification available, so accept as before.
                val installedNow = runCatching { installedInfoProvider(context) }.getOrNull()
                if (installedNow != null &&
                    (installedNow.packageName != context.packageName ||
                        installedNow.longVersionCode != active.versionCode)
                ) {
                    activeSessions.remove(sessionId)
                    val msg = tr(
                        en = "Update reported success but the installed build does not match.",
                        zh = "更新显示成功，但已安装的版本不匹配。",
                        hi = "अपडेट सफल बताया गया, पर इंस्टॉल किया गया बिल्ड मेल नहीं खाता।",
                        es = "La actualización informó éxito, pero la versión instalada no coincide.",
                        ar = "أبلغ التحديث عن النجاح لكن النسخة المثبتة غير مطابقة.",
                        fr = "La mise à jour signale un succès, mais la version installée ne correspond pas.",
                        bn = "আপডেট সফল বলেছে, কিন্তু ইনস্টল করা বিল্ড মিলছে না।",
                        pt = "A atualização informou sucesso, mas a versão instalada não confere.",
                        id = "Pembaruan dilaporkan berhasil, tetapi build terpasang tidak cocok.",
                        ur = "اپ ڈیٹ نے کامیابی بتائی لیکن انسٹال شدہ بلڈ مطابقت نہیں رکھتا۔",
                    )
                    latestInstallStatus = msg
                    phase = Phase.Failed(msg)
                    BroadcastOutcome.Rejected("installed package mismatch")
                } else {
                    activeSessions.remove(sessionId)
                    val msg = tr(
                        en = "Update installed successfully.",
                    zh = "更新已成功安装。",
                    hi = "अपडेट सफलतापूर्वक इंस्टॉल हो गया।",
                    es = "Actualización instalada correctamente.",
                    ar = "تم تثبيت التحديث بنجاح.",
                    fr = "Mise à jour installée avec succès.",
                    bn = "আপডেট সফলভাবে ইনস্টল হয়েছে।",
                    pt = "Atualização concluída com sucesso.",
                    id = "Pembaruan berhasil dipasang.",
                    ur = "اپ ڈیٹ کامیابی سے انسٹال ہو گئی۔",
                )
                    latestInstallStatus = msg
                    phase = Phase.Installed(active.tagName, active.versionCode)
                    BroadcastOutcome.Accepted
                }
            }
            status >= PackageInstaller.STATUS_FAILURE -> {
                activeSessions.remove(sessionId)
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(120)
                val base = tr(
                    en = "Installation cancelled or refused by Android",
                    zh = "安装已取消或被 Android 拒绝",
                    hi = "इंस्टॉलेशन रद्द किया गया या Android द्वारा अस्वीकार किया गया",
                    es = "Instalación cancelada o rechazada por Android",
                    ar = "تم إلغاء التثبيت أو رفضه بواسطة Android",
                    fr = "Installation annulée ou refusée par Android",
                    bn = "ইনস্টলেশন বাতিল বা Android দ্বারা প্রত্যাখ্যাত হয়েছে",
                    pt = "Instalação cancelada ou recusada pelo Android",
                    id = "Pemasangan dibatalkan atau ditolak oleh Android",
                    ur = "انسٹالیشن منسوخ کر دی گئی یا Android نے مسترد کر دی",
                )
                val msg = if (!detail.isNullOrBlank()) "$base ($detail)" else base
                latestInstallStatus = msg
                phase = Phase.Failed(msg)
                BroadcastOutcome.Accepted
            }
            else -> BroadcastOutcome.Rejected("unhandled status $status")
        }
    }

    private fun pruneExpiredSessions() {
        val now = SystemClock.elapsedRealtime()
        activeSessions.entries.removeIf { (_, s) -> now - s.createdAtElapsedMs > SESSION_TTL_MS }
    }

    /** Checks GitHub in the background without tying coroutine lifetime to any UI sheet. */
    fun checkInBackground(context: Context) {
        if (phase.isRunningInBackground || !busy.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        cancelRequested = false
        activeJob = bgScope.launch {
            try {
                phase = Phase.Checking
                latestInstallStatus = null
                val installed = installedArchiveInfo(appCtx)
                runCatching { fetchLatestRelease() }
                    .onSuccess { rel ->
                        // R4-S3 / M-34: only a tag PROVEN strictly newer may be offered as an
                        // update. isNewerTag returns null for an unparseable tag and false for a
                        // same/older one; both are "up to date", never Available — otherwise an
                        // old official build could be presented as new. This also covers the
                        // case where installed info is unreadable: an update we cannot prove
                        // newer must never be offered (the download would only fail later at
                        // verification, after costing the user up to 128 MB).
                        val isNewer = isNewerTag(rel.tagName, com.lockwallet.app.BuildConfig.VERSION_NAME) == true
                        phase = if (isNewer) {
                            Phase.Available(rel, installed?.longVersionCode ?: 0L)
                        } else {
                            Phase.UpToDate(installed?.longVersionCode ?: 0L, rel.tagName)
                        }
                    }
                    .onFailure { _ ->
                        phase = Phase.Failed(
                            if (cancelRequested) cancelledPhaseMessage() else tr(
                                en = "Could not check updates right now.",
                                zh = "当前无法查询更新。",
                                hi = "अभी अपडेट की जाँच नहीं हो सकी।",
                                es = "No se pudo consultar actualizaciones ahora.",
                                ar = "تعذر التحقق من التحديثات الآن.",
                                fr = "Impossible de vérifier les mises à jour.",
                                bn = "এখন আপডেট দেখা যায়নি।",
                                pt = "Não foi possível consultar atualizações agora.",
                                id = "Gagal memeriksa pembaruan saat ini.",
                                ur = "اس وقت اپ ڈیٹس چیک نہیں ہو سکیں۔",
                            ),
                        )
                    }
            } finally {
                busy.set(false)
            }
        }
    }

    /**
     * One-tap Play Store-style background update: fetches release metadata if needed, verifies
     * install permission, streams APK download with live byte progress, verifies SHA-256 + RSA-4096
     * certificate, and commits a session via [UpdateStatusReceiver]. The install itself
     * always goes through Android's confirmation UI (L-58: no USER_ACTION_NOT_REQUIRED).
     */
    fun startBackgroundUpdate(context: Context, knownRelease: ReleaseInfo? = null) {
        if (phase.isRunningInBackground || !busy.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        cancelRequested = false
        activeJob = bgScope.launch {
            try {
                latestInstallStatus = null
                val rel = knownRelease ?: run {
                    phase = Phase.Checking
                    try {
                        fetchLatestRelease()
                    } catch (_: Exception) {
                        // L-76: never surface a platform exception message (UnknownHostException,
                        // SSLException, …) — it can carry host/URL details. Fixed text only.
                        // A user cancellation is not a failure: report it as cancelled.
                        phase = Phase.Failed(if (cancelRequested) cancelledPhaseMessage() else "Falha ao consultar Release oficial.")
                        return@launch
                    }
                }
                // M-34: a cached/known release is never trusted blindly — revalidate the tag (plain
                // dotted version, strictly newer than installed) and the tag↔asset URL binding
                // before spending bandwidth on the download. A fresh fetch was already validated
                // by parseReleaseJson; revalidating it here too is harmless and keeps one gate.
                val revalidationError = validateKnownRelease(rel, com.lockwallet.app.BuildConfig.VERSION_NAME)
                if (revalidationError != null) {
                    phase = Phase.Failed(revalidationError, rel)
                    return@launch
                }
                if (!appCtx.packageManager.canRequestPackageInstalls()) {
                    phase = Phase.PermissionRequired(rel)
                    return@launch
                }
                phase = Phase.Downloading(rel, 0L, 0L)
                runCatching {
                    downloadVerifyAndInstall(
                        context = appCtx,
                        release = rel,
                        onDownloadProgress = { read, total ->
                            phase = Phase.Downloading(rel, read, total)
                        },
                        onStageVerifying = {
                            phase = Phase.Verifying(rel)
                        },
                        onStageInstalling = { verCode ->
                            phase = Phase.Installing(rel, verCode)
                        },
                    )
                }.onSuccess { vr ->
                    if (vr is VerifyResult.Rejected) {
                        phase = Phase.Failed(vr.reason, rel)
                    }
                }.onFailure { _ ->
                    phase = Phase.Failed(
                        if (cancelRequested) cancelledPhaseMessage() else tr(
                            en = "Failed to download or verify update.",
                            zh = "下载或验证更新失败。",
                            hi = "अपडेट डाउनलोड या सत्यापित करने में विफल।",
                            es = "Error al descargar o verificar actualización.",
                            ar = "فشل تنزيل أو فحص التحديث.",
                            fr = "Échec du téléchargement ou de la vérification.",
                            bn = "ডাউনলোড বা যাচাই ব্যর্থ হয়েছে।",
                            pt = "Falha ao baixar ou verificar atualização.",
                            id = "Gagal mengunduh atau memverifikasi pembaruan.",
                            ur = "اپ ڈیٹ ڈاؤن لوڈ یا تصدیق میں ناکامی۔",
                        ),
                        rel,
                    )
                }
            } finally {
                busy.set(false)
            }
        }
    }

    /** Automatically resumes a pending update once the user grants install-unknown-apps in Android Settings. */
    fun resumeIfPermissionGranted(context: Context) {
        val p = phase
        if (p is Phase.PermissionRequired && context.packageManager.canRequestPackageInstalls()) {
            startBackgroundUpdate(context, p.release)
        }
    }

    private fun cancelledPhaseMessage(): String = tr(
        en = "Update cancelled.",
        zh = "更新已取消。",
        hi = "अपडेट रद्द कर दिया गया।",
        es = "Actualización cancelada.",
        ar = "تم إلغاء التحديث.",
        fr = "Mise à jour annulée.",
        bn = "আপডেট বাতিল করা হয়েছে।",
        pt = "Atualização cancelada.",
        id = "Pembaruan dibatalkan.",
        ur = "اپ ڈیٹ منسوخ کر دی گئی۔",
    )

    /**
     * L-61: cancels an in-flight check, download or verification. The active HTTP
     * connection is disconnected so a stalled read aborts immediately instead of
     * waiting out the per-read timeout; the coroutine's `finally` releases `busy`,
     * so the updater can never stay stuck. No-op once the installer session is
     * committed (Installing and later): the install is then owned by Android's
     * PackageInstaller and the user finishes or abandons it in the system UI.
     */
    fun cancelUpdate() {
        val p = phase
        if (p is Phase.Checking || p is Phase.Downloading || p is Phase.Verifying) {
            cancelRequested = true
            activeConnection?.disconnect()
            activeJob?.cancel()
            phase = Phase.Failed(cancelledPhaseMessage())
        }
    }

    /**
     * Parses a plain dotted version ("v5.10.0", "5.9.1", "5.12") into its numeric components.
     * Returns null for anything else (pre-release suffixes, build metadata, free-form tags,
     * empty strings, overlong input). M-34: a tag that does not parse here is never an update.
     */
    internal fun parseDottedVersion(v: String): List<Int>? {
        val t = v.trim().removePrefix("v").removePrefix("V")
        if (t.isEmpty() || t.length > 32 || !Regex("^[0-9]+(\\.[0-9]+){0,3}$").matches(t)) return null
        return t.split('.').map { it.toIntOrNull() ?: return null }
    }

    /** Canonical dotted versionName implied by a release tag ("v5.13.0" -> "5.13.0"), or null if unparseable. */
    internal fun versionNameFromTag(tag: String): String? =
        parseDottedVersion(tag)?.joinToString(".")

    /**
     * Compares a release tag ("v5.10.0", "5.9.1") with the installed versionName numerically.
     * true = newer, false = same or older, null = not a plain dotted version.
     * Callers must treat null as "not an update" (never `Phase.Available`): an unparseable tag
     * cannot be proven newer, so offering it would let an old official build be presented as new (M-34).
     */
    fun isNewerTag(tag: String, installedVersionName: String): Boolean? {
        val a = parseDottedVersion(tag) ?: return null
        val b = parseDottedVersion(installedVersionName) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * The only asset URL a release of this repo may carry for [assetName] under [tag]:
     * the canonical GitHub `releases/download` URL. `browser_download_url` from the GitHub API
     * always has exactly this form; anything else (another repo, another tag, another host,
     * query string, different asset) is not bound to this release and is rejected (M-34).
     * Redirects to the pinned storage hosts during the actual download are still allowed
     * by [validateUpdateUrl] inside [openPinnedConnection]; this check binds the JSON claim.
     */
    internal fun expectedAssetUrl(tag: String, assetName: String): String =
        "https://github.com/$REPO_OWNER/$REPO_NAME/releases/download/$tag/$assetName"

    /**
     * Revalidates a release that was obtained earlier (e.g. a cached `knownRelease` handed to
     * [startBackgroundUpdate]) before any download starts. Returns an error message, or null
     * when the release is still a legitimate, strictly newer update for [installedVersionName].
     * Checks: plain dotted tag, tag strictly newer than installed, and both asset URLs exactly
     * equal to the canonical `releases/download/<tag>/<asset>` URLs of this repo (M-34).
     */
    internal fun validateKnownRelease(release: ReleaseInfo, installedVersionName: String): String? {
        if (versionNameFromTag(release.tagName) == null) {
            return "Release com tag inválida (${release.tagName.take(40)}): não é uma versão identificável."
        }
        if (isNewerTag(release.tagName, installedVersionName) != true) {
            return "Release ${release.tagName} não é mais nova que a instalada ($installedVersionName)."
        }
        if (release.apkUrl != expectedAssetUrl(release.tagName, APK_ASSET_NAME) ||
            release.sha256Url != expectedAssetUrl(release.tagName, SHA256_ASSET_NAME)
        ) {
            return "URLs dos artefatos não correspondem à tag ${release.tagName} da Release oficial."
        }
        return null
    }

    /** Validates that [rawUrl] is HTTPS, has no userinfo/fragment, and points strictly to a pinned GitHub host. */
    fun validateUpdateUrl(rawUrl: String): URI? {
        val trimmed = rawUrl.trim()
        val u = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        if (u.scheme?.lowercase() != "https") return null
        if (u.rawUserInfo != null || u.rawFragment != null) return null
        val host = u.host?.lowercase() ?: return null
        if (host !in ALLOWED_HOSTS) return null
        if (u.port != -1 && u.port != 443) return null
        return u
    }

    fun parseReleaseJson(jsonText: String): ReleaseInfo {
        val root = JSONObject(jsonText)
        val tag = root.optString("tag_name").trim()
        require(tag.isNotEmpty()) { "Release sem tag válida." }
        // M-34 (defesa em profundidade): /releases/latest já exclui drafts e pré-releases no
        // servidor (documentação GitHub), mas o código nunca verificava os flags — um dia o
        // endpoint ou o chamador pode mudar, e um JSON fora do padrão não pode vazar como update.
        require(!root.optBoolean("draft", false)) { "Release é rascunho (draft) e não pode ser oferecida como update." }
        require(!root.optBoolean("prerelease", false)) { "Release é pré-release e não pode ser oferecida como update." }
        // M-34: tag fora do padrão de versão pontilhada nunca vira update — isNewerTag
        // retornaria null e checkInBackground a ofereceria como Available.
        require(versionNameFromTag(tag) != null) { "Release com tag fora do padrão de versão ($tag)." }
        val assets = root.optJSONArray("assets")
            ?: throw IllegalArgumentException("Release sem artefatos.")
        var apkUrl: String? = null
        var shaUrl: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            if (name == APK_ASSET_NAME) apkUrl = url
            if (name == SHA256_ASSET_NAME) shaUrl = url
        }
        // M-34: além de host/esquema (validateUpdateUrl), a URL do artefato tem de ser
        // exatamente a URL canônica desta tag neste repo — nada amarrava a URL à tag antes.
        val validApk = apkUrl?.takeIf { it == expectedAssetUrl(tag, APK_ASSET_NAME) && validateUpdateUrl(it) != null }
            ?: throw IllegalArgumentException("APK oficial ausente ou com URL inválida na Release.")
        val validSha = shaUrl?.takeIf { it == expectedAssetUrl(tag, SHA256_ASSET_NAME) && validateUpdateUrl(it) != null }
            ?: throw IllegalArgumentException("Arquivo .sha256 oficial ausente ou com URL inválida na Release.")
        val body = root.optString("body", "").take(1000)
        return ReleaseInfo(tag, validApk, validSha, null, body)
    }

    /** Extracts a canonical lowercase 64-char hex SHA-256 digest from `.sha256` file content. */
    fun parseSha256File(text: String): String? {
        val token = text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: return null
        if (token.length != 64 || !token.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return token
    }

    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.trim().lowercase()
        if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return ByteArray(32) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun sha256File(file: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest()
    }

    /**
     * Pure cryptographic + policy verification of a downloaded update APK.
     * Checks SHA-256, package name, strict version increase, and constant-time signing certificate match.
     *
     * L-62: the official-certificate pin is required (no `null` default). A caller
     * that omits it would silently fall back to TOFU against whatever key
     * sideloaded the current install; that default must not exist.
     */
    fun verifyDownloadedApk(
        apkFile: File,
        expectedSha256Hex: String,
        installedPackageName: String,
        installedVersionCode: Long,
        installedCertSha256Hex: String,
        inspector: ArchiveInspector,
        pinnedOfficialCertSha256Hex: String,
        /** M-34: manifest versionName the APK must carry (derived from the release tag, e.g. "5.13.0"); null skips the check. */
        expectedVersionName: String? = null,
    ): VerifyResult {
        if (!apkFile.isFile || apkFile.length() <= 0L || apkFile.length() > MAX_APK_BYTES) {
            return VerifyResult.Rejected("Arquivo APK inválido ou fora do limite de tamanho.")
        }
        val expectedDigest = hexToBytes(expectedSha256Hex)
            ?: return VerifyResult.Rejected("Digest SHA-256 esperado inválido.")
        val installedCertBytes = hexToBytes(installedCertSha256Hex)
            ?: return VerifyResult.Rejected("Certificado instalado indisponível para verificação.")
        val officialCertBytes = hexToBytes(pinnedOfficialCertSha256Hex)
            ?: return VerifyResult.Rejected("Certificado oficial fixado inválido.")

        val actualDigest = sha256File(apkFile)
        if (!MessageDigest.isEqual(actualDigest, expectedDigest)) {
            return VerifyResult.Rejected("SHA-256 do APK baixado não confere com a publicação oficial.")
        }

        val info = inspector.inspect(apkFile)
            ?: return VerifyResult.Rejected("Não foi possível inspecionar o certificado e o manifesto do APK.")
        if (info.packageName != installedPackageName) {
            return VerifyResult.Rejected("Identificador de pacote divergente (${info.packageName}).")
        }
        if (info.longVersionCode <= installedVersionCode) {
            return VerifyResult.Rejected("A versão publicada (${info.longVersionCode}) não é mais nova que a instalada ($installedVersionCode).")
        }
        // M-34: bind the downloaded APK to the release tag — the manifest versionName must be
        // exactly the version the tag announces. Without this, an official APK of a different
        // (older) version could be served under a newer tag and pass the checks above.
        // NOTE: there is no tag→versionCode mapping in the GitHub release metadata, so a strict
        // versionCode equality check is impossible from the API alone; the enforceable binding
        // is tag→versionName here plus versionCode strictly above installed.
        if (expectedVersionName != null) {
            if (info.versionName.isEmpty() || info.versionName != expectedVersionName) {
                return VerifyResult.Rejected("A versão do APK baixado (${info.versionName.ifEmpty { "desconhecida" }}) diverge da tag da release ($expectedVersionName).")
            }
        }
        val archiveCertBytes = hexToBytes(info.signingCertSha256Hex)
            ?: return VerifyResult.Rejected("Certificado do APK baixado inválido.")
        if (!MessageDigest.isEqual(archiveCertBytes, installedCertBytes)) {
            return VerifyResult.Rejected("Assinatura digital divergente! O certificado do APK não corresponde à chave desta instalação.")
        }
        // UPD-SIG: pin against compile-time official certificate so TOFU sideloading cannot poison future updates.
        if (!MessageDigest.isEqual(archiveCertBytes, officialCertBytes)) {
            return VerifyResult.Rejected("Certificado do APK não corresponde à chave oficial compilada no Lock Wallet.")
        }
        return VerifyResult.Verified(bytesToHex(actualDigest), info)
    }

    fun installedArchiveInfo(context: Context): ApkArchiveInfo? = runCatching {
        val pm = context.packageManager
        val pkg = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_SIGNING_CERTIFICATES,
        )
        if (pkg.signingInfo?.hasMultipleSigners() == true) return@runCatching null
        val signers = pkg.signingInfo?.apkContentsSigners
        val firstCert = signers?.singleOrNull()?.toByteArray() ?: return@runCatching null
        val certSha = bytesToHex(MessageDigest.getInstance("SHA-256").digest(firstCert))
        ApkArchiveInfo(pkg.packageName, pkg.longVersionCode, certSha, pkg.versionName ?: "")
    }.getOrNull()

    fun androidArchiveInspector(context: Context): ArchiveInspector = ArchiveInspector { apkFile ->
        runCatching {
            val pm = context.packageManager
            val pkg = pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.GET_SIGNING_CERTIFICATES,
            ) ?: return@runCatching null
            if (pkg.signingInfo?.hasMultipleSigners() == true) return@runCatching null
            val signers = pkg.signingInfo?.apkContentsSigners
            val firstCert = signers?.singleOrNull()?.toByteArray() ?: return@runCatching null
            val certSha = bytesToHex(MessageDigest.getInstance("SHA-256").digest(firstCert))
            ApkArchiveInfo(pkg.packageName, pkg.longVersionCode, certSha, pkg.versionName ?: "")
        }.getOrNull()
    }

    /** Fetches latest release metadata from GitHub API and resolves the expected `.sha256` digest. */
    fun fetchLatestRelease(): ReleaseInfo {
        val json = downloadText(LATEST_RELEASE_API, MAX_JSON_BYTES, accept = "application/vnd.github+json")
        val info = parseReleaseJson(json)
        val shaText = downloadText(info.sha256Url, MAX_SHA_BYTES, accept = "application/octet-stream")
        val digest = parseSha256File(shaText)
            ?: throw IOException("Formato inválido em ${SHA256_ASSET_NAME}.")
        return info.copy(expectedSha256Hex = digest)
    }

    /**
     * Downloads, cryptographically verifies, and hands off an update APK to Android's [PackageInstaller].
     * Re-hashes the exact bytes written into the installer session (eliminating TOCTOU) and deletes temp files.
     */
    fun downloadVerifyAndInstall(
        context: Context,
        release: ReleaseInfo,
        onDownloadProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
        onStageVerifying: (() -> Unit)? = null,
        onStageInstalling: ((versionCode: Long) -> Unit)? = null,
    ): VerifyResult {
        val appCtx = context.applicationContext ?: context
        latestInstallStatus = null
        val installed = installedArchiveInfo(appCtx)
            ?: return VerifyResult.Rejected("Não foi possível ler o certificado da instalação atual.")
        val expectedSha = release.expectedSha256Hex
            ?: return VerifyResult.Rejected("SHA-256 esperado ausente.")
        val expectedDigest = hexToBytes(expectedSha)
            ?: return VerifyResult.Rejected("Digest SHA-256 esperado inválido.")
        val tmpDir = File(appCtx.cacheDir, "updates").apply {
            mkdirs()
            listFiles()?.forEach { stale -> runCatching { stale.delete() } }
        }
        val tmpApk = File(tmpDir, "update-${System.nanoTime()}.apk")
        try {
            downloadFile(release.apkUrl, tmpApk, MAX_APK_BYTES, onDownloadProgress)
            onStageVerifying?.invoke()
            val expectedLength = tmpApk.length()
            val result = verifyDownloadedApk(
                apkFile = tmpApk,
                expectedSha256Hex = expectedSha,
                installedPackageName = installed.packageName,
                installedVersionCode = installed.longVersionCode,
                installedCertSha256Hex = installed.signingCertSha256Hex,
                inspector = androidArchiveInspector(appCtx),
                pinnedOfficialCertSha256Hex = OFFICIAL_SIGNING_CERT_SHA256,
                // M-34: the APK's manifest versionName must equal the release tag.
                expectedVersionName = versionNameFromTag(rel.tagName),
            )
            if (result is VerifyResult.Verified) {
                onStageInstalling?.invoke(result.archiveInfo.longVersionCode)
                installVerifiedApk(
                    appCtx = appCtx,
                    apkFile = tmpApk,
                    expectedDigest = expectedDigest,
                    expectedLength = expectedLength,
                    versionCode = result.archiveInfo.longVersionCode,
                    tagName = release.tagName,
                )
            }
            return result
        } finally {
            tmpApk.delete()
        }
    }

    private fun installVerifiedApk(
        appCtx: Context,
        apkFile: File,
        expectedDigest: ByteArray,
        expectedLength: Long,
        versionCode: Long,
        tagName: String,
    ) {
        val installer = appCtx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(appCtx.packageName)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // L-58: deliberately NOT requesting USER_ACTION_NOT_REQUIRED. The default
            // (USER_ACTION_REQUIRED) keeps Android's own confirmation UI as the human
            // checkpoint before any install; asking the OS to dispense with it removed
            // the last confirmation for a privileged operation, with no re-authentication
            // anywhere in the update flow. STATUS_PENDING_USER_ACTION is handled via
            // our private UpdateStatusReceiver (Phase.AwaitingConfirmation).
        }
        val sessionId = installer.createSession(params)
        val tokenBytes = ByteArray(16).also(rng::nextBytes)
        val sessionToken = bytesToHex(tokenBytes)
        var committed = false
        installer.openSession(sessionId).use { session ->
            try {
                val md = MessageDigest.getInstance("SHA-256")
                var written = 0L
                FileInputStream(apkFile).use { input ->
                    session.openWrite("LockWallet.apk", 0, expectedLength).use { out ->
                        val buf = ByteArray(16_384)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            written += n
                            if (written > expectedLength) {
                                throw IOException("Tamanho do APK alterado durante a gravação da sessão.")
                            }
                            md.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                        session.fsync(out)
                    }
                }
                if (written != expectedLength || !MessageDigest.isEqual(md.digest(), expectedDigest)) {
                    throw IOException("Integridade SHA-256 falhou ao gravar a sessão de instalação.")
                }
                pruneExpiredSessions()
                activeSessions[sessionId] = ActiveSession(
                    sessionId = sessionId,
                    token = sessionToken,
                    versionCode = versionCode,
                    tagName = tagName,
                    createdAtElapsedMs = SystemClock.elapsedRealtime(),
                )
                val callbackIntent = buildStatusCallbackIntent(appCtx, sessionToken)
                val pending = PendingIntent.getBroadcast(
                    appCtx,
                    sessionId,
                    callbackIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
                committed = true
            } finally {
                if (!committed) {
                    activeSessions.remove(sessionId)
                    runCatching { session.abandon() }
                }
            }
        }
    }

    private fun openPinnedConnection(rawUrl: String, accept: String): HttpURLConnection {
        var currentUrl = rawUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = validateUpdateUrl(currentUrl)
                ?: throw IOException("Host ou esquema não autorizado para atualização.")
            val conn = (URL(uri.toASCIIString()).openConnection() as HttpURLConnection).apply {
                // M-33: every updater connection must present a chain containing a
                // pinned GitHub CA public key. Fail closed if this is not HTTPS or
                // no pinned factory exists for the host.
                if (this is HttpsURLConnection) {
                    sslSocketFactory = pinnedSocketFactoryFor(uri.host.lowercase())
                } else {
                    throw IOException("Update URL is not HTTPS.")
                }
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "LockWallet-Updater")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Redirecionamento inválido.")
                currentUrl = uri.resolve(loc).toASCIIString()
            } else if (code in 200..299) {
                activeConnection = conn
                return conn
            } else {
                conn.disconnect()
                // L-63: the updater deliberately uses the unauthenticated GitHub API
                // (no credential belongs in the app). A 403/429 is therefore usually
                // a shared-egress rate limit, not a broken updater — say so, so the
                // user retries later instead of assuming updates are unavailable.
                if (code == 403 || code == 429) {
                    throw IOException(
                        tr(
                            en = "GitHub is rate-limiting update checks right now. Try again later.",
                            zh = "GitHub 当前限制了更新查询，请稍后再试。",
                            hi = "GitHub अभी अपडेट जाँच सीमित कर रहा है। बाद में पुनः प्रयास करें।",
                            es = "GitHub está limitando las consultas de actualización. Inténtalo más tarde.",
                            ar = "GitHub يحدّ من عمليات التحقق من التحديثات الآن. حاول لاحقًا.",
                            fr = "GitHub limite actuellement les vérifications de mise à jour. Réessayez plus tard.",
                            bn = "GitHub এখন আপডেট যাচাই সীমিত করছে। পরে আবার চেষ্টা করুন।",
                            pt = "O GitHub está limitando as consultas de atualização no momento. Tente mais tarde.",
                            id = "GitHub sedang membatasi pemeriksaan pembaruan. Coba lagi nanti.",
                            ur = "GitHub اس وقت اپ ڈیٹ چیک محدود کر رہا ہے۔ بعد میں دوبارہ کوشش کریں۔",
                        ),
                    )
                }
                throw IOException("Falha HTTP $code ao consultar atualização.")
            }
        }
        throw IOException("Excesso de redirecionamentos.")
    }

    private fun downloadText(rawUrl: String, maxBytes: Int, accept: String): String {
        val conn = openPinnedConnection(rawUrl, accept)
        try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            // L-61: total deadline — a per-read timeout cannot bound a slow drip.
            val startedMs = SystemClock.elapsedRealtime()
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (SystemClock.elapsedRealtime() - startedMs > METADATA_DEADLINE_MS) {
                        throw IOException("Resposta excedeu o tempo total permitido.")
                    }
                    if (out.size() + n > maxBytes) throw IOException("Resposta excede o limite permitido.")
                    out.write(buf, 0, n)
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally {
            if (activeConnection === conn) activeConnection = null
            conn.disconnect()
        }
    }

    private fun downloadFile(
        rawUrl: String,
        target: File,
        maxBytes: Long,
        onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)? = null,
    ) {
        val conn = openPinnedConnection(rawUrl, "application/octet-stream")
        try {
            val len = conn.contentLengthLong
            if (len > maxBytes) throw IOException("APK excede o tamanho máximo.")
            val totalExpected = if (len > 0L) len else 0L
            var total = 0L
            var lastReported = 0L
            val buf = ByteArray(16_384)
            // L-61: total deadline — a per-read timeout cannot bound a slow drip that
            // keeps `busy` held and the updater unusable until the process dies.
            val startedMs = SystemClock.elapsedRealtime()
            onProgress?.invoke(0L, totalExpected)
            FileOutputStream(target).use { out ->
                conn.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (SystemClock.elapsedRealtime() - startedMs > DOWNLOAD_DEADLINE_MS) {
                            throw IOException("Download excedeu o tempo total permitido.")
                        }
                        total += n
                        if (total > maxBytes) throw IOException("APK excede o tamanho máximo.")
                        out.write(buf, 0, n)
                        if (onProgress != null && (total - lastReported >= 65_536L || total == totalExpected)) {
                            lastReported = total
                            onProgress(total, totalExpected)
                        }
                    }
                }
                out.fd.sync()
            }
            onProgress?.invoke(total, if (totalExpected > 0L) totalExpected else total)
        } finally {
            if (activeConnection === conn) activeConnection = null
            conn.disconnect()
        }
    }
}
