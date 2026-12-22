package app.scelesync.data

import app.scelesync.updates.refreshBackgroundDashboardLists

import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SceleClientTest {
    @get:Rule
    val files = TemporaryFolder()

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
        assertArrayEquals(image, (client.previewImage("session-token", file) as PreviewImageResult.Loaded).image.bytes)
        assertArrayEquals(image, (client.previewImage("session-token", external) as PreviewImageResult.Loaded).image.bytes)
        assertEquals(PreviewImageResult.Missing, client.previewImage("session-token", "file:///data/figure.png"))
        assertEquals(
            listOf("$SCELE_URL/webservice/pluginfile.php/5/intro/figure.png?token=session-token", file, external),
            requests,
        )
    }

    @Test
    fun aSlowImageDoesNotBlockAnApiRequest() = runBlocking {
        val urls = listOf("https://example.com/slow.png", "$SCELE_URL/pluginfile.php/5/intro/slow.png")
        for (url in urls) {
            val imageStarted = CompletableDeferred<Unit>()
            val releaseImage = CountDownLatch(1)
            val client = SceleClient(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val body = if (request.method == "GET") {
                    imageStarted.complete(Unit)
                    check(releaseImage.await(10, TimeUnit.SECONDS))
                    byteArrayOf(1).toResponseBody("image/png".toMediaType())
                } else {
                    "[]".toResponseBody("application/json".toMediaType())
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(body).build()
            })
            val image = async { client.previewImage("test-token", url) }
            try {
                withTimeout(3_000) {
                    imageStarted.await()
                    assertTrue(client.courses("test-token", 42).isEmpty())
                    assertFalse(image.isCompleted)
                }
            } finally {
                releaseImage.countDown()
            }
            assertTrue(image.await() is PreviewImageResult.Loaded)
        }
    }

    @Test
    fun temporaryImageFailureCanUseCacheButADeletedImageCannot() = runBlocking {
        val client = SceleClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val status = if (request.url.encodedPath == "/slow.png") 502 else 404
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("Image unavailable").body("".toResponseBody()).build()
        })

        assertEquals(PreviewImageResult.Unavailable, client.previewImage("token", "https://example.com/slow.png"))
        assertEquals(PreviewImageResult.Missing, client.previewImage("token", "https://example.com/deleted.png"))
    }

    @Test
    fun anExternalImageHostCannotRateLimitTheSceleApiAfterARedirect() = runBlocking {
        val client = redirectedPreviewClient("https://example.com/figure.png", 429)

        assertEquals(PreviewImageResult.Unavailable, client.previewImage("test-token", "$SCELE_URL/figure.png"))
        assertTrue(client.courses("test-token", 42).isEmpty())
    }

    @Test
    fun aRedirectedImageStillHonorsCooldownWhenTheFinalResponseIsFromScele() = runBlocking {
        val client = redirectedPreviewClient("$SCELE_URL/figure.png", 503)

        assertEquals(PreviewImageResult.Unavailable, client.previewImage("test-token", "https://example.com/figure.png"))
        assertEquals(SceleFailure.SERVICE_BUSY, failureFrom { client.courses("test-token", 42) })
    }

    private fun redirectedPreviewClient(finalImageUrl: String, status: Int): SceleClient =
        SceleClient(OkHttpClient.Builder().addInterceptor { chain ->
            val original = chain.request()
            val imageRequest = original.method == "GET"
            val finalRequest = if (imageRequest) original.newBuilder().url(finalImageUrl).build() else original
            Response.Builder().request(finalRequest).protocol(Protocol.HTTP_1_1)
                .code(if (imageRequest) status else 200)
                .message(if (imageRequest) "Retry later" else "OK")
                .body((if (imageRequest) "" else "[]").toResponseBody())
                .apply { if (imageRequest) header("Retry-After", "60") }
                .build()
        })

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
        val reopened = loaded.firstPageOnly()
        assertEquals(20, reopened.items.size)
        assertEquals(1, reopened.nextPage)
        assertEquals("<p>Read the announcement.</p>", loaded.items.last().contentHtml)
        assertEquals("$SCELE_URL/mod/forum/discuss.php?d=1", loaded.items.last().webUrl)
    }

    @Test
    fun keepsOlderPagesUntilTheFirstPageOrderChanges() {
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

        val edited = latest.copy(contentHtml = "<p>Edited</p>")
        val refreshed = saved.refresh(forum.copy(total = 66), first.copy(items = listOf(edited)))
        assertEquals(listOf(edited, older), refreshed.items)
        assertEquals(2, refreshed.nextPage)

        val revised = latest.copy(id = 3)
        val moved = saved.refresh(forum.copy(total = 66), first.copy(items = listOf(revised)))
        assertEquals(listOf(revised), moved.items)
        assertEquals(1, moved.nextPage)
    }

    @Test
    fun incompleteAnnouncementRefreshKeepsCachedRowsAndRemovesExplicitlyInaccessiblePosts() {
        val forum = SiteNewsForum(42, 65)
        val latest = Announcement(3, "Latest", null, "", emptyList())
        val removed = Announcement(2, "Private", null, "", emptyList())
        val older = Announcement(1, "Saved", null, "", emptyList())
        val first = AnnouncementPage(listOf(latest, removed), emptySet(), partial = false, hasMore = true)
        val second = AnnouncementPage(listOf(older), emptySet(), partial = false, hasMore = true)
        val saved = AnnouncementArchive().refresh(forum, first).append(second)

        val incomplete = AnnouncementPage(emptyList(), setOf(removed.id), partial = true, hasMore = false)
        val refreshed = saved.refresh(forum, incomplete)

        assertEquals(listOf(latest, older), refreshed.items)
        assertEquals(listOf(latest), refreshed.firstPageOnly().items)
        assertEquals(2, refreshed.nextPage)
        assertTrue(refreshed.firstPagePartial)

        val recovered = refreshed.refresh(forum, first.copy(items = listOf(latest)))
        assertEquals(listOf(latest, older), recovered.items)
        assertFalse(recovered.firstPagePartial)
    }

    @Test
    fun anIncompleteOlderAnnouncementPageKeepsItsCursorUntilTheRetrySucceeds() {
        val forum = SiteNewsForum(42, 3)
        val latest = Announcement(3, "Latest", null, "", emptyList())
        val older = Announcement(2, "Older", null, "", emptyList())
        val first = AnnouncementPage(listOf(latest), emptySet(), partial = false, hasMore = true)
        val archive = AnnouncementArchive().refresh(forum, first)

        val incomplete = AnnouncementPage(listOf(older), emptySet(), partial = true, hasMore = false)
        val waiting = archive.append(incomplete)
        assertEquals(listOf(latest), waiting.items)
        assertEquals(1, waiting.nextPage)
        assertTrue(waiting.partial)

        val recovered = waiting.append(incomplete.copy(partial = false))
        assertEquals(listOf(latest, older), recovered.items)
        assertNull(recovered.nextPage)
        assertFalse(recovered.partial)
    }

    @Test
    fun aRepeatedAnnouncementPageCanBeRetriedWithoutReopeningTheApp() {
        val forum = SiteNewsForum(42, 2)
        val latest = Announcement(2, "Latest", null, "", emptyList())
        val older = Announcement(1, "Older", null, "", emptyList())
        val first = AnnouncementPage(listOf(latest), emptySet(), partial = false, hasMore = true)
        val archive = AnnouncementArchive().refresh(forum, first)

        val repeated = archive.append(first.copy(hasMore = false))
        assertEquals(listOf(latest), repeated.items)
        assertEquals(1, repeated.nextPage)
        assertTrue(repeated.partial)

        val recovered = repeated.refresh(forum, first).append(first.copy(items = listOf(older), hasMore = false))
        assertEquals(listOf(latest, older), recovered.items)
        assertNull(recovered.nextPage)
        assertFalse(recovered.partial)
    }

    @Test
    fun repeatingTheSecondAnnouncementPageDoesNotSkipTheThirdPage() {
        val forum = SiteNewsForum(42, 4)
        fun item(id: Long) = Announcement(id, "Announcement $id", null, "", emptyList())
        val first = AnnouncementPage(listOf(item(4)), emptySet(), partial = false, hasMore = true)
        val second = first.copy(items = listOf(item(3), item(2)))
        val archive = AnnouncementArchive().refresh(forum, first).append(second)

        val repeated = archive.append(second.copy(items = second.items.reversed(), hasMore = false))
        assertEquals(archive.items, repeated.items)
        assertEquals(2, repeated.nextPage)
        assertTrue(repeated.partial)

        val overlapping = second.copy(items = listOf(item(2), item(1)), hasMore = false)
        val complete = repeated.append(overlapping)
        assertEquals(listOf(4L, 3L, 2L, 1L), complete.items.map(Announcement::id))
        assertNull(complete.nextPage)
        assertFalse(complete.partial)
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
        var requests = 0
        val client = client { _, _ ->
            requests++
            """{"error":"Invalid login","errorcode":"invalidlogin"}"""
        }

        assertEquals(SceleFailure.CREDENTIALS, failureFrom { client.signIn("student", "wrong-password") })
        assertEquals(1, requests)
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
    fun cancellingARequestUnblocksTheNextMoodleCallWithoutRetryingTheCancelledCall() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Boolean>()
        val requests = AtomicInteger()
        val client = SceleClient(OkHttpClient.Builder().addInterceptor { chain ->
            if (requests.incrementAndGet() == 1) {
                started.complete(Unit)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(10)
                cancelled.complete(chain.call().isCanceled())
                throw SocketException("Stopped request")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("[]".toResponseBody()).build()
        })

        val first = async { client.courses("test-token", 42) }
        withTimeout(2_000) {
            started.await()
            first.cancelAndJoin()
            assertTrue(cancelled.await())
            assertNull(client.siteNewsForum("test-token"))
        }
        assertEquals(2, requests.get())
    }

    @Test
    fun retriesLoginOnceWhenTheConnectionDrops() = runBlocking {
        var requests = 0
        val client = SceleClient(OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("/login/token.php", chain.request().url.encodedPath)
            if (++requests == 1) throw SocketException("connection reset")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"token":"test-token"}""".toResponseBody()).build()
        })
        assertEquals("test-token", client.signIn("student", "password"))
        assertEquals(2, requests)
    }

    @Test
    fun retriesHtmlResponsesWithHttp200ExactlyOnce() = runBlocking {
        var requests = 0
        val client = client { _, _ ->
            if (++requests == 2) """{"token":"test-token"}""" else "<html><body>Temporary gateway error</body></html>"
        }

        assertEquals("test-token", client.signIn("student", "password"))
        assertEquals(2, requests)
        assertEquals(SceleFailure.SERVICE, failureFrom { client.signIn("student", "password") })
        assertEquals(4, requests)
    }

    @Test
    fun retriesGatewayErrorsOnceThenPausesAllEndpointsForFiveMinutes() = runBlocking {
        val start = Instant.parse("2026-12-17T09:00:00Z")
        var time = start
        var requests = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val status = when (++requests) {
                1, 3, 4 -> 502
                else -> 200
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status)
                .message("Test response").body("[]".toResponseBody()).build()
        }
        val client = SceleClient(http, now = { time })

        assertTrue(client.courses("test-token", 42).isEmpty())
        assertEquals(2, requests)
        assertEquals(SceleFailure.SERVICE_BUSY, failureFrom { client.courses("test-token", 42) })
        assertEquals(4, requests)

        time = start.plusSeconds(299)
        assertEquals(SceleFailure.SERVICE_BUSY, failureFrom { client.siteNewsForum("test-token") })
        assertEquals(4, requests)

        time = start.plusSeconds(300)
        assertNull(client.siteNewsForum("test-token"))
        assertEquals(5, requests)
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
        val file = files.newFile()
        val client = SceleClient(http, now = { time }, cooldownStore = ServerCooldownStore(file))

        assertEquals(failure, failureFrom { client.courses("test-token", 42) })
        time = start.plusSeconds(waitSeconds - 1)
        assertEquals(failure, failureFrom { client.siteNewsForum("test-token") })
        assertEquals(1, requests)

        val reopened = SceleClient(http, now = { time }, cooldownStore = ServerCooldownStore(file))
        assertEquals(failure, failureFrom { reopened.siteNewsForum("test-token") })
        assertEquals(1, requests)

        time = start.plusSeconds(waitSeconds)
        assertNull(reopened.siteNewsForum("test-token"))
        assertEquals(2, requests)
    }

    @Test
    fun preservesCourseOutlineOrderAndUsesTheAccountsAccess() = runBlocking {
        val client = client { _, form ->
            assertEquals("core_course_get_contents", form["wsfunction"])
            assertEquals("12", form["courseid"])
            """
            [
              {"id":90,"name":"Start here","modules":[
                {"id":22,"name":"Practice quiz","modname":"quiz","uservisible":true,"visible":0,
                 "availabilityinfo":"Available to members of Group A",
                 "url":"/mod/quiz/view.php?id=22","dates":[{"label":"Closes:","timestamp":120}]},
                {"id":13,"name":"Survey","modname":"questionnaire","uservisible":0,
                 "availabilityinfo":"Available after completing the quiz",
                 "url":"/mod/questionnaire/view.php?id=13","description":"private"},
                {"id":19,"name":"Hidden file","modname":"resource","visibleoncoursepage":0},
                {"id":11,"name":"Overview","modname":"label","noviewlink":true,"description":"<b>Overview</b>"}
              ]},
              {"id":30,"name":"Later","uservisible":false,"summary":"private","modules":[
                {"id":85,"name":"Assignment","modname":"assign"}
              ]},
              {"id":31,"name":"Hidden","visible":0,"uservisible":false,"modules":[]}
            ]
            """.trimIndent()
        }
        val outline = client.courseOutline("token", 12)
        assertEquals(listOf(90L, 30L), outline.sections.map(CourseSection::id))
        val (quiz, survey, text) = outline.sections.first().activities
        assertEquals(listOf(22L, 13L, 11L), outline.sections.first().activities.map(CourseActivity::id))
        assertFalse(quiz.restricted)
        assertEquals("$SCELE_URL/mod/quiz/view.php?id=22", quiz.webUrl)
        assertEquals(listOf(CourseActivityDate("Closes", Instant.ofEpochSecond(120))), quiz.dates)
        assertTrue(survey.restricted)
        assertEquals("questionnaire", survey.type)
        assertNull(survey.webUrl)
        assertEquals("", survey.description)
        assertNull(text.webUrl)
        assertEquals("<b>Overview</b>", text.description)
        val locked = outline.sections.last()
        assertTrue(locked.restricted)
        assertEquals("", locked.summary)
        assertTrue(locked.activities.isEmpty())
        assertEquals(setOf(22L, 11L), outline.readableModuleIds)
        assertEquals(setOf(13L, 85L), outline.restrictedModules.mapTo(HashSet(), RestrictedCourseModule::id))
        assertEquals(outline.copy(syncedAt = Instant.ofEpochSecond(outline.syncedAt.epochSecond)),
            outline.toJson().toCourseOutline(coursePageUrl(12)))
    }

    @Test
    fun quizzesUseAccountCloseTimesAndRemoveMissingQuizzesOnlyFromVerifiedCourses() = runBlocking {
        val first = Course(12, "First", "A")
        val second = Course(24, "Second", "B")
        val client = client { _, form ->
            assertEquals("mod_quiz_get_quizzes_by_courses", form["wsfunction"])
            assertEquals("12", form["courseids[0]"])
            assertEquals("24", form["courseids[1]"])
            """
            {
              "quizzes":[
                {"id":1,"course":12,"coursemodule":53,"name":"Quiz","timeopen":180,"timeclose":240,"intro":"<p>Instructions</p>"},
                {"id":2,"course":12,"coursemodule":54,"name":"No close date","timeclose":0},
                {"id":3,"course":12,"coursemodule":55,"name":"Restricted"}
              ],
              "warnings":[{"item":"course","itemid":24,"warningcode":"cannotaccesscourse","message":"Unavailable"}]
            }
            """.trimIndent()
        }
        val feed = client.quizzes("token", listOf(first, second))
        assertTrue(feed.isPartial)
        assertEquals(setOf(12L), feed.verifiedCourseIds)
        val (quiz, withoutClose) = feed.items
        assertEquals("$SCELE_URL/mod/quiz/view.php?id=53", quiz.webUrl)
        assertEquals(TrackedActivityKind.Quiz, quiz.kind)
        assertEquals(Instant.ofEpochSecond(180), quiz.opensAt)
        assertEquals(Instant.ofEpochSecond(240), quiz.dueAt)
        assertEquals("<p>Instructions</p>", quiz.instructionsHtml)
        assertNull(withoutClose.dueAt)

        val oldItems = listOf(
            quiz.copy(id = 6, moduleId = 56),
            quiz.copy(id = 7, moduleId = 57, course = second),
        )
        assertEquals(listOf(53L, 54L, 57L), feed.reconcileWith(oldItems).map(Assignment::moduleId))
        assertEquals(listOf(56L), oldItems.retainEnrolledCourses(listOf(first)).map(Assignment::moduleId))
    }

    @Test
    fun readsCourseForumThreadsAndRepliesThroughReadEndpoints() = runBlocking {
        val operations = mutableListOf<String>()
        val client = client { _, form ->
            val function = form.getValue("wsfunction")
            operations += function
            when (function) {
                "mod_forum_get_forums_by_courses" -> {
                    assertEquals("12", form["courseids[0]"])
                    """[{"id":8,"cmid":70,"intro":"","numdiscussions":9}]"""
                }
                "mod_forum_get_forum_discussions" -> {
                    assertEquals("8", form["forumid"])
                    assertEquals("0", form["page"])
                    assertEquals(COURSE_FORUM_PAGE_SIZE.toString(), form["perpage"])
                    """
                    {"discussions":[{"id":900,"discussion":82,"name":"First discussion","numreplies":"2",
                    "created":167,"userfullname":"Course author","pinned":1,"locked":true}],"warnings":[]}
                    """.trimIndent()
                }
                "mod_forum_get_discussion_posts" -> {
                    assertEquals("82", form["discussionid"])
                    assertEquals("ASC", form["sortdirection"])
                    """
                    {"courseid":12,"forumid":8,"posts":[
                        {"id":900,"author":{"fullname":"Course author","urls":{"profile":"$SCELE_URL/user/view.php?id=99"}},
                         "subject":"First discussion","message":"<p>Question</p>","timecreated":167},
                        {"id":901,"parentid":900,"author":{"fullname":"Reply author"},"message":"<p>Reply</p>",
                         "attachments":[{"filename":"notes.pdf","fileurl":"$SCELE_URL/webservice/pluginfile.php/8/a/b/notes.pdf?token=test"}]},
                        {"id":902,"parentid":901,"isdeleted":true,"message":"Private deleted text"}
                    ],"warnings":[]}
                    """.trimIndent()
                }
                else -> error("Unexpected function $function")
            }
        }

        val forum = client.readCourseContent("token", CourseReadRequest.Forum(12, 70)) as CourseReading.Forum
        assertEquals("", forum.description)
        val discussion = forum.discussions.single()
        assertEquals("Course author", discussion.author)
        assertEquals(82L, discussion.id)
        assertEquals(2, discussion.replyCount)
        assertTrue(discussion.pinned && discussion.locked)
        assertFalse(forum.hasMore)

        val thread = client.readCourseContent("token", CourseReadRequest.Thread(12, 70, discussion.id, forum.forumId))
            as CourseReading.Thread
        assertEquals(listOf(900L, 901L, 902L), thread.posts.map(ForumPost::id))
        assertEquals("Reply author", thread.posts[1].author)
        assertEquals(900L, thread.posts[1].parentId)
        assertEquals("<p>Reply</p>", thread.posts[1].html)
        assertEquals("$SCELE_URL/pluginfile.php/8/a/b/notes.pdf", thread.posts[1].files.single().url)
        assertTrue(thread.posts[2].deleted)
        assertEquals("", thread.posts[2].html)
        assertEquals(
            listOf("mod_forum_get_forums_by_courses", "mod_forum_get_forum_discussions", "mod_forum_get_discussion_posts"),
            operations,
        )
    }

    @Test
    fun readsMoodlePageBodyByCourseModule() = runBlocking {
        val client = client { _, form ->
            assertEquals("mod_page_get_pages_by_courses", form["wsfunction"])
            assertEquals("12", form["courseids[0]"])
            """{"pages":[{"coursemodule":70,"content":"<p>Page content</p>"},{"coursemodule":71}],"warnings":[]}"""
        }
        val page = client.readCourseContent("token", CourseReadRequest.Page(12, 70)) as CourseReading.Page
        assertEquals("<p>Page content</p>", page.html)
        assertEquals(SceleFailure.ACCESS_DENIED, failureFrom {
            client.readCourseContent("token", CourseReadRequest.Page(12, 71))
        })
    }

    @Test
    fun readsFeedbackAndQuestionnaireSchedulesAlongsideForumDeadlines() = runBlocking {
        val course = Course(12, "Course", "A")
        val client = client { _, form ->
            when (form["wsfunction"]) {
                "core_calendar_get_calendar_events" -> {
                    assertEquals("12", form["events[courseids][0]"])
                    assertEquals("1", form["options[ignorehidden]"])
                    """
                    {"events":[
                        {"id":1,"courseid":12,"modulename":"feedback","instance":8,"timestart":70,"eventtype":"open"},
                        {"id":2,"courseid":12,"modulename":"feedback","instance":8,"timestart":90,"eventtype":"close","name":"Feedback closes"},
                        {"id":3,"courseid":12,"modulename":"questionnaire","instance":9,"timestart":100,"eventtype":"open","name":"Survey opens"},
                        {"id":4,"courseid":12,"modulename":"feedback","instance":7,"timestart":110,"eventtype":"close","visible":0},
                        {"id":5,"courseid":12,"modulename":"attendance","instance":10,"timestart":111,"eventtype":"attendance"},
                        {"id":6,"courseid":12,"modulename":"assign","instance":13,"timestart":112,"eventtype":"due"}
                    ],"warnings":[]}
                    """.trimIndent()
                }
                "mod_forum_get_forums_by_courses" -> {
                    assertEquals("12", form["courseids[0]"])
                    """[{"id":10,"cmid":45,"course":12,"name":"Forum","duedate":0,"cutoffdate":120}]"""
                }
                else -> error("Unexpected request")
            }
        }
        val result = client.calendarSchedules("test-token", listOf(course))
        assertEquals(setOf("feedback", "questionnaire", "forum"), result.map { it.module }.toSet())
        val feedback = result.single { it.module == "feedback" }
        assertEquals(Instant.ofEpochSecond(90), feedback.dueAt)
        assertEquals(Instant.ofEpochSecond(70), feedback.opensAt.futureOpening(Instant.ofEpochSecond(69)))
        assertNull(feedback.opensAt.futureOpening(Instant.ofEpochSecond(70)))
        val survey = result.single { it.module == "questionnaire" }
        assertNull(survey.dueAt)
        assertEquals(Instant.ofEpochSecond(100), survey.opensAt)
        val forum = result.single { it.module == "forum" }
        assertEquals(Instant.ofEpochSecond(120), forum.dueAt)
        assertEquals("$SCELE_URL/mod/forum/view.php?id=45", forum.webUrl)
        assertEquals(setOf("feedback", "forum"), courseDeadlines(listOf(course), emptyList(), result, emptyMap())
            .map { it.module }.toSet())
    }

    @Test
    fun aSingleQuestionnaireWindowPublishesItsCloseTimeAndPrefersAnExplicitCloseEvent() = runBlocking {
        val course = Course(12, "Course", "A")
        val client = client { _, form ->
            when (form["wsfunction"]) {
                "core_calendar_get_calendar_events" -> """
                    {"events":[
                      {"id":1,"courseid":12,"modulename":"questionnaire","instance":8,"timestart":100,
                       "timeduration":60,"eventtype":"open","name":"Survey window"},
                      {"id":2,"courseid":12,"modulename":"questionnaire","instance":9,"timestart":200,
                       "timeduration":60,"eventtype":"open","name":"Survey opens"},
                      {"id":3,"courseid":12,"modulename":"questionnaire","instance":9,"timestart":250,
                       "eventtype":"close","name":"Survey closes"},
                      {"id":4,"courseid":12,"modulename":"questionnaire","instance":10,"timestart":300,
                       "eventtype":"open","name":"No close time"}
                    ],"warnings":[]}
                """.trimIndent()
                "mod_forum_get_forums_by_courses" -> "[]"
                else -> error("Unexpected request")
            }
        }

        val schedules = client.calendarSchedules("test-token", listOf(course))
        val deadlines = courseDeadlines(listOf(course), emptyList(), schedules, emptyMap())
        assertEquals(listOf(Instant.ofEpochSecond(160), Instant.ofEpochSecond(250)), deadlines.map(Deadline::dueAt))
        assertEquals(listOf(Instant.ofEpochSecond(100), Instant.ofEpochSecond(200)), deadlines.map(Deadline::opensAt))
        assertNull(schedules.single { it.instanceId == 10L }.dueAt)
    }

    @Test
    fun forumDueDateTakesPrecedenceOverItsCalendarCutoff() = runBlocking {
        val course = Course(12, "Course", "A")
        val client = client { _, form ->
            when (form["wsfunction"]) {
                "core_calendar_get_calendar_events" -> """
                    {"events":[
                        {"id":1,"courseid":12,"modulename":"forum","instance":10,"timestart":70,"eventtype":"open"},
                        {"id":2,"courseid":12,"modulename":"forum","instance":10,"timestart":90,"eventtype":"due","name":"Discussion due"},
                        {"id":3,"courseid":12,"modulename":"forum","instance":10,"timestart":120,"eventtype":"cutoff","name":"Discussion closed"},
                        {"id":4,"courseid":12,"modulename":"forum","instance":11,"timestart":150,"eventtype":"close","name":"Another discussion"}
                    ],"warnings":[]}
                """.trimIndent()
                "mod_forum_get_forums_by_courses" ->
                    """[{"id":10,"cmid":45,"course":12,"name":"Discussion","duedate":90,"cutoffdate":120}]"""
                else -> error("Unexpected request")
            }
        }

        val schedules = client.calendarSchedules("test-token", listOf(course))
        val discussion = schedules.single { it.instanceId == 10L }
        assertEquals(45L, discussion.moduleId)
        assertEquals(Instant.ofEpochSecond(70), discussion.opensAt)
        assertEquals(Instant.ofEpochSecond(90), discussion.dueAt)
        assertEquals(Instant.ofEpochSecond(150), schedules.single { it.instanceId == 11L }.dueAt)
    }

    @Test
    fun calendarFailureKeepsVerifiedAssignmentAndQuizChangesAndTheCachedCalendar() = runBlocking {
        val course = Course(12, "Course", "A")
        val cachedCalendar = CalendarSchedule(1, course.id, 8, "feedback", "Feedback", Instant.ofEpochSecond(60), null, "")
        val client = client { _, form ->
            when (form["wsfunction"]) {
                "mod_assign_get_assignments" -> """
                    {"courses":[{"id":12,"assignments":[{"id":3,"cmid":13,"name":"Assignment","duedate":90}]}],
                     "warnings":[]}
                """.trimIndent()
                "mod_quiz_get_quizzes_by_courses" -> """
                    {"quizzes":[{"id":4,"coursemodule":14,"course":12,"name":"Quiz","timeclose":100}],
                     "warnings":[]}
                """.trimIndent()
                "core_calendar_get_calendar_events" -> """{"events":[],"warnings":[{"item":"course","itemid":12}]}"""
                else -> error("Unexpected request")
            }
        }

        val result = client.syncDeadlines("test-token", listOf(course), emptyList(), listOf(cachedCalendar))
        assertEquals(listOf("Assignment", "Quiz"), result.assignments.map(Assignment::title))
        assertEquals(setOf(course.id), result.assignmentCourses)
        assertEquals(setOf(course.id), result.quizCourses)
        assertEquals(listOf(cachedCalendar), result.calendar)
        assertFalse(result.calendarVerified)
        assertTrue(result.partial)
        assertEquals(SceleFailure.SERVICE, result.error?.failure)
    }

    @Test
    fun courseDeadlineRefreshOnlyReplacesTheSelectedCourse() = runBlocking {
        val selected = Course(12, "Current course", "")
        val other = Course(17, "Other course", "")
        val time = Instant.ofEpochSecond(60)
        val previous = Assignment(3, 13, "Removed", selected, time, null, "", emptyList())
        val untouched = previous.copy(id = 4, moduleId = 14, course = other)
        val feedback = CalendarSchedule(1, other.id, 8, "feedback", "Feedback", time, null, "")
        val checks = listOf(previous, untouched).associate {
            it.submissionTarget to SubmissionCheck(SubmissionStatus.SUBMITTED, time)
        }
        val before = DashboardSnapshot(
            Account(42, "Student"), listOf(selected, other), listOf(previous, untouched), time,
            partial = false, dashboardSyncedAt = time, calendarSchedules = listOf(feedback), submissions = checks,
        )
        val client = client { _, form ->
            val scope = form.filterKeys { "courseids" in it }.values.toList()
            assertEquals(listOf(selected.id.toString()), scope)
            when (form["wsfunction"]) {
                "mod_assign_get_assignments" -> """{"courses":[{"id":12,"assignments":[]}],"warnings":[]}"""
                "mod_quiz_get_quizzes_by_courses" -> """{"quizzes":[],"warnings":[]}"""
                "core_calendar_get_calendar_events" -> """{"events":[],"warnings":[]}"""
                "mod_forum_get_forums_by_courses" -> "[]"
                else -> error("Unexpected request from course refresh")
            }
        }
        val repository = DashboardRepository(client, DashboardCache(files.root))
        val work = repository.refreshCourseDeadlines("test-token", before, selected)
        val after = before.withCourseDeadlines(selected.id, work)

        assertFalse(work.partial)
        assertEquals(listOf(untouched), after.assignments)
        assertEquals(listOf(feedback), after.calendarSchedules)
        assertEquals(checks.filterKeys { it.courseId == other.id }, after.submissions)
        assertEquals(before.syncedAt, after.syncedAt)
        assertEquals(before.dashboardSyncedAt, after.dashboardSyncedAt)
    }

    @Test
    fun readsOnlyTheCurrentStudentsVisibleGradesAndPreservesFormattedValues() = runBlocking {
        val client = client { _, form ->
            assertEquals("42", form["userid"])
            when (form["wsfunction"]) {
                "gradereport_overview_get_course_grades" ->
                    """{"grades":[{"courseid":12,"grade":"B+"}],"warnings":[]}"""
                "gradereport_user_get_grade_items" -> {
                    assertEquals("12", form["courseid"])
                    """
                    {"usergrades":[{"userid":13,"gradeitems":[]},{"userid":42,"gradeitems":[
                        {"id":4,"itemtype":"mod","itemmodule":"quiz","iteminstance":19,"itemnumber":0,
                         "itemname":"Quiz 1","gradeformatted":"8,5",
                         "rangeformatted":"0-10","percentageformatted":"85%","feedback":"<p>Comments</p>"},
                        {"id":5,"itemtype":"mod","itemname":"Hidden","gradeformatted":"48","gradeishidden":true},
                        {"id":6,"itemtype":"mod","itemname":"Hidden until later","gradeformatted":"96","gradehiddenbydate":1}
                    ]}],"warnings":[]}
                    """.trimIndent()
                }
                else -> error("Unexpected request")
            }
        }
        val overview = client.gradeOverview("test-token", 42)
        assertEquals(mapOf(12L to "B+"), overview.totals)
        assertEquals(overview.copy(syncedAt = Instant.ofEpochSecond(overview.syncedAt.epochSecond)), overview.toJson().toGradeOverview())
        val report = client.gradeReport("test-token", 42, 12)
        val grade = report.items.single()
        assertEquals("8,5", grade.grade)
        assertEquals("85%", grade.percentage)
        assertEquals("<p>Comments</p>", grade.feedback)
        assertEquals(GradeActivity("quiz", 19), grade.activity)
        assertEquals(0, grade.itemNumber)
    }

    @Test
    fun aGradeOverviewWithoutStudentCoursesIsFreshAndDoesNotRequestMoodle() = runBlocking {
        val client = client { _, _ -> error("Unexpected grade request") }

        val overview = client.gradeOverview("test-token", 42, emptySet())

        assertTrue(overview.totals.isEmpty())
        assertTrue(overview.syncedAt.isFresh())
    }

    @Test
    fun categoryTableFailureKeepsTheAuthorizedGradeReport() = runBlocking {
        val client = client { _, form ->
            when (form["wsfunction"]) {
                "gradereport_user_get_grade_items" -> """
                    {"usergrades":[{"userid":42,"gradeitems":[
                        {"id":4,"itemtype":"mod","categoryid":19,"itemname":"Assignment","gradeformatted":"95"},
                        {"id":5,"itemtype":"category","iteminstance":19,"gradeformatted":"95"}
                    ]}],"warnings":[]}
                    """.trimIndent()
                "gradereport_user_get_grades_table" ->
                    """{"exception":"moodle_exception","errorcode":"invalidtoken"}"""
                else -> error("Unexpected request")
            }
        }

        val report = client.gradeReport("test-token", 42, 12)
        assertEquals(2, report.items.size)
        assertEquals(19L, report.items.last().categoryInstanceId)
        assertTrue(report.categories.isEmpty())
    }

    @Test
    fun gradeCategoryEnrichmentUsesFreshCachedItems() = runBlocking {
        val checkedAt = Instant.parse("2026-12-19T03:00:00Z")
        val cached = CourseGradeReport(emptyList(), checkedAt, hasCategoryMetadata = false)
        val client = client { _, form ->
            assertEquals("gradereport_user_get_grades_table", form["wsfunction"])
            """
                {"tables":[{"userid":42,"tabledata":[
                    {"itemname":{"id":"cat_19_42","class":"level1","content":"Programming"}}
                ]}],"warnings":[]}
            """.trimIndent()
        }

        val enriched = client.loadGradeCategories("test-token", 42, 12, cached)
        assertTrue(enriched.hasCategoryMetadata)
        assertEquals("Programming", enriched.categories[19L]?.name)
        assertEquals(checkedAt, enriched.syncedAt)
        assertEquals(cached.items, enriched.items)
    }

    @Test
    fun gradeCategoryEnrichmentRejectsAMissingVisibleCategory() = runBlocking {
        val subtotal = GradeItem(5, "", "category", "", "95", "", "", "", categoryInstanceId = 19)
        val cached = CourseGradeReport(listOf(subtotal), Instant.EPOCH, hasCategoryMetadata = false)
        val client = client { _, form ->
            assertEquals("gradereport_user_get_grades_table", form["wsfunction"])
            """{"tables":[{"userid":42,"tabledata":[]}],"warnings":[]}"""
        }

        val enriched = client.loadGradeCategories("test-token", 42, 12, cached)
        assertFalse(enriched.hasCategoryMetadata)
        assertEquals(cached.items, enriched.items)
    }

    @Test
    fun backgroundDashboardRefreshesNewCourseContentsAndReusesFreshContents() = runBlocking {
        val now = Instant.now()
        val old = Course(12, "Existing course", "")
        val new = Course(18, "New course", "")
        val requests = mutableListOf<Pair<String?, String?>>()
        val client = client { _, form ->
            requests += form["wsfunction"] to form["courseid"]
            when (form["wsfunction"]) {
                "mod_forum_get_forums_by_courses" -> "[]"
                "gradereport_overview_get_course_grades" -> """{"grades":[{"courseid":18,"grade":"B"}],"warnings":[]}"""
                "core_course_get_contents" -> "[]"
                else -> error("Unexpected dashboard request")
            }
        }
        val existing = CourseOutline(emptyList(), now)
        val saved = DashboardSnapshot(
            Account(42, "Student"), listOf(old, new), emptyList(), now, partial = false,
            courseOutlines = mapOf(old.id to existing),
        )
        val dashboard = DashboardRepository(client, DashboardCache(files.root))
        val result = refreshBackgroundDashboardLists(dashboard, client, "test-token", saved, now, checkActive = {})

        assertEquals(SyncSectionStatus.Updated, result.announcements)
        assertEquals(SyncSectionStatus.Updated, result.courses)
        assertEquals(SyncSectionStatus.Updated, result.gradeOverview)
        assertFalse(result.retry)
        assertEquals(existing, result.snapshot.courseOutlines[old.id])
        assertEquals(setOf(new.id), result.verifiedOutlines)
        assertEquals("B", result.snapshot.gradeOverview?.totals?.get(new.id))
        assertTrue(result.snapshot.announcementsSyncedAt != null)
        assertEquals(listOf(
            "mod_forum_get_forums_by_courses" to null,
            "gradereport_overview_get_course_grades" to null,
            "core_course_get_contents" to "18",
        ), requests)
    }

    @Test
    fun failedBackgroundOutlineKeepsItsSavedContentAndMarksTheFullSyncIncomplete() = runBlocking {
        val now = Instant.now()
        val course = Course(12, "Course", "")
        val client = client { _, form ->
            assertEquals("core_course_get_contents", form["wsfunction"])
            "{}"
        }
        val saved = DashboardSnapshot(
            Account(42, "Student"), listOf(course), emptyList(), now, partial = false,
            announcementsSyncedAt = now, gradeOverview = GradeOverview(emptyMap(), now),
            courseOutlines = mapOf(course.id to CourseOutline(emptyList(), Instant.EPOCH)),
        )
        val dashboard = DashboardRepository(client, DashboardCache(files.root))
        val result = refreshBackgroundDashboardLists(dashboard, client, "test-token", saved, now, checkActive = {})

        assertEquals(SyncSectionStatus.Failed, result.courses)
        assertEquals(SyncSectionStatus.Updated, result.announcements)
        assertEquals(SyncSectionStatus.Updated, result.gradeOverview)
        assertTrue(result.retry)
        assertEquals(saved.courseOutlines, result.snapshot.courseOutlines)
        assertTrue(result.verifiedOutlines.isEmpty())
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
