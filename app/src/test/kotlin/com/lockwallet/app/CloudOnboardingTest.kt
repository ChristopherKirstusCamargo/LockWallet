package com.lockwallet.app

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.App
import com.lockwallet.app.ui.CS
import com.lockwallet.app.ui.Platform
import com.lockwallet.app.ui.S
import com.lockwallet.custody.local.CloudBackupPasswords
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import com.lockwallet.custody.local.UnlockResult
import com.lockwallet.custody.local.exportCloudBackup
import com.lockwallet.custody.local.keystore.AuthMode
import com.lockwallet.custody.local.material.PendingMaterial
import com.lockwallet.custody.local.openCloudRecovery
import com.lockwallet.data.backup.AccessToken
import com.lockwallet.data.backup.BackupObjectName
import com.lockwallet.data.backup.CloudAccount
import com.lockwallet.data.backup.CloudBackupStorage
import com.lockwallet.data.backup.CloudProviderId
import com.lockwallet.data.backup.CloudProviders
import com.lockwallet.data.backup.EncryptedBackupBlob
import com.lockwallet.data.backup.RemoteBackup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** In-memory provider: what the app uploads is kept byte for byte; tokens seen are recorded so tests can check wiping. */
internal class FakeCloudStorage(private val id: CloudProviderId = CloudProviderId.GOOGLE_DRIVE) : CloudBackupStorage {
    override val descriptor = CloudProviders.of(id)
    val objects = linkedMapOf<String, Pair<BackupObjectName, ByteArray>>()
    val tokens = mutableListOf<AccessToken>()
    @Volatile var gateCreate: CountDownLatch? = null
    @Volatile var createEntered: CountDownLatch? = null
    private var n = 0

    override fun account(token: AccessToken): CloudAccount { tokens += token; return CloudAccount(id, "Teste", null, null) }
    override fun list(token: AccessToken): List<RemoteBackup> = synchronized(objects) {
        objects.map { (rid, v) -> RemoteBackup(id, rid, v.first, v.second.size, null) }
    }
    override fun create(token: AccessToken, name: BackupObjectName, blob: EncryptedBackupBlob): RemoteBackup {
        createEntered?.countDown()
        gateCreate?.await(10, TimeUnit.SECONDS)
        val rid = "obj${n++}"
        synchronized(objects) { objects[rid] = name to blob.bytes() }
        return RemoteBackup(id, rid, name, blob.size, null)
    }
    override fun download(token: AccessToken, backup: RemoteBackup): EncryptedBackupBlob =
        EncryptedBackupBlob.of(synchronized(objects) { objects.getValue(backup.remoteId).second })
    override fun delete(token: AccessToken, backup: RemoteBackup) { synchronized(objects) { objects.remove(backup.remoteId) } }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudOnboardingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val pin = listOf(8, 3, 9, 1, 7, 4).joinToString("")
    private val pw = "abandon ability able about above absent absorb abstract"

