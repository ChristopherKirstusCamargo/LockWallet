package com.lockwallet.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

/**
 * Deterministic fuzzing (fixed seeds) of every parser and gate in :data:backup that sees remote or hostile input.
 * Each target asserts and prints its exact sample count.
 */
class CloudBackupFuzzTest {
    private fun report(target: String, n: Int) = println("FUZZ data:backup $target samples=$n")
    private val hex = "0123456789abcdef"
    private val noise = listOf("../", "..\\", "/", "\\", "\u0000", "%2e%2e%2f", "%00", " ", "\n", "LWB-", "lwb_", ".BIN", ".bin.exe", "é", "A", "g", "-", "lwb-", ".bin")

    private fun randomString(r: Random, max: Int): String {
        val len = r.nextInt(0, max)
        return buildString { repeat(len) { append(if (r.nextInt(4) == 0) noise[r.nextInt(noise.size)] else (r.nextInt(0x20, 0x7f)).toChar().toString()) } }
    }

    @Test fun backupObjectNameAcceptsOnlyTheCanonicalShape() {
        val r = Random(0xB0_0001)
        val canonical = Regex("^lwb-[0-9a-f]{32}\\.bin$")
        var n = 0
        repeat(20_000) { i ->
            val s = when (i % 3) {
                0 -> randomString(r, 80)
                1 -> { // single mutation of a valid name
                    val v = StringBuilder("lwb-" + (1..32).map { hex[r.nextInt(16)] }.joinToString("") + ".bin")
                    when (r.nextInt(4)) {
                        0 -> v.setCharAt(r.nextInt(v.length), noise[r.nextInt(noise.size)][0])
                        1 -> v.insert(r.nextInt(v.length + 1), noise[r.nextInt(noise.size)])
                        2 -> v.deleteCharAt(r.nextInt(v.length))
                        else -> v.append("x".repeat(r.nextInt(1, 5000)))
                    }
                    v.toString()
                }
                else -> "lwb-" + (1..32).map { hex[r.nextInt(16)] }.joinToString("") + ".bin"
            }
            val p = BackupObjectName.parse(s)
            if (canonical.matches(s)) { assertNotNull(p); assertEquals(s, p!!.value); assertEquals(p, BackupObjectName.parse(p.value)) }
            else assertNull("accepted '$s'", p)
            if (p != null) assertTrue(p.value.none { it == '/' || it == '\\' || it == '\u0000' } && !p.value.contains(".."))
            n++
        }
        assertEquals(20_000, n); report("BackupObjectName.parse", n)
    }

    private fun validBlob(r: Random): ByteArray {
        val sizes = EncryptedBackupBlob.VALID_SIZES.toList()
        val b = r.nextBytes(sizes[r.nextInt(sizes.size)])
        EncryptedBackupBlob.MAGIC.copyInto(b); b[4] = EncryptedBackupBlob.VERSION_STRONG
        return b
    }

    @Test fun encryptedBlobGateRejectsEverythingButLwrpV2Shapes() {
        val r = Random(0xB0_0002)
        var n = 0
        repeat(15_000) { i ->
            val b = validBlob(r)
            val m = when (i % 6) {
                0 -> b
                1 -> b.copyOf(r.nextInt(0, b.size).let { if (it in EncryptedBackupBlob.VALID_SIZES) it - 1 else it }) // truncated (never onto another valid size)
                2 -> b + r.nextBytes(r.nextInt(1, 300).let { if (b.size + it in EncryptedBackupBlob.VALID_SIZES) it + 1 else it }) // grown off every valid size, often > 174 B
                3 -> b.also { val p = r.nextInt(0, 5); it[p] = (it[p].toInt() xor (1 shl r.nextInt(8))).toByte() } // magic/version flip
                4 -> b.also { "LWLE".toByteArray().copyInto(it) } // vault envelope on a cloud path
                else -> b.also { it[4] = 0x01 } // LWRP v1
            }
            val ok = runCatching { EncryptedBackupBlob.of(m) }
            if (i % 6 == 0) {
                assertTrue(ok.isSuccess); assertTrue(ok.getOrThrow().bytes().contentEquals(m))
                // ciphertext bit flips keep the shape: the transport gate passes them, custody/AES-GCM rejects them.
                val f = m.copyOf(); val p = r.nextInt(5, f.size); f[p] = (f[p].toInt() xor 1).toByte()
                assertTrue(EncryptedBackupBlob.looksLikeLwrpV2(f))
            } else {
                val e = ok.exceptionOrNull() as? CloudBackupException
                assertEquals("mode ${i % 6}", CloudBackupError.INVALID_PACKAGE, e?.error)
            }
            n++
        }
        assertEquals(15_000, n); report("EncryptedBackupBlob.of", n)
    }

