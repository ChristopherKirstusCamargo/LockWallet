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
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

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
 */
object AppUpdater {
    const val REPO_OWNER = "ChristopherKirstusCamargo"
    const val REPO_NAME = "LockWallet"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val APK_ASSET_NAME = "LockWallet.apk"
    const val SHA256_ASSET_NAME = "LockWallet.apk.sha256"
    const val OFFICIAL_SIGNING_CERT_SHA256 = "1705dd89a59e73164e3f5b1a68c8c78b314a2aea143039e26f12c169f1fbab6a"
    const val ACTION_UPDATE_STATUS = "com.lockwallet.app.action.PACKAGE_UPDATE_STATUS"
    internal const val EXTRA_SESSION_TOKEN = "com.lockwallet.app.extra.SESSION_TOKEN"
    const val MAX_JSON_BYTES = 512 * 1024
    const val MAX_SHA_BYTES = 4096
    const val MAX_APK_BYTES = 128L * 1024L * 1024L
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 5
    private const val SESSION_TTL_MS = 30L * 60_000L

    private const val FORBIDDEN_URI_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rng = SecureRandom()
    @Volatile private var activeJob: Job? = null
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
        activeJob = bgScope.launch {
            try {
                phase = Phase.Checking
                latestInstallStatus = null
                val installed = installedArchiveInfo(appCtx)
                runCatching { fetchLatestRelease() }
                    .onSuccess { rel ->
                        val currentTag = "v${com.lockwallet.app.BuildConfig.VERSION_NAME}"
                        // R4-S3: an older or equal tag is "up to date", never an update offer (the download would be
                        // rejected by the anti-downgrade check after costing the user up to 128 MB).
                        val notNewer = isNewerTag(rel.tagName, com.lockwallet.app.BuildConfig.VERSION_NAME) == false
                        phase = if (installed != null && (rel.tagName.equals(currentTag, ignoreCase = true) || notNewer)) {
                            Phase.UpToDate(installed.longVersionCode, rel.tagName)
                        } else {
                            Phase.Available(rel, installed?.longVersionCode ?: 0L)
                        }
                    }
                    .onFailure { err ->
                        phase = Phase.Failed(
                            err.message ?: tr(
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
     * certificate, and commits a `USER_ACTION_NOT_REQUIRED` session via [UpdateStatusReceiver].
     */
    fun startBackgroundUpdate(context: Context, knownRelease: ReleaseInfo? = null) {
        if (phase.isRunningInBackground || !busy.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        activeJob = bgScope.launch {
            try {
                latestInstallStatus = null
                val rel = knownRelease ?: run {
                    phase = Phase.Checking
                    try {
                        fetchLatestRelease()
                    } catch (e: Exception) {
                        phase = Phase.Failed(e.message ?: com.lockwallet.app.ui.UP.QUERY_FAILED)
                        return@launch
                    }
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
                }.onFailure { err ->
                    phase = Phase.Failed(
                        err.message ?: tr(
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

    /**
     * Compares a release tag ("v5.10.0", "5.9.1", "v5.XIII") with the installed versionName numerically.
     * Components after the first may be canonical Roman numerals (I..MMMCMXCIX): "5.XIII" equals 5.13.
     * true = newer, false = same or older, null = not a plain dotted version (let the verified install decide).
     */
    fun isNewerTag(tag: String, installedVersionName: String): Boolean? {
        fun parse(v: String): List<Int>? {
            val t = v.trim().removePrefix("v").removePrefix("V")
            if (t.isEmpty() || t.length > 32 || !Regex("^[0-9]+(\\.([0-9]+|[IVXLCDM]+)){0,3}$").matches(t)) return null
            return t.split('.').mapIndexed { i, p -> (p.toIntOrNull() ?: (if (i > 0) romanToInt(p) else null)) ?: return null }
        }
        val a = parse(tag) ?: return null
        val b = parse(installedVersionName) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Canonical Roman numeral (I..MMMCMXCIX) to its value; null for anything non-canonical ("IIII", "VX"). */
    fun romanToInt(r: String): Int? {
        if (r.isEmpty() || r.length > 15) return null
        val v = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
        var total = 0
        for (i in r.indices) {
            val cur = v[r[i]] ?: return null
            val next = if (i + 1 < r.length) v[r[i + 1]] ?: return null else 0
            total += if (cur < next) -cur else cur
        }
        return total.takeIf { it in 1..3999 && intToRoman(it) == r }
    }

    fun intToRoman(n: Int): String {
        require(n in 1..3999)
        val vals = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val syms = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var x = n
        val sb = StringBuilder()
        for (i in vals.indices) while (x >= vals[i]) { sb.append(syms[i]); x -= vals[i] }
        return sb.toString()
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

    /** LW2-06: the release asset must be served from this repository's own download path for this exact tag. */
    fun isOfficialAssetUrl(rawUrl: String, tag: String, assetName: String): Boolean {
        val u = validateUpdateUrl(rawUrl) ?: return false
        if (u.host?.lowercase() != "github.com" || u.rawQuery != null) return false
        return u.rawPath == "/$REPO_OWNER/$REPO_NAME/releases/download/$tag/$assetName"
    }

    fun parseReleaseJson(jsonText: String): ReleaseInfo {
        val root = JSONObject(jsonText)
        val tag = root.optString("tag_name").trim()
        require(tag.isNotEmpty()) { com.lockwallet.app.ui.UP.NO_TAG }
        // LW2-06: a tag outside the canonical version format is never offered as an update.
        require(tag.startsWith("v") && isNewerTag(tag, tag.removePrefix("v")) == false) { com.lockwallet.app.ui.UP.NO_TAG }
        val assets = root.optJSONArray("assets")
            ?: throw IllegalArgumentException(com.lockwallet.app.ui.UP.NO_ASSETS)
        var apkUrl: String? = null
        var shaUrl: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            // LW2-06: a duplicated official asset name is ambiguous; refuse the release instead of "last one wins".
            if (name == APK_ASSET_NAME) { require(apkUrl == null) { com.lockwallet.app.ui.UP.DUP_APK }; apkUrl = url }
            if (name == SHA256_ASSET_NAME) { require(shaUrl == null) { com.lockwallet.app.ui.UP.DUP_SHA }; shaUrl = url }
        }
        val validApk = apkUrl?.takeIf { validateUpdateUrl(it) != null && isOfficialAssetUrl(it, tag, APK_ASSET_NAME) }
            ?: throw IllegalArgumentException(com.lockwallet.app.ui.UP.APK_MISSING)
        val validSha = shaUrl?.takeIf { validateUpdateUrl(it) != null && isOfficialAssetUrl(it, tag, SHA256_ASSET_NAME) }
            ?: throw IllegalArgumentException(com.lockwallet.app.ui.UP.SHA_MISSING)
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
     */
    fun verifyDownloadedApk(
        apkFile: File,
        expectedSha256Hex: String,
        installedPackageName: String,
        installedVersionCode: Long,
        installedCertSha256Hex: String,
        inspector: ArchiveInspector,
        pinnedOfficialCertSha256Hex: String? = null,
    ): VerifyResult {
        if (!apkFile.isFile || apkFile.length() <= 0L || apkFile.length() > MAX_APK_BYTES) {
            return VerifyResult.Rejected(com.lockwallet.app.ui.UP.BAD_APK_FILE)
        }
        val expectedDigest = hexToBytes(expectedSha256Hex)
            ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.BAD_DIGEST)
        val installedCertBytes = hexToBytes(installedCertSha256Hex)
            ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.NO_INSTALLED_CERT)
        val officialCertBytes = pinnedOfficialCertSha256Hex?.let { hex ->
            hexToBytes(hex) ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.BAD_PINNED_CERT)
        }

        val actualDigest = sha256File(apkFile)
        if (!MessageDigest.isEqual(actualDigest, expectedDigest)) {
            return VerifyResult.Rejected(com.lockwallet.app.ui.UP.SHA_MISMATCH)
        }

        val info = inspector.inspect(apkFile)
            ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.CANT_INSPECT)
        if (info.packageName != installedPackageName) {
            val packageName = info.packageName
            return VerifyResult.Rejected(
                tr(
                    en = "The update has a different package ID ($packageName).",
                    zh = "更新包的应用标识符不同（$packageName）。",
                    hi = "अपडेट की पैकेज आईडी अलग है ($packageName)।",
                    es = "La actualización tiene un identificador de paquete distinto ($packageName).",
                    ar = "معرّف حزمة التحديث مختلف ($packageName).",
                    fr = "L’identifiant de paquet de la mise à jour est différent ($packageName).",
                    bn = "আপডেটের প্যাকেজ আইডি আলাদা ($packageName)।",
                    pt = "A atualização tem um identificador de pacote diferente ($packageName).",
                    id = "Pembaruan memiliki ID paket yang berbeda ($packageName).",
                    ur = "اپ ڈیٹ کا پیکیج شناخت کنندہ مختلف ہے ($packageName)۔",
                ),
            )
        }
        if (info.longVersionCode <= installedVersionCode) {
            return VerifyResult.Rejected(com.lockwallet.app.ui.UP.notNewer(info.longVersionCode, installedVersionCode.toLong()))
        }
        val archiveCertBytes = hexToBytes(info.signingCertSha256Hex)
            ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.BAD_APK_CERT)
        if (!MessageDigest.isEqual(archiveCertBytes, installedCertBytes)) {
            return VerifyResult.Rejected(com.lockwallet.app.ui.UP.SIG_MISMATCH)
        }
        // UPD-SIG: pin against compile-time official certificate so TOFU sideloading cannot poison future updates.
        if (officialCertBytes != null && !MessageDigest.isEqual(archiveCertBytes, officialCertBytes)) {
            return VerifyResult.Rejected(com.lockwallet.app.ui.UP.NOT_OFFICIAL_KEY)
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
        ApkArchiveInfo(pkg.packageName, pkg.longVersionCode, certSha)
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
            ApkArchiveInfo(pkg.packageName, pkg.longVersionCode, certSha)
        }.getOrNull()
    }

    /** Fetches latest release metadata from GitHub API and resolves the expected `.sha256` digest. */
    fun fetchLatestRelease(): ReleaseInfo {
        val json = downloadText(LATEST_RELEASE_API, MAX_JSON_BYTES, accept = "application/vnd.github+json")
        val info = parseReleaseJson(json)
        val shaText = downloadText(info.sha256Url, MAX_SHA_BYTES, accept = "application/octet-stream")
        val digest = parseSha256File(shaText)
            ?: throw IOException(com.lockwallet.app.ui.UP.badFormat(SHA256_ASSET_NAME))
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
            ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.CANT_READ_CERT)
        val expectedSha = release.expectedSha256Hex
            ?: return VerifyResult.Rejected(
                tr(
                    en = "The expected SHA-256 digest is missing.",
                    zh = "缺少预期的 SHA-256 摘要。",
                    hi = "अपेक्षित SHA-256 डाइजेस्ट मौजूद नहीं है।",
                    es = "Falta el resumen SHA-256 esperado.",
                    ar = "بصمة SHA-256 المتوقعة مفقودة.",
                    fr = "L’empreinte SHA-256 attendue est manquante.",
                    bn = "প্রত্যাশিত SHA-256 ডাইজেস্ট পাওয়া যায়নি।",
                    pt = "O resumo SHA-256 esperado está ausente.",
                    id = "Digest SHA-256 yang diharapkan tidak tersedia.",
                    ur = "متوقع SHA-256 ڈائجسٹ موجود نہیں ہے۔",
                ),
            )
        val expectedDigest = hexToBytes(expectedSha)
            ?: return VerifyResult.Rejected(com.lockwallet.app.ui.UP.BAD_DIGEST)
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
            // API 31+ (minSdk = 31): enables silent Play Store-style self-update whenever OS policy permits,
            // falling back cleanly to STATUS_PENDING_USER_ACTION via our private UpdateStatusReceiver.
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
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
                                throw IOException(com.lockwallet.app.ui.UP.SIZE_CHANGED)
                            }
                            md.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                        session.fsync(out)
                    }
                }
                if (written != expectedLength || !MessageDigest.isEqual(md.digest(), expectedDigest)) {
                    throw IOException(com.lockwallet.app.ui.UP.INTEGRITY_FAILED)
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
                ?: throw IOException(com.lockwallet.app.ui.UP.HOST_DENIED)
            val conn = (URL(uri.toASCIIString()).openConnection() as HttpURLConnection).apply {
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
                if (loc.isNullOrBlank()) throw IOException(com.lockwallet.app.ui.UP.BAD_REDIRECT)
                currentUrl = uri.resolve(loc).toASCIIString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                throw IOException(com.lockwallet.app.ui.UP.httpFail(code))
            }
        }
        throw IOException(com.lockwallet.app.ui.UP.TOO_MANY_REDIRECTS)
    }

    private fun downloadText(rawUrl: String, maxBytes: Int, accept: String): String {
        val conn = openPinnedConnection(rawUrl, accept)
        try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) throw IOException(com.lockwallet.app.ui.UP.RESPONSE_TOO_BIG)
                    out.write(buf, 0, n)
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally {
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
            if (len > maxBytes) throw IOException(com.lockwallet.app.ui.UP.APK_TOO_BIG)
            val totalExpected = if (len > 0L) len else 0L
            var total = 0L
            var lastReported = 0L
            val buf = ByteArray(16_384)
            onProgress?.invoke(0L, totalExpected)
            FileOutputStream(target).use { out ->
                conn.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw IOException(com.lockwallet.app.ui.UP.APK_TOO_BIG)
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
            conn.disconnect()
        }
    }
}
