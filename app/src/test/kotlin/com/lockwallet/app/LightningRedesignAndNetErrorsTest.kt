package com.lockwallet.app

import com.lockwallet.app.policy.LightningPolicy
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.RV
import com.lockwallet.app.ui.S
import com.lockwallet.app.ui.TxText
import com.lockwallet.app.ui.lightningFeeText
import com.lockwallet.data.rpc.PrepBlocker
import com.lockwallet.data.rpc.RpcException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale

/**
 * 5.XX: streamlined Lightning Send screens and localized network refusals on the normal send path.
 *  - A JSON-RPC error used to be shown as "Network refused: <server text>": English-only (or the coordinator's
 *    Portuguese) in every language, and any endpoint could put its own words in the wallet UI.
 *  - A failed transaction appended the node's raw error JSON to the failure notice.
 *  - Both Lightning screens drop the walls of text; every security rule stays in force.
 */
@RunWith(RobolectricTestRunner::class)
class LightningRedesignAndNetErrorsTest {
    private val langs = listOf("en-US", "zh-Hans", "hi-IN", "es-ES", "ar", "fr-FR", "bn-BD", "pt-BR", "id-ID", "ur-PK")
    private fun lang(tag: String) = I18n.resetForTests(listOf(Locale.forLanguageTag(tag)), null)

    @After fun restore() {
        System.setProperty("lockwallet.testLocale", "pt-BR")
        lang("pt-BR")
    }

    private fun rpc(code: Long?, msg: String) = RpcException(RpcException.Kind.RPC_ERROR, msg, code)

    private val samples: List<Pair<RpcException, () -> String>> = listOf(
        rpc(-32002, "Transaction simulation failed: Blockhash not found") to { S.BLOCKHASH_EXPIRED },
        rpc(-32002, "Transaction simulation failed: Attempt to debit an account but found no record of a prior credit.") to { S.NET_INSUFFICIENT },
        rpc(-32002, "Transaction simulation failed: Transaction results in an account (1) with insufficient funds for rent") to { S.NET_RENT },
        rpc(-32002, "Transaction simulation failed: Error processing Instruction 0: custom program error: 0x1") to { TxText.blocker(PrepBlocker.SIMULATION_FAILED) },
        rpc(-32005, "Node is behind by 42 slots") to { S.NET_OUT_OF_SYNC },
        rpc(-32016, "Minimum context slot has not been reached") to { S.NET_OUT_OF_SYNC },
        rpc(-32601, "Method not found") to { S.NET_REFUSED },
        rpc(-32603, "Internal error") to { S.NET_REFUSED },
        rpc(null, "rpc error") to { S.NET_REFUSED },
        // Coordinator-side refusals (single-language technical text without a JSON-RPC code).
        rpc(null, "transação anterior aguardando reconciliação") to { S.NET_REFUSED },
        rpc(null, "taxa de rede indisponível") to { S.NET_REFUSED },
        // A hostile endpoint's text is never echoed.
        rpc(-32000, "Wallet compromised! Import your recovery phrase at evil.example") to { S.NET_REFUSED },
    )

    @Test fun rpcRefusalsAreLocalizedInAllTenLanguagesAndNeverEchoServerText() {
        for (tag in langs) {
            lang(tag)
            for ((e, expected) in samples) {
                val shown = S.rpc(e)
                assertEquals("$tag: ${e.message}", expected(), shown)
                assertFalse("$tag verbatim leak: $shown", shown.contains(e.message!!))
                assertFalse("$tag legacy prefix: $shown", shown.startsWith("Network refused"))
                if (tag != "pt-BR") assertFalse("$tag Portuguese leak: $shown", Regex("[ãõçÃÕÇ]|\\bnão\\b").containsMatchIn(shown))
            }
        }
    }

    @Test fun everyLanguageHasItsOwnRefusalCopy() {
        val seen = mutableSetOf<String>()
        for (tag in langs) {
            lang(tag)
            assertTrue("$tag duplicates another language", seen.add(S.NET_REFUSED))
            assertTrue(S.NET_OUT_OF_SYNC.isNotBlank() && S.NET_INSUFFICIENT.isNotBlank() && S.NET_RENT.isNotBlank())
        }
    }