    @Test fun gistBase64IsStrictAndCanonical() {
        val r = Random(0xB0_0003)
        var n = 0
        repeat(10_000) { i ->
            val raw = r.nextBytes(r.nextInt(0, 200))
            val enc = Base64.getEncoder().encodeToString(raw)
            val s = when (i % 5) {
                0 -> enc
                1 -> enc.replace('+', '-').replace('/', '_') + (if (r.nextBoolean()) "\n" else " ")
                2 -> if (enc.isEmpty()) "=" else enc.substring(0, r.nextInt(0, enc.length))
                3 -> enc.dropLast(2) + "A="
                else -> randomString(r, 260)
            }
            val got = runCatching { GitHubGistBackupStorage.decodeStrict(s) }
            if (got.isSuccess) {
                val b = got.getOrThrow()
                assertTrue(b.size in 1..EncryptedBackupBlob.MAX_SIZE)
                assertEquals(s, Base64.getEncoder().encodeToString(b))
            } else {
                assertEquals(CloudBackupError.INVALID_PACKAGE, (got.exceptionOrNull() as CloudBackupException).error)
                if (i % 5 == 0) assertTrue(raw.isEmpty() || raw.size > EncryptedBackupBlob.MAX_SIZE)
            }
            n++
        }
        assertEquals(10_000, n); report("GitHubGist.decodeStrict", n)
    }

    private fun hostileJson(r: Random): String = when (r.nextInt(8)) {
        0 -> "[".repeat(r.nextInt(1, 5000)) + "]".repeat(r.nextInt(0, 50))
        1 -> "{\"a\":".repeat(r.nextInt(1, 3000)) + "1" + "}".repeat(r.nextInt(0, 30))
        2 -> "{\"files\":[" + (1..r.nextInt(0, 30)).joinToString(",") { "{\"id\":${r.nextInt()},\"name\":\"lwb-${"0".repeat(32)}.bin\",\"size\":\"x\"}" } + "]}"
        3 -> "{\"value\":\"" + "\\u".repeat(r.nextInt(1, 40)) + "\"}"
        4 -> "{\"a\":1e999999999,\"b\":-0,\"c\":${"9".repeat(r.nextInt(1, 500))}}"
        5 -> String(r.nextBytes(r.nextInt(0, 300)), Charsets.ISO_8859_1)
        6 -> "{\"a\":\"\ud800\",\"a\":\"dup\"}"
        else -> "{" + randomString(r, 200) + "}"
    }

    @Test fun jsonReaderOnlyEverFailsWithProtocolErrors() {
        val r = Random(0xB0_0004)
        var n = 0
        repeat(10_000) {
            val s = hostileJson(r)
            try { J.obj(s.toByteArray()) } catch (e: CloudBackupException) { assertEquals(CloudBackupError.PROTOCOL, e.error) }
            n++
        }
        assertEquals(10_000, n); report("MiniJson/J.obj", n)
    }