    private fun controller(storage: FakeCloudStorage, auth: suspend () -> GoogleAuthResult = { GoogleAuthResult.Token("google-test-token".toCharArray()) }): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also {
            it.start()
            it.cloud.googleClientId = "123-test.apps.googleusercontent.com"
            it.cloud.storageFactory = { storage }
            it.googleAuthorizer = auth
        }
    }

    private fun until(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(10) }
    }

    private fun existingBackup(): Pair<ByteArray, String> {
        val src = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        val phrase = "neither lonely flavor argue grass remind eye tag avocado spot unusual intact"
        val w = PendingMaterial.fromPhrase(phrase.toCharArray()).use { m ->
            src.seal(src.beginNewVault(AuthMode.PIN_ONLY), m, m.discover(1)[0], "Origem", newPin = pin.toCharArray())
        }
        val bytes = (src.completeUnlock(src.beginUnlock(w.id), pin.toCharArray()) as UnlockResult.Success).session
            .use { it.exportCloudBackup(pw.toCharArray()) }.bytes()
        return bytes to w.address.toBase58()
    }

    @Test fun backupInTheAccountLeadsStraightToRestore() {
        val storage = FakeCloudStorage()
        val (bytes, address) = existingBackup()
        storage.objects["old"] = BackupObjectName.random() to bytes
        val c = controller(storage)
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("restore screen") { c.screen == Screen.CloudRestore }
        assertTrue(c.draft!!.cloudAuto); assertFalse(c.draft!!.cloudCreate)
        assertNull(c.draft!!.material) // nothing generated: the account already has a wallet
        c.cloud.restore(c.cloud.backups.single(), pw.toCharArray())
        until("address preview") { c.cloudPreview != null }
        assertEquals(address, c.cloudPreview!!.address.toBase58())
        c.confirmCloudRecovery()
        assertEquals(Screen.Name, c.screen)
        assertEquals(CloudState.DISCONNECTED, c.cloud.state) // token dropped once the material is in the draft
        assertTrue(storage.tokens.all { !it.isUsable(System.currentTimeMillis()) })
        c.submitName("Conta 1"); c.setNewPin(pin.toCharArray()); c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        until("restored wallet") { c.wallets.isNotEmpty() && !c.busy }
        assertEquals(address, c.wallets.single().address.toBase58())
        assertEquals(1, storage.objects.size) // restore never uploads
    }

    @Test fun emptyAccountCreatesANewWalletAndUploadsItsVerifiedBackup() {
        val storage = FakeCloudStorage()
        val c = controller(storage)
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("new material") { c.draft?.material != null && !c.busy }
        assertEquals(Screen.CloudOnboard, c.screen)
        assertTrue(c.draft!!.cloudCreate)
        assertEquals(12, c.draft!!.material!!.wordCount)
        val address = c.draft!!.account!!.address

        // A weak password is refused before anything is sealed or kept.
        c.setCloudCreatePassword("12345678901234567890".toCharArray())
        until("weak refusal") { !c.busy }
        assertEquals(CS.PW_WEAK, c.error); assertFalse(c.cloud.hasPendingUpload); assertEquals(Screen.CloudOnboard, c.screen)

        val generated = CloudBackupPasswords.generate()
        val keep = generated.copyOf()
        c.setCloudCreatePassword(generated)
        until("naming") { c.screen == Screen.Name }
        assertTrue(generated.all { it == '\u0000' }) // ownership taken and wiped
        assertTrue(c.cloud.hasPendingUpload)
        assertTrue(storage.objects.isEmpty()) // nothing leaves the device before the local vault is sealed

        c.submitName("Conta 1"); c.setNewPin(pin.toCharArray()); c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        until("verified upload") { c.cloud.state == CloudState.VERIFIED }
        assertEquals(Screen.CloudOnboard, c.screen)
        assertNull(c.draft)
        assertEquals(address, c.wallets.single().address)
        assertFalse(c.cloud.hasPendingUpload)
        val uploaded = storage.objects.values.single().second
        c.provider.openCloudRecovery(uploaded, keep).use { assertEquals(address, it.address); assertTrue(it.alreadyInVault) }
        keep.fill('\u0000')

        c.finishCloudOnboarding()
        assertEquals(Screen.Home, c.screen); assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        assertTrue(storage.tokens.all { !it.isUsable(System.currentTimeMillis()) })
    }

    @Test fun lockWhileCreatingDropsTokenPackageAndDraft() {
        val storage = FakeCloudStorage()
        val c = controller(storage)
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("new material") { c.draft?.material != null && !c.busy }
        val m = c.draft!!.material!!
        c.setCloudCreatePassword(CloudBackupPasswords.generate())
        until("naming") { c.screen == Screen.Name }
        c.lockNow()
        assertNull(c.draft); assertFalse(c.cloud.hasPendingUpload)
        assertEquals(CloudState.DISCONNECTED, c.cloud.state); assertNull(c.cloud.account)
        assertTrue(runCatching { m.account(com.lockwallet.custody.local.material.AccountProfile.PRIMARY, 0) }.isFailure)
        assertTrue(storage.tokens.all { !it.isUsable(System.currentTimeMillis()) })
        assertTrue(c.wallets.isEmpty()); assertTrue(storage.objects.isEmpty())
    }

    @Test fun lockDuringTheUploadIsNeverReportedAsVerified() {
        val storage = FakeCloudStorage().apply { gateCreate = CountDownLatch(1); createEntered = CountDownLatch(1) }
        val c = controller(storage)
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("new material") { c.draft?.material != null && !c.busy }
        c.setCloudCreatePassword(CloudBackupPasswords.generate())
        until("naming") { c.screen == Screen.Name }
        c.submitName("Conta 1"); c.setNewPin(pin.toCharArray()); c.sealNewVault(AuthMode.PIN_AND_BIOMETRIC)
        assertTrue(storage.createEntered!!.await(20, TimeUnit.SECONDS))
        c.lockNow()
        storage.gateCreate!!.countDown()
        Thread.sleep(400)
        assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        assertFalse(c.cloud.hasPendingUpload)
        assertEquals(Screen.Lock, c.screen)
        assertEquals(1, c.wallets.size) // the sealed wallet stays; its backup can be redone from Settings
    }

    @Test fun lateGoogleTokenAfterLockIsWipedAndNothingIsDecided() {
        val storage = FakeCloudStorage()
        val gate = CompletableDeferred<GoogleAuthResult>()
        val c = controller(storage) { gate.await() }
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        assertEquals(Screen.CloudOnboard, c.screen); assertEquals(CloudState.AUTHORIZING, c.cloud.state)
        c.lockNow()
        val late = "late-google-token".toCharArray()
        gate.complete(GoogleAuthResult.Token(late))
        Thread.sleep(300)
        assertTrue(storage.tokens.isEmpty()) // never used against the provider
        assertEquals(CloudState.DISCONNECTED, c.cloud.state); assertNull(c.draft)
        assertEquals(Screen.Home, c.screen)
    }

    @Test fun cancelledGooglePickerReturnsQuietlyAndUnavailableExplains() {
        val storage = FakeCloudStorage()
        var outcome: GoogleAuthResult = GoogleAuthResult.Cancelled
        val c = controller(storage) { outcome }
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("cancelled") { c.cloud.state == CloudState.DISCONNECTED }
        assertNull(c.cloud.message)
        outcome = GoogleAuthResult.Unavailable
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        until("unavailable") { c.cloud.state == CloudState.FAILED }
        assertEquals(CS.GOOGLE_UNAVAILABLE, c.cloud.message)
        assertTrue(storage.tokens.isEmpty())
    }

    @Test fun unconfiguredProviderNeverStartsAFlow() {
        val storage = FakeCloudStorage()
        val c = controller(storage)
        c.cloud.googleClientId = ""
        c.startCloudOnboarding(CloudProviderId.GOOGLE_DRIVE)
        assertEquals(CS.NOT_CONFIGURED, c.cloud.message)
        assertNull(c.draft); assertEquals(Screen.Home, c.screen); assertEquals(CloudState.DISCONNECTED, c.cloud.state)
    }
}

