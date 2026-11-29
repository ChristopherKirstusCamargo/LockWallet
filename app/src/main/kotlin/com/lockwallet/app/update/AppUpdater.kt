package com.lockwallet.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

/**
 * Cryptographically verified self-updater against the official GitHub repository.
 *
 * Security model:
 *  1. Strict HTTPS + pinned GitHub hosts (`api.github.com`, `github.com`,
 *     `objects.githubusercontent.com`, `release-assets.githubusercontent.com`),
 *     with manual redirect checking so redirects cannot escape the pinned host set.
 *  2. SHA-256 verification of the downloaded APK against `LockWallet.apk.sha256`
 *     using constant-time comparison (`MessageDigest.isEqual`).
 *  3. Anti-downgrade check (`archiveVersionCode > installedVersionCode`) and exact
 *     package-name pinning (`com.lockwallet.app`).
 *  4. Signing-certificate pinning: the downloaded APK's signing certificate SHA-256
 *     must match the currently installed app's signing certificate SHA-256 in
 *     constant time (`MessageDigest.isEqual`). Because the maintainer stores the
 *     release signing key offline (never in GitHub or CI), even a compromised GitHub
 *     release without the maintainer's key is rejected before installation.
 *  5. Streams the verified APK directly to `PackageInstaller.Session` without
 *     exporting any `FileProvider` or component, and deletes temp files in `finally`.
 */
object AppUpdater {
    const val REPO_OWNER = "ChristopherKirstusCamargo"
    const val REPO_NAME = "LockWallet"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val APK_ASSET_NAME = "LockWallet.apk"
    const val SHA256_ASSET_NAME = "LockWallet.apk.sha256"
    const val ACTION_UPDATE_STATUS = "com.lockwallet.app.UPDATE_INSTALL_STATUS"
    const val MAX_JSON_BYTES = 512 * 1024
    const val MAX_SHA_BYTES = 4096
    const val MAX_APK_BYTES = 128L * 1024L * 1024L
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 5

    /** Latest status reported back by Android's PackageInstaller callback. */
    var latestInstallStatus by androidx.compose.runtime.mutableStateOf<String?>(null)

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
        val validApk = apkUrl?.takeIf { validateUpdateUrl(it) != null }
            ?: throw IllegalArgumentException("APK oficial ausente ou com URL inválida na Release.")
        val validSha = shaUrl?.takeIf { validateUpdateUrl(it) != null }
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
     */
    fun verifyDownloadedApk(
        apkFile: File,
        expectedSha256Hex: String,
        installedPackageName: String,
        installedVersionCode: Long,
        installedCertSha256Hex: String,
        inspector: ArchiveInspector,
    ): VerifyResult {
        if (!apkFile.isFile || apkFile.length() <= 0L || apkFile.length() > MAX_APK_BYTES) {
            return VerifyResult.Rejected("Arquivo APK inválido ou fora do limite de tamanho.")
        }
        val expectedDigest = hexToBytes(expectedSha256Hex)
            ?: return VerifyResult.Rejected("Digest SHA-256 esperado inválido.")
        val installedCertBytes = hexToBytes(installedCertSha256Hex)
            ?: return VerifyResult.Rejected("Certificado instalado indisponível para verificação.")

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
        val archiveCertBytes = hexToBytes(info.signingCertSha256Hex)
            ?: return VerifyResult.Rejected("Certificado do APK baixado inválido.")
        if (!MessageDigest.isEqual(archiveCertBytes, installedCertBytes)) {
            return VerifyResult.Rejected("Assinatura digital divergente! O certificado do APK não corresponde à chave desta instalação.")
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
            ?: throw IOException("Formato inválido em ${SHA256_ASSET_NAME}.")
        return info.copy(expectedSha256Hex = digest)
    }

    /**
     * Downloads, cryptographically verifies, and hands off an update APK to Android's [PackageInstaller].
     * Re-hashes the exact bytes written into the installer session (eliminating TOCTOU) and deletes temp files.
     */
    fun downloadVerifyAndInstall(context: Context, release: ReleaseInfo): VerifyResult {
        latestInstallStatus = null
        val installed = installedArchiveInfo(context)
            ?: return VerifyResult.Rejected("Não foi possível ler o certificado da instalação atual.")
        val expectedSha = release.expectedSha256Hex
            ?: return VerifyResult.Rejected("SHA-256 esperado ausente.")
        val expectedDigest = hexToBytes(expectedSha)
            ?: return VerifyResult.Rejected("Digest SHA-256 esperado inválido.")
        val tmpDir = File(context.cacheDir, "updates").apply {
            mkdirs()
            listFiles()?.forEach { stale -> runCatching { stale.delete() } }
        }
        val tmpApk = File(tmpDir, "update-${System.nanoTime()}.apk")
        try {
            downloadFile(release.apkUrl, tmpApk, MAX_APK_BYTES)
            val expectedLength = tmpApk.length()
            val result = verifyDownloadedApk(
                apkFile = tmpApk,
                expectedSha256Hex = expectedSha,
                installedPackageName = installed.packageName,
                installedVersionCode = installed.longVersionCode,
                installedCertSha256Hex = installed.signingCertSha256Hex,
                inspector = androidArchiveInspector(context),
            )
            if (result is VerifyResult.Verified) {
                installVerifiedApk(context, tmpApk, expectedDigest, expectedLength)
            }
            return result
        } finally {
            tmpApk.delete()
        }
    }

    private fun installVerifiedApk(
        context: Context,
        apkFile: File,
        expectedDigest: ByteArray,
        expectedLength: Long,
    ) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
        }
        val sessionId = installer.createSession(params)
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
                val intent = Intent(context, context.javaClass)
                    .setAction(ACTION_UPDATE_STATUS)
                    .setPackage(context.packageName)
                val pending = PendingIntent.getActivity(
                    context,
                    sessionId,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
                committed = true
            } finally {
                if (!committed) runCatching { session.abandon() }
            }
        }
    }

    private fun openPinnedConnection(rawUrl: String, accept: String): HttpURLConnection {
        var currentUrl = rawUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = validateUpdateUrl(currentUrl)
                ?: throw IOException("Host ou esquema não autorizado para atualização.")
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
                if (loc.isNullOrBlank()) throw IOException("Redirecionamento inválido.")
                currentUrl = uri.resolve(loc).toASCIIString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                throw IOException("Falha HTTP $code ao consultar atualização.")
            }
        }
        throw IOException("Excesso de redirecionamentos.")
    }

    private fun downloadText(rawUrl: String, maxBytes: Int, accept: String): String {
        val conn = openPinnedConnection(rawUrl, accept)
        try {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(4096)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) throw IOException("Resposta excede o limite permitido.")
                    out.write(buf, 0, n)
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFile(rawUrl: String, target: File, maxBytes: Long) {
        val conn = openPinnedConnection(rawUrl, "application/octet-stream")
        try {
            val len = conn.contentLengthLong
            if (len > maxBytes) throw IOException("APK excede o tamanho máximo.")
            var total = 0L
            val buf = ByteArray(16_384)
            FileOutputStream(target).use { out ->
                conn.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw IOException("APK excede o tamanho máximo.")
                        out.write(buf, 0, n)
                    }
                }
                out.fd.sync()
            }
        } finally {
            conn.disconnect()
        }
    }
}
