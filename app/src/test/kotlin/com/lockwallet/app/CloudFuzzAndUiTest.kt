package com.lockwallet.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.lockwallet.app.ui.App
import com.lockwallet.app.ui.CS
import com.lockwallet.app.ui.Platform
import com.lockwallet.app.ui.S
import com.lockwallet.app.ui.decodeAccountPhoto
import com.lockwallet.custody.local.DeviceSecurityCapabilityManager
import com.lockwallet.custody.local.LocalSecureProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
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
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.random.Random

/** Deterministic fuzzing of the app-side cloud gates (redirect intents, account photo decoding). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CloudAppFuzzTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private fun report(target: String, n: Int) = println("FUZZ app $target samples=$n")

    private fun controller(): AppController {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        return AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start(); it.cloud.onedriveClientId = ""; it.cloud.githubClientId = ""; it.cloud.googleClientId = "" }
    }

    @Test fun hostileIntentsNeverReachTheSignInFlow() {
        val r = Random(0xA0_0001)
        val c = controller()
        val schemes = listOf("lockwallet", "LOCKWALLET", "lockwallet2", "https", "http", "intent", "content", "file", "")
        val hosts = listOf("oauth", "OAUTH", "oauth.", "evil", "oauth:443", "user@oauth", "", "oauth%2fonedrive")
        val paths = listOf("/onedrive", "/onedrive/", "/OneDrive", "/onedrive/../x", "//onedrive", "/github", "", "/onedrive%00")
        val actions = listOf(Intent.ACTION_VIEW, Intent.ACTION_MAIN, Intent.ACTION_SEND, null)
        var n = 0; var passed = 0
        repeat(6_000) { i ->
            val q = when (r.nextInt(5)) {
                0 -> "code=a&state=b"; 1 -> "state=" + "x".repeat(r.nextInt(1, 6000)); 2 -> "code=a&code=b&state=c"
                3 -> "%26state%3Dx#frag"; else -> (1..r.nextInt(0, 60)).map { (r.nextInt(0x21, 0x7f)).toChar() }.joinToString("")
            }
            val u = "${schemes[r.nextInt(schemes.size)]}://${hosts[r.nextInt(hosts.size)]}${paths[r.nextInt(paths.size)]}?$q"
            val intent = Intent(actions[r.nextInt(actions.size)]).setData(Uri.parse(u))
            val got = oneDriveReturn(intent)
            if (got != null) {
                passed++
                val d = Uri.parse(got)
                assertEquals("lockwallet", d.scheme); assertEquals("oauth", d.host); assertEquals("/onedrive", d.path)
                assertEquals(Intent.ACTION_VIEW, intent.action); assertTrue(got.length <= 4096)
            }
            // No sign-in is pending: whatever passes the filter is still ignored by the flow.
            if (got != null) c.cloud.onRedirect(got)
            assertEquals(CloudState.DISCONNECTED, c.cloud.state); assertNull(c.cloud.account)
            n++
        }
        assertNull(oneDriveReturn(null))
        assertNotNull(oneDriveReturn(Intent(Intent.ACTION_VIEW, Uri.parse("lockwallet://oauth/onedrive?code=a&state=b"))))
        assertTrue(passed > 0)
        assertEquals(6_000, n); report("oneDriveReturn+onRedirect.hostileIntents", n)
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(java.nio.ByteBuffer.allocate(4).putInt(data.size).array()); out.write(type.toByteArray()); out.write(data)
        val crc = CRC32().apply { update(type.toByteArray()); update(data) }
        out.write(java.nio.ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
        return out.toByteArray()
    }

    private fun pngHeader(w: Int, h: Int): ByteArray {
        val ihdr = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(0).put(0).put(0).put(0).array()
        return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + chunk("IHDR", ihdr) +
            chunk("IDAT", byteArrayOf(0x78, 0x9c.toByte(), 0x63, 0, 0, 0, 1, 0, 1)) + chunk("IEND", ByteArray(0))
    }

    @Test fun accountPhotoDecoderRefusesBombsAndGarbage() {
        val r = Random(0xA0_0002)
        var n = 0
        repeat(3_000) { i ->
            val bytes = when (i % 4) {
                0 -> pngHeader(r.nextInt(4097, Int.MAX_VALUE), r.nextInt(1, 100)) // declared width bomb
                1 -> pngHeader(r.nextInt(1, 100), r.nextInt(4097, 1 shl 30)) // declared height bomb
                2 -> r.nextBytes(r.nextInt(0, 2048))
                else -> pngHeader(r.nextInt(1, 100), r.nextInt(1, 100)).also { if (it.size > 40) it[r.nextInt(16, it.size)] = r.nextInt().toByte() }
            }
            val img = decodeAccountPhoto(bytes)
            if (i % 4 < 2) assertNull("bomb decoded", img)
            if (img != null) assertTrue(img.width in 1..4096 && img.height in 1..4096)
            n++
        }
        assertNull(decodeAccountPhoto(null)); assertNull(decodeAccountPhoto(ByteArray(0)))
        val ok = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { ok.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertNotNull(decodeAccountPhoto(png))
        assertEquals(3_000, n); report("decodeAccountPhoto.bombs", n)
    }
}

/** Smoke tests of the cloud screens: provider cards render, GitHub warns before any sign-in, blank ids are safe. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h1900dp")
class CloudUiSmokeTest {
    @get:Rule(order = 0) val offline = object : ExternalResource() {
        override fun before() { MainActivity.rpcOverride = { null } }
        override fun after() { MainActivity.rpcOverride = null }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun open(configure: (AppController) -> Unit = {}): Pair<AppController, MutableList<String>> {
        val p = LocalSecureProvider(tmp.newFolder(), SoftKek(), Clock())
        val c = AppController(p, DeviceSecurityCapabilityManager(ctx, p), CoroutineScope(Dispatchers.Default), Prefs(ctx), null, { _, _ -> true },
            transport = AppFakeRpc(), dataDir = tmp.newFolder()).also { it.start(); it.cloud.onedriveClientId = ""; it.cloud.githubClientId = ""; it.cloud.googleClientId = "" }
        configure(c)
        val opened = mutableListOf<String>()
        rule.runOnUiThread {
            rule.activity.setContent { App(c, Platform({}, {}, {})) }
            c.browserRunner = { opened += it }
            c.startFlow(FlowMode.RESTORE); c.go(Screen.CloudRestore)
        }
        rule.mainClock.advanceTimeBy(1_500)
        return c to opened
    }

    @Test fun blankClientIdsRenderDisabledProvidersWithoutCrashing() {
        val (c, opened) = open()
        for (tag in listOf("cloud-google_drive", "cloud-github_gist")) rule.onNodeWithTag(tag).assertExists()
        rule.onNodeWithTag("cloud-microsoft_onedrive").assertDoesNotExist()
        rule.onNodeWithTag("cloud-github_gist").performScrollTo().performClick(); rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText(CS.GH_TITLE).assertDoesNotExist()
        assertTrue(opened.isEmpty()); assertEquals(CloudState.DISCONNECTED, c.cloud.state)
    }

    @Test fun githubShowsTheWarningSheetBeforeAnySignIn() {
        val (c, opened) = open { it.cloud.githubClientId = "Iv1.smoketest01" }
        rule.onNodeWithTag("cloud-github_gist").performScrollTo().performClick(); rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText(CS.GH_TITLE).assertExists()
        rule.onNodeWithTag("cloud-gh-continue").assertExists()
        // Nothing has started: no device code request, no browser, still disconnected.
        assertTrue(opened.isEmpty()); assertNull(c.cloud.deviceCode); assertEquals(CloudState.DISCONNECTED, c.cloud.state)
        rule.onNodeWithText(S.CANCEL).performClick(); rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText(CS.GH_TITLE).assertDoesNotExist()
        assertTrue(opened.isEmpty()); assertEquals(CloudState.DISCONNECTED, c.cloud.state)
    }
}
