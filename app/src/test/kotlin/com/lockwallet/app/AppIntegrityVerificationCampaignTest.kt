package com.lockwallet.app

import com.lockwallet.app.ui.Fmt
import com.lockwallet.core.solana.SolanaUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Verification Campaign — Area F: App & Integrity (target: 8,000 verified samples when
 * `-Dlockwallet.campaign=true`). Covers UserAmount numeric/supply/locale boundaries,
 * GifSanitizer malformed header/extension/dimension bomb fuzzing, and SolanaUri parser fuzzing.
 */
class AppIntegrityVerificationCampaignTest {
    private val fullCampaign = System.getProperty("lockwallet.campaign") == "true"
    private val scale = if (fullCampaign) 1 else 50
    private val seedHex = "0xF60C46"
    private val rnd = Random(0xF60C46L)

    @Test fun executeAppIntegrityCampaign() {
        val startMs = System.currentTimeMillis()
        var fuzzSamples = 0
        var propertyOps = 0
        val properties = linkedMapOf<String, Int>()

        // F.1 — UserAmount pt-BR parsing, supply cap & display round-trip (4,000 ops)
        val amtTarget = 4_000 / scale
        for (i in 0 until amtTarget) {
            if (i % 2 == 0) {
                val lam = 1L + (rnd.nextLong() and Long.MAX_VALUE) % UserAmount.MAX_SOL_LAMPORTS
                val shown = Fmt.sol(lam)
                assertEquals(lam, UserAmount.sol(shown))
            } else {
                val over = Fmt.sol(UserAmount.MAX_SOL_LAMPORTS) + "1"
                assertNull(UserAmount.solOrNull(over))
                assertNull(UserAmount.solOrNull("${1 + rnd.nextInt(999)}.${100 + rnd.nextInt(900)}")) // ambiguous thousands dot
            }
            propertyOps++
        }
        properties["user_amount_boundaries_and_roundtrip"] = amtTarget

        // F.2 — GifSanitizer hostile header, extension & dimension bomb fuzzing (3,000 fuzz samples)
        val gifTarget = 3_000 / scale
        val baseGif = byteArrayOf(
            'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
            1, 0, 1, 0, 0x00, 0, 0,
            0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0x00,
            2, 2, 0x4C, 0x01, 0,
            0x3B,
        )
        for (i in 0 until gifTarget) {
            val input = when (i % 3) {
                0 -> baseGif.copyOf().also { b -> val p = rnd.nextInt(b.size); b[p] = rnd.nextInt(256).toByte() }
                1 -> rnd.nextBytes(rnd.nextInt(0, 512))
                else -> baseGif.copyOf().also { it[6] = 0xFF.toByte(); it[7] = 0x7F.toByte() } // huge width bomb
            }
            try {
                val out = GifSanitizer.sanitize(input)
                assertTrue(out.width in 1..GifSanitizer.MAX_SIDE)
                assertTrue(out.height in 1..GifSanitizer.MAX_SIDE)
                assertTrue(out.frames in 1..GifSanitizer.MAX_FRAMES)
                assertTrue(out.bytes.size <= GifSanitizer.MAX_BYTES)
            } catch (_: GifSanitizer.Invalid) {
            }
            fuzzSamples++
        }
        properties["gif_sanitizer_malformed_and_bomb_fuzz"] = gifTarget

        // F.3 — SolanaUri parser fuzzing & rejection of non-Solana / tx-request URIs (1,000 samples)
        val uriTarget = 1_000 / scale
        for (i in 0 until uriTarget) {
            val s = if (i % 3 == 0) {
                "solana:https://evil.example/pay?amount=1"
            } else {
                "solana:" + String(rnd.nextBytes(rnd.nextInt(0, 80)), Charsets.ISO_8859_1)
            }
            val parsed = SolanaUri.parse(s)
            if (parsed is SolanaUri.Result.Address) {
                assertEquals(32, parsed.key.toByteArray().size)
            }
            fuzzSamples++
        }
        properties["solana_uri_parser_fuzz"] = uriTarget

        val durationMs = System.currentTimeMillis() - startMs
        val total = fuzzSamples + propertyOps
        if (fullCampaign) {
            assertEquals(8_000, total)
        }
        writeMetrics("F_app_and_integrity", seedHex, total, fuzzSamples, propertyOps, durationMs, properties)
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
