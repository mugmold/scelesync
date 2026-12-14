package app.scelesync.data

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceleClientTest {
    @Test
    fun sendsTheMoodleTokenOnlyToTheSceleFileService() = runBlocking {
        val image = byteArrayOf(1, 2, 3)
        val requests = mutableListOf<String>()
        val client = SceleClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()

            val payload = if (request.url.encodedPath.startsWith("/webservice/")) {
                """{"errorcode":"requireloginerror"}""".toResponseBody("application/json".toMediaType())
            } else {
                image.toResponseBody("image/png".toMediaType())
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(payload).build()
        })

        val file = "$SCELE_URL/pluginfile.php/5/intro/figure.png"
        val external = "https://example.com/figure.png?token=public-link"
        assertArrayEquals(image, client.previewImage("session-token", file)?.bytes)
        assertArrayEquals(image, client.previewImage("session-token", external)?.bytes)
        assertNull(client.previewImage("session-token", "file:///data/figure.png"))
        assertEquals(
            listOf("$SCELE_URL/webservice/pluginfile.php/5/intro/figure.png?token=session-token", file, external),
            requests,
        )
    }

    @Test
    fun signsInAndReadsProfileUsingMoodleForms() = runBlocking {
        val client = client { path, form ->
            when (path) {
                "/login/token.php" -> {
                    assertEquals(
                        mapOf("username" to "student", "password" to "p&+ x", "service" to "moodle_mobile_app"),
                        form,
                    )
                    """{"token":"test-token"}"""
                }
                "/webservice/rest/server.php" -> {
                    assertEquals(
                        mapOf(
                            "wstoken" to "test-token",
                            "wsfunction" to "core_webservice_get_site_info",
                            "moodlewsrestformat" to "json",
                            "moodlewssettingfilter" to "true",
                            "moodlewssettingfileurl" to "true",
                        ),
                        form,
                    )
                    """{"userid":42,"fullname":"Test Student"}"""
                }
                else -> error("Unexpected path")
            }
        }

        val token = client.signIn("student", "p&+ x")
        assertEquals(Account(42, "Test Student"), client.account(token))
    }

    @Test
    fun batchesVisibleCoursesAndUsesTheModuleIdForTheBrowserLink() = runBlocking {
        val functions = mutableListOf<String?>()
        val client = client { _, form ->
            functions.add(form["wsfunction"])
            when (form["wsfunction"]) {
                "core_enrol_get_users_courses" -> {
                    assertEquals("42", form["userid"])
                    """[{"id":10,"fullname":"Basis Data"},{"id":12,"hidden":1},{"id":14,"shortname":"PBP"}]"""
                }
                "mod_assign_get_assignments" -> {
                    assertEquals(
                        mapOf("courseids[0]" to "10", "courseids[1]" to "14"),
                        form.filterKeys { it.startsWith("courseids") },
                    )
                    """{
                        "courses": [
                            {"id":10,"assignments":[{"id":1,"cmid":100,"name":"Lama","duedate":0,"timemodified":100}]},
                            {"id":14,"assignments":[{"id":2,"cmid":200,"name":"Baru","duedate":1000,"timemodified":200,
                                "introattachments":[{"filename":"Latihan.pdf"}]}]}
                        ],
                        "warnings": [{"item":"course","itemid":15}]
                    }"""
                }
                else -> error("Unexpected function")
            }
        }

        val courses = client.courses("test-token", 42)
        val feed = client.assignments("test-token", courses)
        assertEquals(listOf("core_enrol_get_users_courses", "mod_assign_get_assignments"), functions)
        assertEquals(listOf(1L, 2L), feed.items.map(Assignment::id))
        assertEquals(listOf("Basis Data", "PBP"), feed.items.map { it.course.title })
        assertEquals(Instant.ofEpochSecond(1000), feed.items.last().dueAt)
        assertEquals(listOf(AssignmentAttachment("Latihan.pdf", null)), feed.items.last().attachments)
        assertEquals("$SCELE_URL/mod/assign/view.php?id=200", feed.items.last().webUrl)
        assertNull(feed.items.first().dueAt)
        assertTrue(feed.isPartial)
    }

    @Test
    fun emptyEnrollmentDoesNotRequestAllAssignments() = runBlocking {
        val client = client { _, form ->
            assertEquals("core_enrol_get_users_courses", form["wsfunction"])
            "[]"
        }
        val feed = client.assignments("test-token", client.courses("test-token", 42))
        assertTrue(feed.items.isEmpty())
        assertFalse(feed.isPartial)
    }

    @Test
    fun inaccessibleModulesDoNotMakeAnOtherwiseVerifiedCoursePartial() = runBlocking {
        val client = client { _, _ ->
            """{"courses":[{"id":9,"assignments":[]}],"warnings":[{"item":"module","itemid":99}]}"""
        }
        val feed = client.assignments("test-token", listOf(Course(9, "Basis Data", "BD")))
        assertEquals(setOf(9L), feed.verifiedCourseIds)
        assertEquals(setOf(99L), feed.inaccessibleModuleIds)
        assertFalse(feed.isPartial)
    }

    @Test
    fun requestsOnlyTheSpecifiedSiteNewsPageAndKeepsPostContent() = runBlocking {
        val requestedPages = mutableListOf<String?>()
        val fullPage = (2..21).joinToString(separator = ",") { id ->
            """{"id":${id + 100},"discussion":$id,"name":"News $id","created":$id,"message":"<p>Details</p>"}"""
        }
        val client = client { _, form ->
            when (form["wsfunction"]) {
                "mod_forum_get_forums_by_courses" -> {
                    assertEquals("1", form["courseids[0]"])
                    """[{"id":10,"type":"general"},{"id":42,"type":"news","numdiscussions":21}]"""
                }
                "mod_forum_get_forum_discussions" -> {
                    assertEquals("42", form["forumid"])
                    assertEquals("20", form["perpage"])
                    assertEquals("3", form["sortorder"])
                    requestedPages.add(form["page"])
                    when (form["page"]) {
                        "0" -> """{"discussions":[$fullPage],"warnings":[]}"""
                        "1" -> """{"discussions":[{"id":199,"discussion":1,"name":"Oldest","created":1,
                            "message":"<p>Read the announcement.</p>"}],"warnings":[]}"""
                        else -> error("Unexpected announcement page")
                    }
                }
                else -> error("Unexpected function")
            }
        }

        val forum = requireNotNull(client.siteNewsForum("test-token"))
        val first = client.announcementPage("test-token", forum, 0)
        assertEquals(listOf("0"), requestedPages)
        assertEquals(20, first.items.size)
        assertEquals(21, forum.total)
        val initial = AnnouncementArchive().refresh(forum, first)
        val older = client.announcementPage("test-token", forum, requireNotNull(initial.nextPage))
        val loaded = initial.append(older)
        assertEquals(listOf("0", "1"), requestedPages)
        assertEquals(21, loaded.items.size)
        assertNull(loaded.nextPage)
        assertEquals("<p>Read the announcement.</p>", loaded.items.last().contentHtml)
        assertEquals("$SCELE_URL/mod/forum/discuss.php?d=1", loaded.items.last().webUrl)
    }

    @Test
    fun keepsOlderPagesOnlyInMemoryAndDiscardsThemWhenTheFirstPageChanges() {
        val forum = SiteNewsForum(42, 65)
        val older = Announcement(1, "Saved", null, "", emptyList())
        val latest = Announcement(2, "Latest", null, "", emptyList())
        val first = AnnouncementPage(listOf(latest), emptySet(), partial = false, hasMore = true)
        val second = AnnouncementPage(listOf(older), emptySet(), partial = false, hasMore = true)
        val saved = AnnouncementArchive().refresh(forum, first).append(second)

        val unchanged = saved.refresh(forum, first)
        assertEquals(listOf(latest, older), unchanged.items)
        assertEquals(2, unchanged.nextPage)
        assertEquals(listOf(latest), unchanged.firstPageOnly().items)
        assertEquals(1, unchanged.firstPageOnly().nextPage)

        val revised = latest.copy(id = 3)
        val moved = saved.refresh(forum.copy(total = 66), first.copy(items = listOf(revised)))
        assertEquals(listOf(revised), moved.items)
        assertEquals(1, moved.nextPage)
    }

    @Test
    fun distinguishesExpiredSessionsFromMoodleAccessErrors() = runBlocking {
        val expired = client { _, _ -> """{"exception":"moodle_exception","errorcode":"invalidtoken"}""" }
        val denied = client { _, _ -> """{"exception":"moodle_exception","errorcode":"accessexception"}""" }

        assertEquals(SceleFailure.SESSION_EXPIRED, failureFrom { expired.account("expired") })
        assertEquals(SceleFailure.ACCESS_DENIED, failureFrom { denied.courses("valid", 42) })
    }

    @Test
    fun identifiesRejectedCredentialsFromMoodleLogin() = runBlocking {
        val client = client { _, _ -> """{"error":"Invalid login","errorcode":"invalidlogin"}""" }

        assertEquals(SceleFailure.CREDENTIALS, failureFrom { client.signIn("student", "wrong-password") })
    }

    @Test
    fun tooManyRequestsBlocksOtherEndpointsUntilRetryAfter() = runBlocking {
        verifyCooldown(429, "35", 35, SceleFailure.RATE_LIMITED)
    }

    @Test
    fun serviceUnavailableHonorsRetryAfterHttpDate() = runBlocking {
        verifyCooldown(503, "Mon, 14 Dec 2026 04:00:45 GMT", 45, SceleFailure.SERVICE_BUSY)
    }

    @Test
    fun rateLimitWithoutRetryAfterUsesLocalCooldown() = runBlocking {
        verifyCooldown(429, null, 60, SceleFailure.RATE_LIMITED)
    }

    @Test
    fun differentiatesDnsFailuresFromTimeouts() = runBlocking {
        val dns = SceleClient(OkHttpClient.Builder().addInterceptor { throw UnknownHostException() })
        val timeout = SceleClient(OkHttpClient.Builder().addInterceptor { throw SocketTimeoutException() })
        assertEquals(SceleFailure.DNS, failureFrom { dns.courses("test-token", 42) })
        assertEquals(SceleFailure.TIMEOUT, failureFrom { timeout.courses("test-token", 42) })
    }

    @Test
    fun moodleDirectoryFailureInAnHttp200StopsFurtherRequestsDuringCooldown() = runBlocking {
        var requests = 0
        val client = client { _, _ ->
            requests++
            """{"exception":"moodle_exception","errorcode":"auth_ldap_noconnect_all"}"""
        }
        assertEquals(SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE, failureFrom { client.courses("test-token", 42) })
        assertEquals(SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE, failureFrom { client.siteNewsForum("test-token") })
        assertEquals(1, requests)
    }

    private suspend fun verifyCooldown(
        status: Int,
        retryAfter: String?,
        waitSeconds: Long,
        failure: SceleFailure,
    ) {
        val start = Instant.parse("2026-12-14T04:00:00Z")
        var time = start
        var requests = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val first = ++requests == 1
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(if (first) status else 200)
                .message(if (first) "Retry later" else "OK")
                .body((if (first) "" else "[]").toResponseBody())
                .apply { if (first && retryAfter != null) header("Retry-After", retryAfter) }
                .build()
        }
        val client = SceleClient(http, now = { time })

        assertEquals(failure, failureFrom { client.courses("test-token", 42) })
        time = start.plusSeconds(waitSeconds - 1)
        assertEquals(failure, failureFrom { client.siteNewsForum("test-token") })
        assertEquals(1, requests)

        time = start.plusSeconds(waitSeconds)
        assertNull(client.siteNewsForum("test-token"))
        assertEquals(2, requests)
    }

    private suspend fun failureFrom(action: suspend () -> Any?): SceleFailure {
        try {
            action()
        } catch (exception: SceleException) {
            return exception.failure
        }
        error("Expected SCELE to return an error")
    }

    private fun client(reply: (String, Map<String, String>) -> String): SceleClient {
        val interceptor = Interceptor { chain ->
            val request = chain.request()
            assertEquals("https", request.url.scheme)
            assertEquals(SCELE_URL.toHttpUrl().host, request.url.host)
            assertNull(request.url.query)
            assertEquals("POST", request.method)
            val body = request.body as FormBody
            val values = (0 until body.size).associate { body.name(it) to body.value(it) }
            val content = reply(request.url.encodedPath, values)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(content.toResponseBody("application/json".toMediaType()))
                .build()
        }
        return SceleClient(OkHttpClient.Builder().addInterceptor(interceptor))
    }
}
