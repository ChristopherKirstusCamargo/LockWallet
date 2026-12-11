package com.lockwallet.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AdapterTest {
    private val secret = "ya29.SECRET-TOKEN-VALUE"
    private fun token() = AccessToken(secret.toCharArray(), Long.MAX_VALUE)
    private fun err(block: () -> Unit): CloudBackupException {
        val e = runCatching(block).exceptionOrNull()
        assertTrue("expected CloudBackupException, got $e", e is CloudBackupException)
        assertFalse("token leaked", e!!.toString().contains(secret) || (e.message ?: "").contains(secret))
        return e as CloudBackupException
    }
    private fun coordinator(s: CloudBackupStorage) =
        CloudBackupCoordinator(s, RetryPolicy(clock = FakeClock()), LocalRateLimiter(clock = FakeClock()))

    // ---------------------------------------------------------------- Google Drive

    private class DriveFake {
        val files = LinkedHashMap<String, Pair<String, ByteArray>>()
        var n = 0
        var force: Reply? = null
        fun handle(s: Seen): Reply {
            force?.let { return it }
            if (s.headers["authorization"] != "Bearer ya29.SECRET-TOKEN-VALUE") return Reply(401)
            return when {
                s.method == "GET" && s.path == "/drive/v3/about" -> Reply.json(200, """{"user":{"displayName":"Ana","photoLink":"https://lh3.googleusercontent.com/a/x"}}""")
                s.method == "POST" && s.path == "/upload/drive/v3/files" -> {
                    val text = String(s.body, Charsets.ISO_8859_1)
                    val name = Regex(""""name":"([^"]+)"""").find(text)!!.groupValues[1]
                    require(text.contains(""""parents":["appDataFolder"]"""))
                    val start = text.indexOf("application/octet-stream\r\n\r\n") + "application/octet-stream\r\n\r\n".length
                    val end = text.lastIndexOf("\r\n--")
                    val id = "f${++n}"; files[id] = name to s.body.copyOfRange(start, end)
                    Reply.json(200, """{"id":"$id","name":"$name","size":"${end - start}"}""")
                }
                s.method == "GET" && s.path == "/drive/v3/files" -> {
                    require(s.query!!.contains("spaces=appDataFolder"))
                    Reply.json(200, """{"files":[${(files.entries.map { """{"id":"${it.key}","name":"${it.value.first}","size":"${it.value.second.size}"}""" } + """{"id":"other","name":"notes.txt","size":"3"}""").joinToString(",")}]}""")
                }
                s.method == "GET" && s.path.startsWith("/drive/v3/files/") -> files[s.path.substringAfterLast('/')]?.let { Reply(200, it.second) } ?: Reply(404)
                s.method == "DELETE" -> if (files.remove(s.path.substringAfterLast('/')) != null) Reply(204) else Reply(404)
                else -> Reply(400)
            }
        }
    }

    @Test fun driveRoundTripListDeleteAndPreservesPreviousBackup() {
        val fake = DriveFake()
        LocalServer(fake::handle).use { srv ->
            val drive = GoogleDriveBackupStorage(srv.http(), srv.base)
            val acct = drive.account(token())
            assertEquals("Ana", acct.displayName); assertEquals("https://lh3.googleusercontent.com/a/x", acct.avatarUrl)
            val c = coordinator(drive)
            val first = c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 1))) { true }
            assertEquals(CloudUploadState.VERIFIED, first.state)
            assertArrayEquals(lwrpV2(fill = 1), fake.files.values.single().second)
            // A failed verification leaves only the earlier object.
            assertEquals(CloudUploadState.FAILED, c.uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 2))) { false }.state)
            assertEquals(listOf(first.backup!!.remoteId), drive.list(token()).map { it.remoteId })
            // Metadata carries only the random name and the parent folder.
            val upload = srv.seen.first { it.method == "POST" }
            val meta = String(upload.body, Charsets.ISO_8859_1).substringAfter("charset=UTF-8\r\n\r\n").substringBefore("\r\n")
            assertTrue(meta, Regex("""^\{"name":"lwb-[0-9a-f]{32}\.bin","parents":\["appDataFolder"]}$""").matches(meta))
            drive.delete(token(), first.backup!!)
            assertTrue(drive.list(token()).isEmpty())
            assertEquals(CloudBackupError.NOT_FOUND, err { drive.download(token(), first.backup!!) }.error)
        }
    }

    @Test fun driveStatusMappingAndBounds() {
        val fake = DriveFake()
        LocalServer(fake::handle).use { srv ->
            val drive = GoogleDriveBackupStorage(srv.http(), srv.base)
            val rb = RemoteBackup(CloudProviderId.GOOGLE_DRIVE, "f1", BackupObjectName.random(), 126, null)
            assertEquals(CloudBackupError.UNAUTHORIZED, err { drive.list(AccessToken("wrong".toCharArray(), Long.MAX_VALUE)) }.error)
            val cases = listOf(
                Reply(403) to CloudBackupError.FORBIDDEN,
                Reply.json(403, """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}""") to CloudBackupError.QUOTA_EXCEEDED,
                Reply.json(403, """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}""") to CloudBackupError.RATE_LIMITED,
                Reply(404) to CloudBackupError.NOT_FOUND,
                Reply(429, headers = mapOf("Retry-After" to "1")) to CloudBackupError.RATE_LIMITED,
                Reply(500) to CloudBackupError.SERVER, Reply(503) to CloudBackupError.SERVER,
                Reply(507) to CloudBackupError.QUOTA_EXCEEDED,
                Reply(200, ByteArray(175)) to CloudBackupError.TOO_LARGE,
                Reply(200, ByteArray(1_000_000)) to CloudBackupError.TOO_LARGE,
                Reply(200, ByteArray(126)) to CloudBackupError.INVALID_PACKAGE,
            )
            for ((reply, expected) in cases) { fake.force = reply; assertEquals("$expected", expected, err { drive.download(token(), rb) }.error) }
            fake.force = Reply.json(200, """{"files":[{"id":"x",""")
            assertEquals(CloudBackupError.PROTOCOL, err { drive.list(token()) }.error)
            fake.force = Reply.json(200, """{"files":[{"id":"../../evil","name":"${BackupObjectName.random()}","size":"126"}]}""")
            assertEquals(CloudBackupError.PROTOCOL, err { drive.list(token()) }.error)
        }
    }

    @Test fun productionPoliciesRefuseCleartextAndForeignHostsBeforeConnecting() {
        val p = OriginPolicy.https(CloudProviders.GOOGLE_DRIVE.apiHosts)
        p.check("https://www.googleapis.com/drive/v3/files")
        for (bad in listOf("http://www.googleapis.com/x", "https://evil.example/x", "https://www.googleapis.com.evil.example/x",
            "https://user@www.googleapis.com/x", "https://www.googleapis.com:8443/x", "ftp://www.googleapis.com/x", "not a url")) {
            assertEquals(bad, CloudBackupError.PROTOCOL, err { p.check(bad) }.error)
        }
        val http = SecureHttp(p)
        assertEquals(CloudBackupError.PROTOCOL, err { http.execute("GET", "http://127.0.0.1:1/x", token(), maxBody = 10) }.error)
        val od = OriginPolicy.https(emptySet(), OneDriveBackupStorage.DOWNLOAD_HOST_SUFFIXES)
        od.check("https://public.bn.files.1drv.com/y")
        od.check("https://contoso-my.sharepoint.com/y")
        assertEquals(CloudBackupError.PROTOCOL, err { od.check("https://sharepoint.com.evil.example/y") }.error)
        assertEquals(CloudBackupError.PROTOCOL, err { od.check("https://.sharepoint.com/y") }.error)
        assertEquals(CloudBackupError.UNAUTHORIZED, err {
            SecureHttp(p).execute("GET", "https://www.googleapis.com/x", AccessToken("t0k".toCharArray(), 1), maxBody = 10)
        }.error)
    }

    // ---------------------------------------------------------------- OneDrive

    @Test fun oneDriveRoundTripRedirectWithoutTokenAndConflictFail() {
        val files = LinkedHashMap<String, Pair<String, ByteArray>>()
        var n = 0
        LocalServer { s ->
            if (s.path.startsWith("/dl/")) {
                if (s.headers.containsKey("authorization")) Reply(400) else Reply(200, files[s.path.removePrefix("/dl/")]!!.second)
            } else if (s.headers["authorization"] != "Bearer $secret") Reply(401)
            else when {
                s.method == "GET" && s.path == "/v1.0/me" -> Reply.json(200, """{"displayName":"Bia","userPrincipalName":"b@x"}""")
                s.method == "GET" && s.path == "/v1.0/me/photo/\$value" -> Reply(200, ByteArray(300 * 1024))
                s.method == "PUT" -> {
                    assertTrue(s.query!!.contains("conflictBehavior=fail"))
                    val name = s.path.substringAfter("approot:/").substringBefore(":")
                    if (files.values.any { it.first == name }) Reply(409) else {
                        val id = "D4!${++n}"; files[id] = name to s.body
                        Reply.json(201, """{"id":"$id","name":"$name","size":${s.body.size},"createdDateTime":"2026-12-11T15:00:0${n}Z"}""")
                    }
                }
                s.method == "GET" && s.path.endsWith("/children") ->
                    Reply.json(200, """{"value":[${files.entries.joinToString(",") { """{"id":"${it.key}","name":"${it.value.first}","size":${it.value.second.size}}""" }}]}""")
                s.method == "GET" && s.path.endsWith("/content") -> Reply(302, headers = mapOf("Location" to "http://127.0.0.1:${0}/dl/"))
                s.method == "DELETE" -> if (files.remove(java.net.URLDecoder.decode(s.path.substringAfterLast('/'), "UTF-8")) != null) Reply(204) else Reply(404)
                else -> Reply(400)
            }
        }.use { srv ->
            // The redirect target is the same loopback server under /dl/<id>.
            val od = object : CloudBackupStorage by OneDriveBackupStorage(srv.http(), srv.http(), srv.base + "/v1.0") {}
            val real = OneDriveBackupStorage(srv.http(), srv.http(), srv.base + "/v1.0")
            val acct = real.account(token())
            assertEquals("Bia", acct.displayName)
            assertNull("photo above 256 KiB is dropped", acct.avatarBytes())
            val created = real.create(token(), BackupObjectName.random(), EncryptedBackupBlob.of(lwrpV2(fill = 5)))
            assertEquals(CloudBackupError.PROTOCOL, err { real.create(token(), created.name, EncryptedBackupBlob.of(lwrpV2())) }.error)
            assertEquals(1, od.list(token()).size)
            real.delete(token(), created)
            assertTrue(real.list(token()).isEmpty())
        }
    }

    @Test fun oneDriveDownloadFollowsOnlyAllowedRedirectAndDropsToken() {
        var target = ""
        val body = lwrpV2(fill = 9)
        LocalServer { s ->
            when {
                s.path == "/v1.0/me/drive/items/I1/content" -> Reply(302, headers = mapOf("Location" to target))
                s.path == "/dl" -> if (s.headers.containsKey("authorization")) Reply(400) else Reply(200, body)
                else -> Reply(404)
            }
        }.use { srv ->
            val rb = RemoteBackup(CloudProviderId.MICROSOFT_ONEDRIVE, "I1", BackupObjectName.random(), 126, null)
            target = srv.base + "/dl"
            assertArrayEquals(body, OneDriveBackupStorage(srv.http(), srv.http(), srv.base + "/v1.0").download(token(), rb).bytes())
            // Production download policy would refuse anything but OneDrive/SharePoint HTTPS hosts.
            val strict = OneDriveBackupStorage(srv.http(), SecureHttp(OriginPolicy.https(emptySet(), OneDriveBackupStorage.DOWNLOAD_HOST_SUFFIXES)), srv.base + "/v1.0")
            assertEquals(CloudBackupError.PROTOCOL, err { strict.download(token(), rb) }.error)
        }
    }

    // ---------------------------------------------------------------- GitHub Gist

    @Test fun gistRoundTripIsSecretNeutralAndStrictlyDecoded() {
        val gists = LinkedHashMap<String, Pair<String, String>>()
        var n = 0
        var tamper: ((String) -> String)? = null
        LocalServer { s ->
            if (s.headers["authorization"] != "Bearer $secret") Reply(401)
            else when {
                s.method == "GET" && s.path == "/user" -> Reply.json(200, """{"login":"octo","name":"Octo Cat","avatar_url":"https://avatars.githubusercontent.com/u/1"}""")
                s.method == "POST" && s.path == "/gists" -> {
                    val j = String(s.body)
                    assertTrue(j.contains(""""public":false""")); assertTrue(j.contains(""""description":"""""))
                    val file = Regex(""""(lwb-[0-9a-f]{32}\.b64)"""").find(j)!!.groupValues[1]
                    val content = Regex(""""content":"([^"]+)"""").find(j)!!.groupValues[1]
                    val id = "g${++n}"; gists[id] = file to content
                    Reply.json(201, """{"id":"$id","public":false,"files":{"$file":{"size":${content.length}}}}""")
                }
                s.method == "GET" && s.path == "/gists" -> Reply.json(200, "[" + gists.entries.joinToString(",") {
                    """{"id":"${it.key}","public":false,"files":{"${it.value.first}":{"size":${it.value.second.length}}}}"""
                } + """,{"id":"pub","public":true,"files":{"lwb-${"a".repeat(32)}.b64":{"size":10}}}]""")
                s.method == "GET" && s.path.startsWith("/gists/") -> gists[s.path.substringAfterLast('/')]?.let { (f, c) ->
                    Reply.json(200, """{"id":"x","public":false,"files":{"$f":{"truncated":false,"content":"${tamper?.invoke(c) ?: c}"}}}""")
                } ?: Reply(404)
                s.method == "DELETE" -> if (gists.remove(s.path.substringAfterLast('/')) != null) Reply(204) else Reply(404)
                else -> Reply(400)
            }
        }.use { srv ->
            val gh = GitHubGistBackupStorage(srv.http(), srv.base)
            assertEquals("Octo Cat (@octo)", gh.account(token()).displayName)
            val r = coordinator(gh).uploadAndVerify(token(), EncryptedBackupBlob.of(lwrpV2(fill = 3))) { true }
            assertEquals(CloudUploadState.VERIFIED, r.state)
            assertEquals(listOf(r.backup!!.remoteId), gh.list(token()).map { it.remoteId }) // public gist ignored
            tamper = { it.dropLast(4) + "AAA=" } // still base64 but not the uploaded bytes / not canonical
            assertTrue(runCatching { gh.download(token(), r.backup!!) }.exceptionOrNull() is CloudBackupException)
            tamper = { "$it\\n" }
            assertEquals(CloudBackupError.INVALID_PACKAGE, err { gh.download(token(), r.backup!!) }.error)
            tamper = { Base64.getEncoder().encodeToString(ByteArray(175)) }
            assertEquals(CloudBackupError.INVALID_PACKAGE, err { gh.download(token(), r.backup!!) }.error)
            tamper = null
            gh.delete(token(), r.backup!!)
            assertEquals(CloudBackupError.NOT_FOUND, err { gh.delete(token(), r.backup!!) }.error)
        }
        assertEquals(232, Base64.getEncoder().encodeToString(ByteArray(174)).length)
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { GitHubGistBackupStorage.decodeStrict("QUJD\r\n") }.error)
        assertEquals(CloudBackupError.INVALID_PACKAGE, err { GitHubGistBackupStorage.decodeStrict("QUJD-_==") }.error)
    }

    @Test fun gistRateLimitAndServerErrors() {
        var reply = Reply(403, headers = mapOf("X-RateLimit-Remaining" to "0"))
        LocalServer { reply }.use { srv ->
            val gh = GitHubGistBackupStorage(srv.http(), srv.base)
            assertEquals(CloudBackupError.RATE_LIMITED, err { gh.list(token()) }.error)
            reply = Reply(403); assertEquals(CloudBackupError.FORBIDDEN, err { gh.list(token()) }.error)
            reply = Reply(502); assertEquals(CloudBackupError.SERVER, err { gh.list(token()) }.error)
            reply = Reply.json(200, "{not json"); assertEquals(CloudBackupError.PROTOCOL, err { gh.list(token()) }.error)
        }
    }
}
