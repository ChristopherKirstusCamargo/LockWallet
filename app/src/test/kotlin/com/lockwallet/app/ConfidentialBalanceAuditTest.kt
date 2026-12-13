package com.lockwallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.I18n
import com.lockwallet.app.ui.PR
import com.lockwallet.app.ui.RV
import com.lockwallet.app.ui.S
import com.lockwallet.app.ui.TxText
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.data.rpc.PrepBlocker
import com.lockwallet.data.rpc.PrivacyPrepBlockedException
import com.lockwallet.data.rpc.RpcException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

/**
 * 5.XX confidential balance (Default Ring) audit regressions:
 *  - native/V1 failure sentences are single-language technical text and were shown verbatim when opening the
 *    confidential balance (and hidden behind a generic error when preparing); they are now localized;
 *  - the review's visibility line came from the native layer untranslated; it now comes from the catalogue;
 *  - a failed confidential authorization left the user on a PIN screen that could only fail again.
 */
@RunWith(RobolectricTestRunner::class)
class ConfidentialBalanceAuditTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = listOf(8, 3, 5 + 4, 2 - 1, 14 - 7, 2 * 2).joinToString("")

    @Before fun english() { I18n.resetForTests(listOf(Locale.forLanguageTag("en-US")), null) }
    @After fun restore() {
        System.setProperty("lockwallet.testLocale", "pt-BR")
        I18n.resetForTests(listOf(Locale.forLanguageTag("pt-BR")), null)
    }

    /** Exact sentences produced by native/privacy-ring and the Kotlin JNI bridge. */
    private val nativeSentences = mapOf(
        "Saldo confidencial de SOL insuficiente ou indisponível" to { RV.CONF_INSUFFICIENT },
        "O provador TEE ou o indexador Helius não concluiu a prova; nada foi assinado" to { RV.CONF_PROVER_FAILED },
        "Sessão de privacidade encerrada" to { RV.CONF_SESSION_ENDED },
        "Sessão de privacidade encerrada durante a operação" to { RV.CONF_SESSION_ENDED },
        "Biblioteca nativa de privacidade indisponível" to { RV.CONF_UNAVAILABLE },
        "Biblioteca nativa de privacidade não foi compilada para este dispositivo" to { RV.CONF_UNAVAILABLE },
        "O endpoint Helius precisa conter api-key" to { S.SPR_BAD_URL },
        "Configure o endpoint Helius HTTPS em Ajustes → Saldo confidencial" to { S.SPR_BAD_URL },
        "Endpoint do Privacy Rings inválido" to { S.SPR_BAD_URL },
        "Endereço confidencial de destino inválido" to { RV.CONF_BAD_ADDRESS },
        "Endereço Solana de destino fora do formato canônico" to { S.BAD_ADDRESS },
        "Não foi possível consultar o slot Solana" to { RV.CONF_NETWORK_FAILED },
        "Não foi possível sincronizar os UTXOs confidenciais" to { RV.CONF_NETWORK_FAILED },
        "Não foi possível obter um blockhash atual" to { RV.CONF_NETWORK_FAILED },
        "Não foi possível verificar a árvore padrão do Default Ring" to { RV.CONF_NETWORK_FAILED },
        "Transferência confidencial contém output para destinatário não aprovado" to { RV.CONF_PREPARE_FAILED },
    )

    @Test fun nativeFailuresAreLocalizedAndNeverShownVerbatim() {
        for ((sentence, expected) in nativeSentences) {
            val shown = PrivacyErrors.localize(IllegalStateException(sentence))
            assertEquals(sentence, expected(), shown)
            assertFalse("verbatim leak: $sentence", shown.contains(sentence))
            assertFalse("Portuguese in English UI: $shown", Regex("[ãõçÃÕÇ]|\\bnão\\b").containsMatchIn(shown))
        }
    }

    @Test fun syncFailuresReadAsSyncFailuresWhenScanning() {
        assertEquals(RV.CONF_SYNC_FAILED, PrivacyErrors.localize(IllegalStateException("Falha ao sincronizar o saldo confidencial com o indexador Helius"), scanning = true))
        assertEquals(RV.CONF_SYNC_FAILED, PrivacyErrors.localize(IllegalStateException("anything else"), scanning = true))
        assertEquals(RV.CONF_INSUFFICIENT, PrivacyErrors.localize(IllegalStateException("Saldo confidencial de SOL insuficiente ou indisponível"), scanning = true))
    }

    @Test fun privateServiceFailuresKeepTheirActionableReason() {
        for ((code, message) in mapOf(
            "LW_SPR_ACCESS_DENIED" to RV.CONF_ACCESS_DENIED,
            "LW_SPR_UNSUPPORTED" to RV.CONF_SERVICE_UNAVAILABLE,
            "LW_SPR_BUSY" to RV.CONF_BUSY,
            "LW_SPR_BEHIND" to RV.CONF_INDEXER_BEHIND,
            "LW_SPR_SYNC_FAILED" to RV.CONF_SYNC_FAILED,
        )) {
            assertEquals(message, PrivacyErrors.localize(IllegalStateException(code), scanning = true))
            assertEquals(message, PrivacyErrors.localize(IllegalStateException(code)))
        }
    }

    @Test fun coordinatorRefusalsAreLocalized() {
        assertEquals(TxText.blocker(PrepBlocker.FEE_OVER_CAP), PrivacyErrors.localize(PrivacyPrepBlockedException(PrepBlocker.FEE_OVER_CAP)))
        assertEquals(TxText.blocker(PrepBlocker.SIMULATION_FAILED),
            PrivacyErrors.localize(RpcException(RpcException.Kind.RPC_ERROR, "simulação da operação confidencial recusada")))
        assertEquals(S.BLOCKHASH_EXPIRED, PrivacyErrors.localize(RpcException(RpcException.Kind.RPC_ERROR, "blockhash expirou antes do envio")))
        assertEquals(TxText.blocker(PrepBlocker.BUSY),
            PrivacyErrors.localize(RpcException(RpcException.Kind.RPC_ERROR, "transação anterior aguardando reconciliação")))
        assertEquals(RV.CONF_PREPARE_FAILED,
            PrivacyErrors.localize(RpcException(RpcException.Kind.RPC_ERROR, "a operação confidencial retiraria mais SOL do que o revisado")))
        val transport = RpcException(RpcException.Kind.TRANSPORT, "timeout")
        assertEquals(S.rpc(transport), PrivacyErrors.localize(transport))
        assertEquals(RV.CONF_BAD_RESPONSE, PrivacyErrors.localize(org.json.JSONException("No value for amountLamports")))
        assertEquals("kept", PrivacyErrors.localize(ChainModel.UserError("kept")))
    }

    @Test fun reviewVisibilityComesFromTheCatalogueInEveryLanguage() {
        for (tag in listOf("en-US", "zh-Hans", "hi-IN", "es-ES", "ar", "fr-FR", "bn-BD", "pt-BR", "id-ID", "ur-PK")) {
            I18n.resetForTests(listOf(Locale.forLanguageTag(tag)), null)
            assertEquals(PR.DEPOSIT_VIS, privacyVisibility("deposit_sol"))
            assertEquals(PR.TRANSFER_VIS, privacyVisibility("transfer_sol"))
            assertEquals(PR.WITHDRAW_VIS, privacyVisibility("withdraw_sol"))
        }
        assertTrue(runCatching { privacyVisibility("drain_all") }.exceptionOrNull() is ChainModel.UserError)
    }

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start() }
    }

    /** A confidential authorization that cannot sign must not strand the user on the PIN screen. */
    @Test fun failedConfidentialAuthorizationLeavesThePinScreen() {
        val c = controller()
        c.startFlow(FlowMode.RESTORE)
        c.submitRestore(RestoreKind.PHRASE, "neither lonely flavor argue grass remind eye tag avocado spot unusual intact".toCharArray()); c.awaitIdle()
        c.chooseAccount(c.draft!!.material!!.discover(1).first())
        c.submitName("Teste")
        c.setNewPin(pin.toCharArray())
        c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC); c.awaitIdle()
        val w = c.chain.wallet()
        assertNotNull(w)
        w!!
        val purpose = AuthPurpose.PrivacySign(w.id)
        c.go(Screen.Authorize(purpose))
        c.submitPin(pin.toCharArray(), purpose); c.awaitIdle()
        assertEquals("nothing prepared and no confidential session: back to Home", Screen.Home, c.screen)
        assertEquals(RV.AUTH_MISMATCH, c.error)
    }
}