    @Test fun originPolicyRefusesSpoofedHosts() {
        val r = Random(0xB0_0005)
        val avatar = OriginPolicy.https(setOf("avatars.githubusercontent.com"), setOf(".googleusercontent.com"))
        val download = OriginPolicy.https(emptySet(), setOf(".files.1drv.com", ".sharepoint.com", ".onedrive.live.com", ".storage.live.com"))
        val spoofs = listOf(
            "https://avatars.githubusercontent.com.evil.example/a", "https://evilavatars.githubusercontent.com/a", "http://avatars.githubusercontent.com/a",
            "https://avatars.githubusercontent.com:8443/a", "https://user@avatars.githubusercontent.com/a", "https://avatars.githubusercontent.com/a#x",
            "https://googleusercontent.com/a", "https://x.googleusercontent.com.evil/a", "https://evilgoogleusercontent.com/a",
            "https://1drv.com.files.evil/a", "https://files.1drv.com/a", "https://x.sharepoint.com.evil.example/a", "https://xsharepoint.com/a",
            "file:///etc/passwd", "javascript:alert(1)", "https://127.0.0.1/a", "https://[::1]/a", "https://%61vatars.githubusercontent.com/a", "",
        )
        val legit = listOf("https://avatars.githubusercontent.com/u/1", "https://lh3.googleusercontent.com/a/b") to
            listOf("https://public.dm.files.1drv.com/y4m", "https://contoso-my.sharepoint.com/personal/x", "https://a.storage.live.com/x")
        var n = 0
        repeat(10_000) { i ->
            val base = spoofs[r.nextInt(spoofs.size)]
            val url = if (i % 2 == 0) base else base + "/" + randomString(r, 20).filter { it.isLetterOrDigit() }
            val p = if (r.nextBoolean()) avatar else download
            try { p.check(url); throw AssertionError("allowed $url") } catch (e: CloudBackupException) { assertEquals(CloudBackupError.PROTOCOL, e.error) }
            n++
        }
        legit.first.forEach { avatar.check(it) }; legit.second.forEach { download.check(it) }
        assertEquals(10_000, n); report("OriginPolicy.spoofedHosts", n)
    }

    @Test fun oneDriveRedirectParserIsStrict() {
        val r = Random(0xB0_0006)
        val ms = MicrosoftOAuth("00000000-test-client", "lockwallet://oauth/onedrive")
        val p = PkceSession.create(java.security.SecureRandom.getInstance("SHA1PRNG").apply { setSeed(6L) })
        val good = p.state
        var n = 0; var accepted = 0
        repeat(12_000) { i ->
            val code = (1..r.nextInt(1, 40)).map { "abcXYZ019-_."[r.nextInt(12)] }.joinToString("")
            val uri = when (i % 12) {
                0 -> "lockwallet://oauth/onedrive?code=$code&state=$good"
                1 -> "lockwallet://oauth/onedrive?code=$code"
                2 -> "lockwallet://oauth/onedrive?code=$code&state=${good.dropLast(1)}x"
                3 -> "lockwallet://oauth/onedrive?code=$code&state=$good&state=$good"
                4 -> "lockwallet://oauth/onedrive?code=$code&code=evil&state=$good"
                5 -> "lockwallet://evil/onedrive?code=$code&state=$good"
                6 -> "lockwallet://oauth/onedrive/../x?code=$code&state=$good"
                7 -> "https://oauth/onedrive?code=$code&state=$good"
                8 -> "lockwallet://oauth/onedrive?code=${"a".repeat(r.nextInt(4096, 9000))}&state=$good"
                9 -> "lockwallet://oauth/onedrive?error=access_denied&state=$good"
                10 -> "lockwallet://oauth/onedrive?code=$code%26state%3D$good"
                else -> "lockwallet://oauth/onedrive?" + randomString(r, 120)
            }
            val got = runCatching { ms.codeFromRedirect(uri, p) }
            if (i % 12 == 0) { assertEquals(code, got.getOrThrow()); accepted++ }
            else assertTrue("accepted $uri", got.exceptionOrNull() is OAuthException)
            n++
        }
        assertEquals(1_000, accepted)
        assertEquals(12_000, n); report("MicrosoftOAuth.codeFromRedirect", n)
    }

