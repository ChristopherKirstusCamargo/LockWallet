package com.lockwallet.app

import android.content.Context
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager
import android.os.LocaleList
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.policy.SendPolicy
import com.lockwallet.app.ui.AppLanguage
import com.lockwallet.app.ui.Fmt
import com.lockwallet.app.ui.Help
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.S
import com.lockwallet.core.solana.Amounts
import com.lockwallet.core.solana.Base58
import com.lockwallet.core.solana.ParsedShieldedAddress
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.keystore.BioKeyStore
import com.lockwallet.custody.local.keystore.BioOperation
import com.lockwallet.custody.local.keystore.KekException
import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.data.price.Fiat
import com.lockwallet.data.price.PriceService
import com.lockwallet.data.rpc.LightningMultiplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private class RegressionBioKeyStore : BioKeyStore {
    private val keys = mutableMapOf<String, KeyPair>()
    private val macKeys = mutableMapOf<String, ByteArray>()

    override fun create(aliasId: ByteArray): KeySecurityLevel {
        val a = BioKeyStore.alias(aliasId)
        keys[a] = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        macKeys[BioKeyStore.macAlias(aliasId)] = ByteArray(32).also(SecureRandom()::nextBytes)
        return KeySecurityLevel.TRUSTED_ENVIRONMENT
    }

    override fun exists(aliasId: ByteArray): Boolean = BioKeyStore.alias(aliasId) in keys

    override fun publicKey(aliasId: ByteArray): ByteArray =
        keys[BioKeyStore.alias(aliasId)]?.public?.encoded ?: throw KekException(KekException.Kind.NOT_FOUND)

    override fun mac(aliasId: ByteArray, data: ByteArray): ByteArray {
        val k = macKeys[BioKeyStore.macAlias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(data)
    }

    override fun delete(aliasId: ByteArray) {
        keys.remove(BioKeyStore.alias(aliasId))
        macKeys.remove(BioKeyStore.macAlias(aliasId))
    }

    override fun decryptor(aliasId: ByteArray): BioOperation {
        val kp = keys[BioKeyStore.alias(aliasId)] ?: throw KekException(KekException.Kind.NOT_FOUND)
        val c = Cipher.getInstance(BioKeyStore.TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, kp.private, BioKeyStore.OAEP)
        return object : BioOperation {
            override val cipher: Cipher = c
            override fun finish(input: ByteArray): ByteArray = c.doFinal(input)
        }
    }
}

/**
 * Regression suite covering Z.AI GLM-5.3 audit findings (LW-RT-01..07), internal audit fixes (BF-1, BF-11),
 * Lightning settings persistence & 0-address fee comparison (§3.1–3.4), and 10-language i18n (§15.9).
 */
@RunWith(RobolectricTestRunner::class)
class AuditAndI18nRegressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = "839174"
    private val trusted1 = "GcXbfQ5yY3uxCyBNDPBbR5FjumHf89E7YHXuULfGDBBv"

    @Before fun setUp() {
        System.setProperty("lockwallet.testLocale", "pt-BR")
        I18n.resetForTests(listOf(Locale.forLanguageTag("pt-BR")), null)
    }

    @After fun tearDown() {
        System.setProperty("lockwallet.testLocale", "pt-BR")
        I18n.resetForTests(listOf(Locale.forLanguageTag("pt-BR")), null)
    }

    private fun await(c: AppController) {
        val end = System.currentTimeMillis() + 20_000
        Thread.sleep(20)
        while (c.busy && System.currentTimeMillis() < end) Thread.sleep(10)
        assertFalse("operation timed out", c.busy)
    }

    private fun newController(
        dataDir: File = tmp.newFolder(),
        custodyDir: File = tmp.newFolder(),
        rpc: AppFakeRpc = AppFakeRpc(),
        bioKeys: BioKeyStore? = RegressionBioKeyStore(),
        kek: SoftKek = SoftKek(),
    ): AppController {
        val bm = ctx.getSystemService(BiometricManager::class.java)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(bm).setCanAuthenticate(true)
        val p = LocalSecureProvider(custodyDir, kek, Clock(), bioKeys = bioKeys)
        return AppController(
            p,
            DeviceSecurityCapabilityManager(ctx, p),
            CoroutineScope(Dispatchers.Default),
            Prefs(ctx).also { it.fiat = Fiat.BRL; it.languageTag = null },
            PriceService(emptyList(), { 0L }),
            { _, _ -> true },
            transport = rpc,
            dataDir = dataDir,
        ).also { it.start() }
    }

    private fun onboard(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(
            RestoreKind.PHRASE,
            "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray(),
        )
        await(c)
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Principal")
        c.setNewPin(pin.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        await(c)
        c.home()
    }

    @Test fun bf1PercentFloorEliminatesDoubleTruncationAndOverflow() {
        // Previously `(total / 100) * pct` gave 0 for total = 99 and 75 for total = 103 at 75%.
        assertEquals(74L, Amounts.percentFloor(99L, 75))
        assertEquals(77L, Amounts.percentFloor(103L, 75))
        assertEquals(5L, Amounts.percentFloor(7L, 75))
        assertEquals(0L, Amounts.percentFloor(0L, 50))
        assertEquals(Long.MAX_VALUE, Amounts.percentFloor(Long.MAX_VALUE, 100))
        // Half of Long.MAX_VALUE (9_223_372_036_854_775_807 * 50 / 100) without 64-bit overflow.
        assertEquals(4_611_686_018_427_387_903L, Amounts.percentFloor(Long.MAX_VALUE, 50))
    }

    @Test fun lwRt04ShieldedAddressBindsFull97BytesAndPreventsEmbeddedPubkeySpoofing() {
        val approvedSolana = SolanaPublicKey.fromBase58(trusted1)
        val honestShieldedBytes = byteArrayOf(0) +
            approvedSolana.toByteArray() +
            ByteArray(32) { 0x11 } +
            ByteArray(32) { 0x22 }
        val rogueShieldedBytes = byteArrayOf(0) +
            approvedSolana.toByteArray() +
            ByteArray(32) { 0x66 } + // Attacker nullifier key!
            ByteArray(32) { 0x77 }   // Attacker viewing key!
        val honestB58 = Base58.encode(honestShieldedBytes)
        val rogueB58 = Base58.encode(rogueShieldedBytes)

        val parsedHonest = ParsedShieldedAddress.parseOrNull(honestB58)
        val parsedRogue = ParsedShieldedAddress.parseOrNull(rogueB58)
        assertNotNull(parsedHonest)
        assertNotNull(parsedRogue)
        assertEquals(approvedSolana, parsedHonest!!.embeddedSolanaAddress)
        assertEquals(approvedSolana, parsedRogue!!.embeddedSolanaAddress)

        // Malformed curve tags or wrong byte lengths are rejected.
        assertNull(ParsedShieldedAddress.parseOrNull(trusted1))
        assertNull(ParsedShieldedAddress.parseOrNull(Base58.encode(byteArrayOf(2) + ByteArray(96))))

        val store = object : SendPolicy.Store {
            val m = HashMap<String, String?>()
            override fun get(key: String): String? = m[key]
            override fun put(key: String, value: String?) { m[key] = value }
        }
        val policy = SendPolicy(store)
        policy.enableAllowlist()
        val t0 = 1_800_000_000_000L
        // Approving the 32-byte PUBLIC Solana contact NEVER authorizes a 97-byte shielded address!
        policy.addContact(trusted1, "Contato público", t0, SendPolicy.ContactKind.PUBLIC)
        val afterCooldown = t0 + SendPolicy.COOLDOWN_MS + 1_000L
        assertEquals(SendPolicy.Verdict.Allowed, policy.check(trusted1, 10_000L, afterCooldown, emptySet()))
        assertTrue(policy.checkShielded(rogueB58, 10_000L, afterCooldown, emptySet()) is SendPolicy.Verdict.Blocked)
        assertTrue(policy.checkShielded(honestB58, 10_000L, afterCooldown, emptySet()) is SendPolicy.Verdict.Blocked)

        // Approving the honest 97-byte SHIELDED contact authorizes ONLY that exact 97-byte identity after 24h, NEVER rogueB58!
        policy.addContact(honestB58, "Contato blindado", t0, SendPolicy.ContactKind.SHIELDED)
        assertTrue(policy.checkShielded(honestB58, 10_000L, t0 + 60_000L, emptySet()) is SendPolicy.Verdict.Blocked)
        assertEquals(SendPolicy.Verdict.Allowed, policy.checkShielded(honestB58, 10_000L, afterCooldown, emptySet()))
        assertTrue(policy.checkShielded(rogueB58, 10_000L, afterCooldown, emptySet()) is SendPolicy.Verdict.Blocked)
    }

    @Test fun lightningSettingsMultiplierPersistsWithoutRevertingAndEstimatesWorkWithZeroContacts() {
        val dataDir = tmp.newFolder("lp-data")
        val custodyDir = tmp.newFolder("lp-custody")
        val rpc = AppFakeRpc()
        val kek = SoftKek()
        val bio = RegressionBioKeyStore()
        val c1 = newController(dataDir, custodyDir, rpc, bio, kek)
        onboard(c1)

        // Open Lightning settings (PIN + Biometric) with ZERO trusted addresses registered.
        c1.openLightningSettings()
        c1.submitPin(pin.toCharArray(), AuthPurpose.OpenLightningSettings)
        await(c1)
        assertTrue(c1.lightningSettingsAuthorized)
        assertTrue(c1.chain.lightningPolicy.trustedAddresses().isEmpty())

        // §3.4: Fee breakdown across 2x, 3x, 4x, 5x loads cleanly even with 0 trusted addresses!
        kotlinx.coroutines.runBlocking { c1.chain.refreshLightningAllEstimates() }
        await(c1)
        val est = c1.chain.lightningAllBudgets
        assertEquals(4, est.size)
        assertTrue(est.getValue(LightningMultiplier.X2).totalFeeLamports <= est.getValue(LightningMultiplier.X3).totalFeeLamports)
        assertTrue(est.getValue(LightningMultiplier.X3).totalFeeLamports <= est.getValue(LightningMultiplier.X4).totalFeeLamports)
        assertTrue(est.getValue(LightningMultiplier.X4).totalFeeLamports <= est.getValue(LightningMultiplier.X5).totalFeeLamports)

        // §3.1: Selecting 4x inside authorized Lightning settings updates and persists without kicking back to Authorize.
        c1.setLightningMultiplierInSettings(LightningMultiplier.X4)
        await(c1)
        assertEquals(LightningMultiplier.X4, c1.chain.lightningPolicy.multiplier())
        assertEquals(Screen.Settings(SettingsSection.LIGHTNING), c1.screen)

        // Reload controller from disk -> 4x remains persisted!
        val c2 = newController(dataDir, custodyDir, rpc, bio, kek)
        c2.submitPin(pin.toCharArray(), null)
        await(c2)
        assertEquals(LightningMultiplier.X4, c2.chain.lightningPolicy.multiplier())
    }

    @Test fun lwRt01AndLwRt02ContextualBiometricPromptAndPreSignDailyLimitCheck() {
        val c = newController()
        onboard(c)
        c.submitPin(pin.toCharArray(), AuthPurpose.AddLightningAddress(trusted1, "Cofre frio"))
        await(c)

        // LW-RT-01: Biometric prompt receives explicit SOL amount, trusted label, and full grouped 44-char address.
        // Production builds: sub = "<amount> SOL → <label>", desc = "<grouped address>\nTaxa: <fee> SOL".
        // H-08: first send to this trusted address is a new destination — the typed tail is required.
        // M-24: preparing stops at the Lightning Review screen; the prompt only appears after confirming it.
        c.chain.sendLightningSol(trusted1, "0,25", LightningMultiplier.X3, typedTail = "DBBv")
        await(c)
        assertEquals(Screen.LightningReview, c.screen)
        assertNull(c.lastLightningPromptContext)
        c.chain.authorizeLightning()
        await(c)
        val ctxPair = c.lastLightningPromptContext
        assertNotNull(ctxPair)
        assertTrue(ctxPair!!.first.contains("0,25") || ctxPair.first.contains("0.25"))
        assertTrue(ctxPair.first.contains("Cofre frio"))
        assertTrue(ctxPair.second.contains(trusted1.chunked(4).joinToString(" ")))

        // LW-RT-02: Tighten daily limit to 0.30 SOL (0.25 SOL already spent -> only 0.05 SOL left) and verify Lightning blocks!
        c.home()
        c.chain.policy.requestLimit(300_000_000L, 1_800_000_000_000L)
        val sentBefore = c.chain.lightningPrepared
        assertNull(sentBefore)
        c.chain.sendLightningSol(trusted1, "0,10", LightningMultiplier.X2)
        await(c)
        assertNotNull(c.error)
    }

    @Test fun bf11ManualLockdownDisablesBiometricImmediately() {
        val c = newController()
        onboard(c)
        assertTrue(c.unlocked)
        c.lockdown()
        await(c)
        assertTrue(c.locked)
        assertFalse("manual lockdown must fail-closed biometric unlock until PIN is entered", c.canUseBiometric)
    }

    @Test fun section15InternationalizationAutomaticFallbackRtlAndPersistence() {
        System.clearProperty("lockwallet.testLocale")

        // 1. Ordered LocaleList priority & English fallback for unsupported locales (§15.1–15.2).
        assertEquals(
            AppLanguage.EN,
            I18n.resolveSystemLanguage(listOf(Locale.forLanguageTag("de-DE"), Locale.forLanguageTag("ja-JP"))),
        )
        assertEquals(
            AppLanguage.ES,
            I18n.resolveSystemLanguage(listOf(Locale.forLanguageTag("de-DE"), Locale.forLanguageTag("es-MX"), Locale.forLanguageTag("pt-BR"))),
        )
        assertEquals(
            AppLanguage.PT_BR,
            I18n.resolveSystemLanguage(listOf(Locale.forLanguageTag("pt-PT"))),
        )
        assertEquals(
            AppLanguage.ZH_HANS,
            I18n.resolveSystemLanguage(listOf(Locale.forLanguageTag("zh-CN"))),
        )
        // Traditional Chinese falls through to next preferred or English rather than forcing Simplified if English follows.
        assertEquals(
            AppLanguage.EN,
            I18n.resolveSystemLanguage(listOf(Locale.forLanguageTag("zh-TW"))),
        )

        // 2. Context-driven syncFromContext across Arabic (RTL), German (EN fallback), and manual override.
        val arCfg = Configuration(ctx.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("ar-SA"))
        }
        val arCtx = ctx.createConfigurationContext(arCfg)
        I18n.syncFromContext(arCtx, savedManualTag = null)
        assertEquals(AppLanguage.AR, I18n.lang)
        assertTrue(I18n.isAutomatic)
        assertEquals(LayoutDirection.Rtl, I18n.lang.layoutDirection)

        val deCfg = Configuration(ctx.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("de-DE"))
        }
        val deCtx = ctx.createConfigurationContext(deCfg)
        I18n.syncFromContext(deCtx, savedManualTag = null)
        assertEquals(AppLanguage.EN, I18n.lang)
        assertEquals(LayoutDirection.Ltr, I18n.lang.layoutDirection)

        // 3. All 10 languages have non-blank core strings, localized Help topics without version strings, and correct RTL flags.
        assertEquals(10, AppLanguage.entries.size)
        val semver = Regex("""\b\d+\.\d+\.\d+\b""")
        for (language in AppLanguage.entries) {
            I18n.applyLanguage(language.tag)
            assertEquals(language, I18n.lang)
            val expectRtl = language == AppLanguage.AR || language == AppLanguage.UR_PK
            assertEquals(expectRtl, language.isRtl)
            assertTrue(S.UNLOCKING.isNotBlank())
            assertTrue(S.BIO_CANCELLED.isNotBlank())
            assertTrue(S.LOCK_TITLE.isNotBlank())
            assertTrue(Help.INDEX.isNotEmpty())
            for ((_, qaList) in Help.INDEX) {
                for ((q, a) in qaList) {
                    assertTrue("blank help in ${language.tag}", q.isNotBlank() && a.isNotBlank())
                    assertFalse("semver in help (${language.tag}): $a", semver.containsMatchIn(a))
                }
            }
        }

        // 4. Manual override persistence in Prefs and clean return to Automatic.
        val prefs = Prefs(ctx)
        prefs.languageTag = AppLanguage.FR.tag
        assertEquals("fr", prefs.languageTag)
        I18n.syncFromContext(deCtx, prefs.languageTag)
        assertEquals(AppLanguage.FR, I18n.lang)
        assertFalse(I18n.isAutomatic)

        prefs.languageTag = null
        I18n.syncFromContext(arCtx, prefs.languageTag)
        assertTrue(I18n.isAutomatic)
        assertEquals(AppLanguage.AR, I18n.lang)

        // 5. Regional decimal formatting & ambiguity protection without breaking protocol amounts.
        I18n.applyLanguage("pt-BR")
        assertTrue(Fmt.sol(1_500_000_000L).contains("1,5"))
        assertTrue(UserAmount.ambiguous("1.000"))
        assertFalse(UserAmount.ambiguous("1,5"))

        I18n.applyLanguage("en")
        assertTrue(Fmt.sol(1_500_000_000L).contains("1.5"))
        assertTrue(UserAmount.ambiguous("1,000"))
        assertFalse(UserAmount.ambiguous("1.125"))
        assertEquals(1_125_000_000L, UserAmount.sol("1.125"))
    }

    /** L-07: BioKeyStore whose create() always fails — seal() must not silently pretend biometrics are on. */
    private class FailingBioKeyStore : BioKeyStore {
        override fun create(aliasId: ByteArray): KeySecurityLevel = throw KekException(KekException.Kind.UNAVAILABLE)
        override fun exists(aliasId: ByteArray): Boolean = false
        override fun publicKey(aliasId: ByteArray): ByteArray = throw KekException(KekException.Kind.NOT_FOUND)
        override fun mac(aliasId: ByteArray, data: ByteArray): ByteArray = throw KekException(KekException.Kind.NOT_FOUND)
        override fun delete(aliasId: ByteArray) {}
        override fun decryptor(aliasId: ByteArray): BioOperation = throw KekException(KekException.Kind.NOT_FOUND)
    }

    private fun sealNewVaultViaRestore(c: AppController) {
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(
            RestoreKind.PHRASE,
            "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray(),
        )
        await(c)
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Principal")
        c.setNewPin(pin.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        await(c)
    }

    @Test fun failedBiometricEnrolmentAtVaultCreationIsSurfacedNotSilent() {
        val c = newController(bioKeys = FailingBioKeyStore())
        sealNewVaultViaRestore(c)
        // The wallet is sealed and usable by PIN; the user must be told biometrics are off.
        assertTrue(c.vaultPresent)
        assertTrue(c.screen is Screen.Detail)
        assertFalse(c.provider.biometricEnabled())
        assertEquals(S.BIO_ENABLE_FAILED, c.error)
    }

    @Test fun successfulBiometricEnrolmentAtVaultCreationShowsNoWarning() {
        val c = newController(bioKeys = RegressionBioKeyStore())
        sealNewVaultViaRestore(c)
        assertTrue(c.vaultPresent)
        assertTrue(c.screen is Screen.Detail)
        assertTrue(c.provider.biometricEnabled())
        assertNull(c.error)
    }
}
