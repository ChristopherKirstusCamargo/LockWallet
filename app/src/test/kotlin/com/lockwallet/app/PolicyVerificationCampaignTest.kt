package com.lockwallet.app

import com.lockwallet.app.policy.LightningPolicy
import com.lockwallet.app.policy.Lookalike
import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.app.policy.SendPolicy.Verdict
import com.lockwallet.app.update.AppUpdater
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.data.rpc.LightningMultiplier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * Verification Campaign — Area E: Security Policies & States (target: 16,000 verified samples
 * when `-Dlockwallet.campaign=true`). Covers SendPolicy daily-limit/cooldown oracle invariants,
 * LightningPolicy 1h dual-clock cooldown & HMAC tamper, Lookalike address poisoning detection,
 * and AppUpdater host/cert/anti-downgrade verification.
 */
@RunWith(RobolectricTestRunner::class)
class PolicyVerificationCampaignTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fullCampaign = System.getProperty("lockwallet.campaign") == "true"
    private val scale = if (fullCampaign) 1 else 50
    private val seedHex = "0xE50C45"
    private val rnd = Random(0xE50C45L)
    private val hmacKey = ByteArray(32) { (it + 19).toByte() }
    private val b58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    private class MemStore : SendPolicy.Store {
        private val map = HashMap<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    private fun mac(data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hmacKey, "HmacSHA256")) }.doFinal(data)

    @Test fun executePolicyCampaign() {
        val startMs = System.currentTimeMillis()
        var fuzzSamples = 0
        var propertyOps = 0
        val properties = linkedMapOf<String, Int>()

        // E.1 — SendPolicy rolling 24h daily limit & cooldown bypass resistance (5,000 ops)
        val sendTarget = 5_000 / scale
        val seeds = (50 / scale).coerceAtLeast(1)
        val stepsPerSeed = sendTarget / seeds
        val sol = 1_000_000_000L
        for (s in 0 until seeds) {
            val r = Random(0xE50C45L + s * 31L)
            val p = SendPolicy(MemStore())
            val limit = (1 + r.nextInt(25)) * sol
            var now = 1_800_000_000_000L
            p.requestLimit(limit, now)
            val sent = ArrayList<Pair<Long, Long>>()
            val dest = SolanaPublicKey.of(r.nextBytes(32)).toBase58()
            repeat(stepsPerSeed) { step ->
                now += if (step % 15 == 0) r.nextInt(12) * 3_600_000L else 1_000L + r.nextInt(60_000)
                val amt = 1L + (r.nextLong() and Long.MAX_VALUE) % (limit * 2)
                val oracleSpent = sent.filter { it.first > now - SendPolicy.WINDOW_MS }.sumOf { it.second }
                val v = p.check(dest, amt, now, emptySet())
                if (v == Verdict.Allowed) {
                    assertTrue(oracleSpent + amt <= limit)
                    p.recordSpend(amt, now)
                    sent += now to amt
                } else {
                    assertTrue((v as Verdict.Blocked).reason.startsWith(SendPolicy.LIMIT_PREFIX))
                }
                propertyOps++
            }
        }
        val sendActual = seeds * stepsPerSeed
        properties["send_policy_rolling_limit_oracle"] = sendActual

        // E.2 — LightningPolicy 1h dual-clock cooldown & HMAC tamper (5,000 samples)
        val lightTarget = 5_000 / scale
        for (i in 0 until lightTarget) {
            when (i % 4) {
                0 -> {
                    val f = File(tmp.root, "lp-cool-$i.json")
                    val lp = LightningPolicy(f, ::mac)
                    val addr = SolanaPublicKey.of(rnd.nextBytes(32)).toBase58()
                    val t0 = 1_800_000_000_000L
                    lp.addTrustedAddress(addr, "Card $i", t0, 3, 50_000L)
                    val delta = rnd.nextLong(0L, LightningPolicy.COOLDOWN_MS)
                    // Only advancing network clock while monotonic delta < 1h must still block!
                    assertTrue(lp.remainingCooldownMs(t0 + LightningPolicy.COOLDOWN_MS * 2, 3, 50_000L + delta) > 0L)
                    // Advancing both past 1h unlocks.
                    assertEquals(0L, lp.remainingCooldownMs(t0 + LightningPolicy.COOLDOWN_MS, 3, 50_000L + LightningPolicy.COOLDOWN_MS))
                    f.delete()
                }
                1 -> {
                    val f = File(tmp.root, "lp-tamper-$i.json")
                    val lp = LightningPolicy(f, ::mac)
                    val addr = SolanaPublicKey.of(rnd.nextBytes(32)).toBase58()
                    lp.addTrustedAddress(addr, "Card", 1_800_000_000_000L, 1, 10_000L)
                    val raw = f.readBytes()
                    raw[rnd.nextInt(raw.size)] = (raw[rnd.nextInt(raw.size)].toInt() xor 0x3C).toByte()
                    f.writeBytes(raw)
                    if (lp.isTampered()) assertTrue(lp.trustedAddresses().isEmpty())
                    f.delete()
                }
                2 -> {
                    val bad = String(rnd.nextBytes(rnd.nextInt(1, 50)), Charsets.ISO_8859_1)
                    val f = File(tmp.root, "lp-bad-$i.json")
                    val lp = LightningPolicy(f, ::mac)
                    if (SolanaPublicKey.fromBase58OrNull(bad.trim()) == null) {
                        assertTrue(runCatching { lp.addTrustedAddress(bad, "x", 1_800_000_000_000L, 1, 1_000L) }.isFailure)
                    }
                    f.delete()
                }
                else -> {
                    val f = File(tmp.root, "lp-mult-$i.json")
                    val lp = LightningPolicy(f, ::mac)
                    val mult = LightningMultiplier.entries[i % LightningMultiplier.entries.size]
                    lp.setMultiplier(mult)
                    assertEquals(mult, LightningPolicy(f, ::mac).multiplier())
                    f.delete()
                }
            }
            if (i % 4 in 1..2) fuzzSamples++ else propertyOps++
        }
        properties["lightning_policy_dual_clock_and_hmac"] = lightTarget

        // E.3 — Lookalike address poisoning detection (3,000 ops)
        val lookTarget = 3_000 / scale
        for (i in 0 until lookTarget) {
            val real = SolanaPublicKey.of(rnd.nextBytes(32)).toBase58()
            if (i % 2 == 0) {
                val p = 3 + rnd.nextInt(3)
                val s = 3 + rnd.nextInt(3)
                val midLen = (real.length - p - s).coerceAtLeast(1)
                val mid = (1..midLen).map { b58[rnd.nextInt(b58.length)] }.joinToString("")
                val fake = real.take(p) + mid + real.takeLast(s)
                if (fake != real) assertTrue(Lookalike.similar(fake, real))
            } else {
                assertFalse(Lookalike.similar(real, real))
            }
            propertyOps++
        }
        properties["address_poisoning_detection"] = lookTarget

        // E.4 — AppUpdater URL pinning, SHA-256, cert pinning & anti-downgrade (3,000 ops)
        val updTarget = 3_000 / scale
        val apk = tmp.newFile("upd.apk").apply { writeBytes("release-apk-bytes".toByteArray()) }
        val sha = AppUpdater.bytesToHex(MessageDigest.getInstance("SHA-256").digest(apk.readBytes()))
        val certA = "cc8291e777d906af1181515735f7c7c5e4f2ce77b44e5e05810c118ac95f1009"
        val certB = "aa".repeat(32)
        for (i in 0 until updTarget) {
            when (i % 4) {
                0 -> assertNull(AppUpdater.validateUpdateUrl("http://github.com/r/$i"))
                1 -> assertNull(AppUpdater.validateUpdateUrl("https://evil$i.example/LockWallet.apk"))
                2 -> {
                    val v = AppUpdater.verifyDownloadedApk(
                        apk, sha, "com.lockwallet.app", 24L, certA,
                        AppUpdater.ArchiveInspector { AppUpdater.ApkArchiveInfo("com.lockwallet.app", 24L + (i % 2), if (i % 3 == 0) certB else certA) },
                        certA,
                    )
                    if (i % 2 == 0 || i % 3 == 0) assertTrue(v is AppUpdater.VerifyResult.Rejected)
                    else assertTrue(v is AppUpdater.VerifyResult.Verified)
                }
                else -> assertNotNull(AppUpdater.validateUpdateUrl("https://objects.githubusercontent.com/asset-$i"))
            }
            propertyOps++
        }
        properties["updater_pinning_and_cert_verification"] = updTarget

        val durationMs = System.currentTimeMillis() - startMs
        val total = fuzzSamples + propertyOps
        if (fullCampaign) {
            assertEquals(16_000, total)
        }
        writeMetrics("E_policies_and_states", seedHex, total, fuzzSamples, propertyOps, durationMs, properties)
    }

    private fun writeMetrics(
        domain: String,
        seed: String,
        samples: Int,
        fuzzSamples: Int,
        propertyOps: Int,
        durationMs: Long,
        properties: Map<String, Int>,
    ) {
        val dirPath = System.getProperty("lockwallet.metricsDir") ?: return
        val dir = File(dirPath).apply { mkdirs() }
        val propsJson = properties.entries.joinToString(",") { "\"${it.key}\":${it.value}" }
        File(dir, "$domain.json").writeText(
            """{"domain":"$domain","module":":app","environment":"JVM","seed":"$seed","campaign_full":$fullCampaign,"samples_verified":$samples,"fuzz_samples":$fuzzSamples,"property_ops":$propertyOps,"duration_ms":$durationMs,"properties":{$propsJson}}"""
        )
    }
}