    @Test fun adaptersSurviveHostileServers() {
        val r = Random(0xB0_0007)
        val statuses = intArrayOf(200, 201, 204, 301, 302, 307, 400, 401, 403, 404, 409, 413, 429, 500, 502, 503, 599)
        val name = BackupObjectName.parse("lwb-" + "a".repeat(32) + ".bin")!!
        val blob = EncryptedBackupBlob.of(ByteArray(126).also { EncryptedBackupBlob.MAGIC.copyInto(it); it[4] = 2 })
        val token = AccessToken("fuzz-token".toCharArray(), Long.MAX_VALUE)
        var n = 0
        LocalServer { s ->
            val st = statuses[r.nextInt(statuses.size)]
            val body = when (r.nextInt(5)) {
                0 -> hostileJson(r).toByteArray()
                1 -> ByteArray(r.nextInt(SecureHttp.JSON_MAX + 1, 4 * SecureHttp.JSON_MAX + 4096)) { '['.code.toByte() } // over every JSON cap
                2 -> "{\"content\":\"${randomString(r, 300)}\",\"files\":{\"${"x".repeat(5)}\":{}}}".toByteArray()
                3 -> "[{\"id\":\"../../x\",\"files\":{\"lwb-${"a".repeat(32)}.b64\":{\"size\":1,\"content\":\"!!\"}}}]".toByteArray()
                else -> ByteArray(0)
            }
            val headers = if (st in 300..399) mapOf("Location" to listOf("https://evil.example/x", "http://127.0.0.1:1/x", "//evil", "")[r.nextInt(4)]) else emptyMap()
            Reply(st, if (st == 204) ByteArray(0) else body, headers) // 204 must not carry a body (HTTP/1.1)
        }.use { srv ->
            val adapters = listOf<CloudBackupStorage>(
                GoogleDriveBackupStorage(srv.http(), srv.base),
                OneDriveBackupStorage(srv.http(), srv.http(), srv.base),
                GitHubGistBackupStorage(srv.http(), srv.base),
            )
            repeat(1_500) { i ->
                val a = adapters[i % 3]
                val rb = RemoteBackup(a.descriptor.id, "id${r.nextInt(1000)}", name, 126, null)
                try {
                    when (r.nextInt(5)) {
                        0 -> a.account(token); 1 -> a.list(token); 2 -> a.create(token, name, blob)
                        3 -> a.download(token, rb).also { assertTrue(EncryptedBackupBlob.looksLikeLwrpV2(it.bytes())) }
                        else -> a.delete(token, rb)
                    }
                } catch (e: CloudBackupException) {
                    assertTrue(e.message.orEmpty().let { !it.contains("fuzz-token") })
                }
                n++
            }
        }
        assertEquals(1_500, n); report("Adapters.hostileHttp", n)
    }

    @Test fun avatarFetcherCapsStreams() {
        val r = Random(0xB0_0008)
        var n = 0; var got = 0
        LocalServer { _ ->
            val size = when (r.nextInt(3)) { 0 -> r.nextInt(1, SecureHttp.AVATAR_MAX + 1); 1 -> r.nextInt(SecureHttp.AVATAR_MAX + 1, 2 * SecureHttp.AVATAR_MAX); else -> 0 }
            Reply(if (r.nextInt(5) == 0) 404 else 200, ByteArray(size) { 0x47 })
        }.use { srv ->
            val f = AvatarFetcher(srv.http())
            repeat(300) {
                val b = f.fetch(srv.base + "/a")
                if (b != null) { assertTrue(b.size in 1..SecureHttp.AVATAR_MAX); got++ }
                n++
            }
            assertNull(AvatarFetcher(srv.http()).fetch("https://evil.example/a"))
        }
        assertTrue(got > 0)
        assertEquals(300, n); report("AvatarFetcher.streams", n)
    }
}
