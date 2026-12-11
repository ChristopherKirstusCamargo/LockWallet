package com.lockwallet.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

class OAuthTest {
    private fun oauthErr(block: () -> Unit) = (runCatching(block).exceptionOrNull() as OAuthException).error
    private val redirect = "lockwallet://oauth/onedrive"
    private val client = "00000000-1111-2222-3333-444444444444"

    @Test fun pkceIsS256WithFreshValues() {
        val a = PkceSession.create(); val b = PkceSession.create()
        assertEquals(43, a.verifier.length)
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(a.verifier.toByteArray())), a.challenge)
        assertFalse(a.verifier == b.verifier || a.state == b.state)
        assertTrue(a.stateMatches(a.state)); assertFalse(a.stateMatches(b.state)); assertFalse(a.stateMatches(null))
        assertEquals("PkceSession(REDACTED)", a.toString())
    }

    @Test fun unconfiguredClientIdsAreReportedNotFaked() {
        for (id in listOf("", " ", "short", "has space in it", "x".repeat(101))) {
            assertEquals(OAuthError.NOT_CONFIGURED, oauthErr { MicrosoftOAuth(id, redirect) })
            assertEquals(OAuthError.NOT_CONFIGURED, oauthErr { GitHubDeviceFlow(id) })
        }
    }

    @Test fun microsoftAuthorizeUrlAndRedirectValidation() {
        val ms = MicrosoftOAuth(client, redirect)
        val p = PkceSession.create()
        val u = URI(ms.authorizeUrl(p))
        assertEquals("https", u.scheme); assertEquals("login.microsoftonline.com", u.host)
        val q = query(u.rawQuery)
        assertEquals("S256", q["code_challenge_method"]); assertEquals(p.challenge, q["code_challenge"]); assertEquals(p.state, q["state"])
        assertEquals("Files.ReadWrite.AppFolder User.Read", q["scope"]); assertEquals(redirect, q["redirect_uri"])
        assertNull(q["client_secret"]); assertFalse(u.toString().contains(p.verifier))
        assertEquals("abc", ms.codeFromRedirect("$redirect?code=abc&state=${p.state}", p))
        assertEquals(OAuthError.STATE_MISMATCH, oauthErr { ms.codeFromRedirect("$redirect?code=abc&state=forged", p) })
        assertEquals(OAuthError.STATE_MISMATCH, oauthErr { ms.codeFromRedirect("$redirect?code=abc", p) })
        assertEquals(OAuthError.PROTOCOL, oauthErr { ms.codeFromRedirect("lockwallet://oauth/other?code=abc&state=${p.state}", p) })
        assertEquals(OAuthError.PROTOCOL, oauthErr { ms.codeFromRedirect("$redirect?code=a&code=b&state=${p.state}", p) })
        assertEquals(OAuthError.DENIED, oauthErr { ms.codeFromRedirect("$redirect?error=access_denied&state=${p.state}", p) })
    }

    @Test fun microsoftExchangeSendsVerifierWithoutSecret() {
        var reply = Reply.json(200, """{"access_token":"EwB-token","token_type":"Bearer","expires_in":3599}""")
        LocalServer { reply }.use { srv ->
            val ms = MicrosoftOAuth(client, redirect, srv.http(), srv.base + "/common")
            val p = PkceSession.create()
            val t = ms.exchange("code1", p, nowMs = 1_000)
            assertEquals("AccessToken(REDACTED)", t.toString())
            assertEquals(1_000 + 3_599_000L, t.expiresAtMs)
            val form = query(String(srv.seen.single().body))
            assertEquals(p.verifier, form["code_verifier"]); assertEquals("authorization_code", form["grant_type"])
            assertNull(form["client_secret"])
            reply = Reply.json(400, """{"error":"invalid_grant"}"""); assertEquals(OAuthError.DENIED, oauthErr { ms.exchange("c", p) })
            reply = Reply.json(200, "{}"); assertEquals(OAuthError.PROTOCOL, oauthErr { ms.exchange("c", p) })
        }
    }

    @Test fun githubDeviceFlowPollsAndRefusesWiderScopes() {
        val replies = ArrayDeque<Reply>()
        LocalServer { replies.removeFirst() }.use { srv ->
            val gh = GitHubDeviceFlow("Iv1.0123456789abcdef", srv.http(), srv.base)
            replies += Reply.json(200, """{"device_code":"dc","user_code":"WDJB-MJHT","verification_uri":"https://evil.example/login","expires_in":900,"interval":5}""")
            val code = gh.start(nowMs = 0)
            assertEquals("WDJB-MJHT", code.userCode)
            assertEquals("https://github.com/login/device", code.verificationUrl) // server URL ignored
            assertEquals(5_000L, code.intervalMs)
            assertEquals("scope=gist", String(srv.seen.last().body).split('&').first { it.startsWith("scope") })
            assertFalse(String(srv.seen.last().body).contains("client_secret"))
            replies += Reply.json(200, """{"error":"authorization_pending"}""")
            assertTrue(gh.poll(code, 1) is DevicePoll.Pending)
            replies += Reply.json(200, """{"error":"slow_down","interval":10}""")
            assertEquals(10_000L, (gh.poll(code, 2) as DevicePoll.SlowDown).intervalMs)
            replies += Reply.json(200, """{"access_token":"gho_x","scope":"gist,repo","token_type":"bearer"}""")
            assertEquals(OAuthError.PROTOCOL, oauthErr { gh.poll(code, 3) })
            replies += Reply.json(200, """{"access_token":"gho_x","scope":"gist","token_type":"bearer"}""")
            val ok = gh.poll(code, 4) as DevicePoll.Authorized
            assertEquals(4 + GitHubDeviceFlow.IN_APP_TOKEN_LIFETIME_MS, ok.token.expiresAtMs)
            replies += Reply.json(200, """{"error":"access_denied"}""")
            assertEquals(OAuthError.DENIED, oauthErr { gh.poll(code, 5) })
            assertEquals(OAuthError.EXPIRED, oauthErr { gh.poll(code, 900_000) })
            replies += Reply.json(200, """{"device_code":"dc","user_code":"<script>","expires_in":900,"interval":5}""")
            assertEquals(OAuthError.PROTOCOL, oauthErr { gh.start() })
        }
    }

    @Test fun avatarFetcherIsBoundedAndHostRestricted() {
        LocalServer { s -> if (s.path == "/big") Reply(200, ByteArray(SecureHttp.AVATAR_MAX + 1)) else Reply(200, ByteArray(1000)) }.use { srv ->
            val f = AvatarFetcher(srv.http())
            assertEquals(1000, f.fetch(srv.base + "/a.png")!!.size)
            assertNull(f.fetch(srv.base + "/big"))
            assertNull(f.fetch(null))
        }
        assertNull(AvatarFetcher().fetch("http://avatars.githubusercontent.com/u/1"))
        assertNull(AvatarFetcher().fetch("https://evil.example/u/1"))
    }
}