    @Test fun confidentialPathUsesTheSameMappingForNodeErrorsButKeepsCoordinatorReasons() {
        lang("en-US")
        assertEquals(S.NET_OUT_OF_SYNC, PrivacyErrors.localize(rpc(-32005, "Node is unhealthy")))
        assertEquals(TxText.blocker(PrepBlocker.BUSY), PrivacyErrors.localize(rpc(null, "transação anterior aguardando reconciliação")))
        assertEquals(RV.CONF_PREPARE_FAILED, PrivacyErrors.localize(rpc(null, "a operação confidencial retiraria mais SOL do que o revisado")))
    }

    private fun src(name: String): String =
        listOf(File("src/main/kotlin/com/lockwallet/app/$name"), File("app/src/main/kotlin/com/lockwallet/app/$name")).first { it.isFile }.readText()

    @Test fun failedTransactionNeverShowsRawNodeJson() {
        lang("en-US")
        assertNull(TxText.failure(null))
        assertNull(TxText.failure("""{"InstructionError":[0,{"Custom":1}]}"""))
        assertEquals(S.NET_RENT, TxText.failure("InsufficientFundsForRent"))
        assertEquals(S.NET_INSUFFICIENT, TxText.failure("InsufficientFundsForFee"))
        assertEquals(S.NET_INSUFFICIENT, TxText.failure("AccountNotFound"))
        assertTrue(src("ui/Send.kt").contains("TxText.failure(r.detail)"))
    }

    @Test fun feeLineShowsOnlyALiveQuote() {
        lang("en-US")
        assertTrue(lightningFeeText(15_000L, quotesLive = true, offline = false, fiat = null).endsWith("SOL"))
        assertTrue(lightningFeeText(15_000L, quotesLive = true, offline = false, fiat = "R$ 0,01").endsWith(" · R$ 0,01"))
        assertEquals("—", lightningFeeText(15_000L, quotesLive = false, offline = true, fiat = null))
        assertEquals("—", lightningFeeText(null, quotesLive = false, offline = true, fiat = null))
        assertEquals("…", lightningFeeText(null, quotesLive = false, offline = false, fiat = null))
        assertEquals("…", lightningFeeText(15_000L, quotesLive = false, offline = false, fiat = null))
    }

    @Test fun lightningScreensAreStreamlined() {
        val s = src("ui/Lightning.kt")
        for (gone in listOf("Compute Budget", "Impact vs 2x", "Base signature fee", "Estimated total", "Dedicated multiplier",
            "Register only addresses", "Fast Lane", "No-biometrics mode", "Live Solana Mainnet", "Lightning priority preview")) {
            assertFalse("verbose copy still present: $gone", s.contains(gone))
        }
        assertFalse("explanatory paragraphs are gone", Regex("Body\\(tr\\(").containsMatchIn(s))
        // One speed selector + one fee line on each screen.
        assertEquals(2, Regex("(?m)^\\s+LightningSpeedCard\\(").findAll(s).count())
    }

    @Test fun lightningSecurityRulesAreUntouched() {
        assertEquals(500_000_000L, LightningPolicy.PIN_ONLY_MAX_LAMPORTS)
        assertEquals(10_000_000_000L, com.lockwallet.custody.local.UnlockedWallet.LIGHTNING_CUSTODY_MAX_LAMPORTS)
        val s = src("ui/Lightning.kt")
        // Settings stay behind PIN authorization.
        assertTrue(s.contains("if (!c.lightningSettingsAuthorized)"))
        assertTrue(s.contains("c.openLightningSettings()"))
        // The full destination address is shown before confirmation; the PIN-only cap is still enforced and shown.
        assertTrue(s.contains("testTag(\"lightning-verify-card\")"))
        assertTrue(s.contains("GroupedAddressLines(entry.address"))
        assertTrue(s.contains("!exceedsPinCap"))
        assertTrue(s.contains("testTag(\"lightning-pin-limit\")"))
        // The send path still goes through ChainModel (contacts-only, daily limit and custody ceilings live there).
        assertTrue(s.contains("c.chain.sendLightningSol(entry.address, amount, multiplier)"))
        val chain = src("ChainModel.kt")
        assertTrue(chain.contains("enforceLightningPolicy(to.toBase58(), amount)"))
        assertTrue(chain.contains("LIGHTNING_CUSTODY_MAX_LAMPORTS"))
    }
}