/** The welcome screen's cloud pill: Google and GitHub marks, accessible names, clean refusal when not configured. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class WelcomeCloudPillTest {
    @get:Rule(order = 0) val offline = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null } }
        override fun after() { MainActivity.rpcOverride = null }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun open(configure: (AppController) -> Unit = {}): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        val c = AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start(); it.cloud.onedriveClientId = ""; it.cloud.githubClientId = ""; it.cloud.googleClientId = "" }
        configure(c)
        rule.runOnUiThread { rule.activity.setContent { App(c, Platform({}, {}, {})) } }
        rule.mainClock.advanceTimeBy(1_500)
        return c
    }

    @Test fun pillShowsGoogleAndGithubOnly() {
        open()
        rule.onNodeWithTag("create").assertExists()
        rule.onNodeWithTag("restore").assertExists()
        rule.onNodeWithTag("welcome-cloud-google").assertExists().assertContentDescriptionEquals(CS.WITH_GOOGLE)
        rule.onNodeWithTag("welcome-cloud-github").assertExists().assertContentDescriptionEquals(CS.WITH_GITHUB)
        rule.onNodeWithTag("welcome-cloud-onedrive").assertDoesNotExist()
    }

    @Test fun unconfiguredProviderExplainsInsteadOfFailingSilently() {
        val c = open()
        rule.onNodeWithTag("welcome-cloud-google").performClick(); rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithTag("welcome-cloud-message").assertExists()
        rule.onNodeWithText(CS.NOT_CONFIGURED).assertExists()
        assertEquals(Screen.Home, c.screen); assertNull(c.draft); assertEquals(CloudState.DISCONNECTED, c.cloud.state)
    }

    @Test fun githubWarnsBeforeSignInFromTheWelcomePill() {
        val opened = mutableListOf<String>()
        val c = open { it.cloud.githubClientId = "Iv1.smoketest01"; it.browserRunner = { u -> opened += u } }
        rule.onNodeWithTag("welcome-cloud-github").performClick(); rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText(CS.GH_TITLE).assertExists()
        assertNull(c.draft); assertEquals(CloudState.DISCONNECTED, c.cloud.state); assertTrue(opened.isEmpty())
        rule.onNodeWithText(S.CANCEL).performClick(); rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText(CS.GH_TITLE).assertDoesNotExist()
        assertEquals(Screen.Home, c.screen)
    }

    @Test fun googleSignInOpensTheUnifiedScreen() {
        val gate = CompletableDeferred<GoogleAuthResult>()
        val c = open { it.cloud.googleClientId = "123-test.apps.googleusercontent.com"; it.googleAuthorizer = { gate.await() } }
        rule.onNodeWithTag("welcome-cloud-google").performClick(); rule.mainClock.advanceTimeBy(1_000)
        assertEquals(Screen.CloudOnboard, c.screen)
        assertNotNull(c.draft); assertEquals(CloudState.AUTHORIZING, c.cloud.state)
        rule.onNodeWithText(CS.ONBOARD_TITLE).assertExists()
        rule.runOnUiThread { c.home() }
        gate.complete(GoogleAuthResult.Cancelled)
        rule.mainClock.advanceTimeBy(800)
        assertEquals(Screen.Home, c.screen); assertNull(c.draft)
    }
}
