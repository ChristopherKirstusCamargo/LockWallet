package com.lockwallet.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.SecureRandom

class CloudBackupTransportTest {
    private fun err(block: () -> Unit) = (runCatching(block).exceptionOrNull() as CloudBackupException).error
    private fun token() = AccessToken("ya29.test-token".toCharArray(), Long.MAX_VALUE)

    @Test fun blobAcceptsOnlyLwrpV2OfAValidSize() {
        for (size in EncryptedBackupBlob.VALID_SIZES) assertEquals(size, EncryptedBackupBlob.of(lwrpV2(size)).size)
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { EncryptedBackupBlob.of(lwrpV2(127)) })
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { EncryptedBackupBlob.of(lwrpV2(126).also { it[4] = 0x01 }) }) // no v1 downgrade
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { EncryptedBackupBlob.of(lwrpV2(126).also { it[0] = 'X'.code.toByte() }) })
        // An LWLE vault file or plaintext words must never be accepted by the transport.
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { EncryptedBackupBlob.of("LWLE".toByteArray() + ByteArray(122)) })
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { EncryptedBackupBlob.of("abandon ability able about above absent".toByteArray()) })
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { EncryptedBackupBlob.of(ByteArray(0)) })
    }

    @Test fun blobIsDefensivelyCopied() {
        val raw = lwrpV2()
        val blob = EncryptedBackupBlob.of(raw)
        raw[100] = 99
        assertEquals(7, blob.bytes()[100].toInt())
        blob.bytes()[100] = 55
        assertEquals(7, blob.bytes()[100].toInt())
        assertEquals("EncryptedBackupBlob(126 B)", blob.toString())
    }

    @Test fun objectNamesAreRandomAndCarryNoWalletData() {
        val r = SecureRandom()
        val names = (1..1000).map { BackupObjectName.random(r).value }
        assertEquals(1000, names.toSet().size)
        names.forEach { assertTrue(it, Regex("""^lwb-[0-9a-f]{32}\.bin$""").matches(it)) }
        assertNull(BackupObjectName.parse("Principal-2026-12-11.lwrp"))
        assertNull(BackupObjectName.parse("lwb-${"0".repeat(31)}.bin"))
        assertEquals(names[0], BackupObjectName.parse(names[0])!!.value)
    }

    @Test fun tokenIsRedactedWipedAndExpiresEarly() {
        val t = AccessToken("secret-token-value".toCharArray(), expiresAtMs = 1_000_000)
        assertEquals("AccessToken(REDACTED)", t.toString())
        assertTrue(t.isUsable(0))
        assertFalse(t.isUsable(1_000_000 - AccessToken.EXPIRY_MARGIN_MS))
        var seen: CharArray? = null
        t.withChars { seen = it }
        t.close()
        assertTrue(seen!!.all { it == '\u0000' })
        assertFalse(t.isUsable(0))
        assertTrue(runCatching { t.withChars { } }.isFailure)
        assertTrue(runCatching { AccessToken("bad token".toCharArray(), 1) }.isFailure)
        assertTrue(runCatching { AccessToken(CharArray(0), 1) }.isFailure)
    }

    @Test fun httpStatusesAreModelled() {
        assertEquals(CloudBackupError.UNAUTHORIZED, HttpStatusMapper.map(401).error)
        assertEquals(CloudBackupError.FORBIDDEN, HttpStatusMapper.map(403).error)
        assertEquals(CloudBackupError.RATE_LIMITED, HttpStatusMapper.map(403, rateLimitReason = true).error)
        assertEquals(CloudBackupError.QUOTA_EXCEEDED, HttpStatusMapper.map(403, quotaReason = true).error)
        assertEquals(CloudBackupError.NOT_FOUND, HttpStatusMapper.map(404).error)
        assertEquals(CloudBackupError.RATE_LIMITED, HttpStatusMapper.map(429, retryAfterSeconds = 3).error)
        assertEquals(3_000L, HttpStatusMapper.map(429, retryAfterSeconds = 3).retryAfterMs)
        assertEquals(RetryPolicy.MAX_RETRY_AFTER_MS, HttpStatusMapper.map(429, retryAfterSeconds = 86_400).retryAfterMs)
        for (s in listOf(500, 502, 503, 504)) assertEquals(CloudBackupError.SERVER, HttpStatusMapper.map(s).error)
        assertEquals(CloudBackupError.QUOTA_EXCEEDED, HttpStatusMapper.map(507).error)
        assertEquals(CloudBackupError.PROTOCOL, HttpStatusMapper.map(302).error)
        assertFalse(CloudBackupError.UNAUTHORIZED.retryable)
        assertFalse(CloudBackupError.FORBIDDEN.retryable)
        assertFalse(CloudBackupError.NOT_FOUND.retryable)
    }

    @Test fun boundedReadRefusesOversizedBodies() {
        assertEquals(174, BoundedRead.read(ByteArrayInputStream(ByteArray(174))).size)
        assertEquals(CloudBackupError.TOO_LARGE, err { BoundedRead.read(ByteArrayInputStream(ByteArray(175))) })
        assertEquals(CloudBackupError.TOO_LARGE, err { BoundedRead.read(ByteArrayInputStream(ByteArray(10_000_000))) })
    }

    @Test fun retryIsBoundedJitteredAndOnlyForTransientErrors() {
        val clock = FakeClock()
        val policy = RetryPolicy(maxAttempts = 4, baseDelayMs = 500, maxDelayMs = 8_000, clock = clock)
        var calls = 0
        assertEquals(CloudBackupError.SERVER, err { policy.run<Unit> { calls++; throw HttpStatusMapper.map(503) } })
        assertEquals(4, calls)
        assertEquals(3, clock.sleeps.size)
        clock.sleeps.forEachIndexed { i, d -> assertTrue("$d", d in 0..(500L shl i)) }
        for (s in listOf(401, 403, 404)) {
            calls = 0
            err { policy.run<Unit> { calls++; throw HttpStatusMapper.map(s) } }
            assertEquals(1, calls)
        }
        // Retry-After at the cap ends the operation instead of blocking.
        calls = 0
        err { policy.run<Unit> { calls++; throw HttpStatusMapper.map(429, retryAfterSeconds = 3600) } }
        assertEquals(1, calls)
        // Short Retry-After is honoured.
        clock.sleeps.clear(); calls = 0
        assertEquals("ok", policy.run { calls++; if (calls == 1) throw HttpStatusMapper.map(429, retryAfterSeconds = 2) else "ok" })
        assertTrue(clock.sleeps.single() >= 2_000)
        repeat(1000) { a -> assertTrue(policy.delayFor((a % 10) + 1, null) <= 8_000) }
    }

    @Test fun localRateLimiterCapsOperationsPerWindow() {
        val clock = FakeClock()
        val l = LocalRateLimiter(maxOperations = 3, windowMs = 60_000, clock = clock)
        repeat(3) { l.acquire() }
        assertEquals(CloudBackupError.LOCAL_RATE_LIMIT, err { l.acquire() })
        clock.now += 60_000
        l.acquire()
    }

    @Test fun uploadCreatesNewObjectVerifiesReadBackAndNeverOverwrites() {
        val s = FakeStorage()
        val c = CloudBackupCoordinator(s, RetryPolicy(clock = FakeClock()), LocalRateLimiter(clock = FakeClock()))
        val first = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 1))) { true }
        assertEquals(CloudUploadState.VERIFIED, first.state)
        val second = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 2))) { true }
        assertEquals(CloudUploadState.VERIFIED, second.state)
        assertNotEquals(first.backup!!.name, second.backup!!.name)
        assertEquals(2, s.objects.size) // the earlier backup is still there
        assertEquals(1, c.pruneExcept(token(), second.backup!!))
        assertEquals(listOf(second.backup!!.remoteId), s.objects.keys.toList())
    }

    @Test fun failedVerificationKeepsThePreviousBackup() {
        val s = FakeStorage()
        val c = CloudBackupCoordinator(s, RetryPolicy(clock = FakeClock()), LocalRateLimiter(clock = FakeClock()))
        val good = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 1))) { true }
        // Custody rejects the read-back (wrong password / pubkey mismatch).
        val bad = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 2))) { false }
        assertEquals(CloudUploadState.FAILED, bad.state)
        assertEquals(CloudBackupError.VERIFICATION_FAILED, bad.error)
        // Provider returns different bytes.
        s.corruptDownload = true
        val corrupt = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 3))) { true }
        assertEquals(CloudUploadState.FAILED, corrupt.state)
        // A throwing verifier is a failure, not a crash.
        s.corruptDownload = false
        assertEquals(CloudUploadState.FAILED, c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 4))) { error("boom") }.state)
        assertEquals(listOf(good.backup!!.remoteId), s.objects.keys.toList())
    }

    @Test fun transientFailuresAreRetriedAndPermanentOnesReported() {
        val s = FakeStorage()
        val c = CloudBackupCoordinator(s, RetryPolicy(clock = FakeClock()), LocalRateLimiter(clock = FakeClock()))
        s.failCreate.addLast(HttpStatusMapper.map(503)); s.failCreate.addLast(HttpStatusMapper.map(429, 1))
        assertEquals(CloudUploadState.VERIFIED, c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2())) { true }.state)
        assertEquals(3, s.createCalls)
        s.failCreate.addLast(HttpStatusMapper.map(401))
        val r = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2())) { true }
        assertEquals(CloudUploadState.FAILED, r.state)
        assertEquals(CloudBackupError.UNAUTHORIZED, r.error)
        // Upload succeeded but read-back failed: reported as UPLOADED (not usable), object kept for a later check.
        s.failDownload.addLast(HttpStatusMapper.map(403))
        assertEquals(CloudUploadState.UPLOADED, c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2())) { true }.state)
    }

    @Test fun providerCatalogIsMinimalAndAppleIsAbsent() {
        assertEquals(listOf("https://www.googleapis.com/auth/drive.appdata"), CloudProviders.GOOGLE_DRIVE.scopes)
        assertEquals(listOf("Files.ReadWrite.AppFolder", "User.Read"), CloudProviders.MICROSOFT_ONEDRIVE.scopes)
        assertFalse("offline_access" in CloudProviders.MICROSOFT_ONEDRIVE.scopes)
        assertEquals(listOf("gist"), CloudProviders.GITHUB_GIST.scopes)
        assertTrue(CloudProviders.GITHUB_GIST.requiresRiskAcknowledgement)
        assertFalse(CloudProviders.GITHUB_GIST.hiddenAppFolder)
        assertFalse(CloudProviders.GITHUB_GIST.recommended)
        assertEquals(listOf(CloudProviderId.GOOGLE_DRIVE), CloudProviders.all.filter { it.recommended }.map { it.id })
        assertTrue(CloudProviderId.entries.none { it.name.contains("APPLE") || it.code.contains("icloud") })
        CloudProviders.all.forEach { d -> d.scopes.forEach { assertFalse(it, it == "repo" || it.endsWith("/auth/drive")) } }
    }
}
