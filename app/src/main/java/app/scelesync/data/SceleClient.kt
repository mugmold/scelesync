package app.scelesync.data

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

private const val SITE_COURSE_ID = 1
private const val FORUM_SORT_CREATED_DESC = 3
private const val LOGIN_OPERATION = "login"
private const val MIN_REQUEST_GAP_MS = 350L
private const val DEFAULT_RETRY_DELAY_SECONDS = 60L
private const val READ_RETRY_DELAY_MS = 1200L
private const val MAX_PREVIEW_IMAGE_BYTES = 4L * 1024 * 1024
private val PreviewImageTypes = setOf("image/avif", "image/gif", "image/jpeg", "image/png", "image/webp")

internal data class Account(val id: Long, val name: String)

internal data class Course(val id: Long, val title: String, val code: String)

internal data class AssignmentAttachment(val name: String, val url: String?)

internal class PreviewImage(val contentType: String, val bytes: ByteArray)
internal typealias PreviewImageLoader = suspend (String) -> PreviewImage?

internal data class Assignment(
    val id: Long,
    val moduleId: Long,
    val title: String,
    val course: Course,
    val dueAt: Instant?,
    val updatedAt: Instant?,
    val instructionsHtml: String,
    val attachments: List<AssignmentAttachment>,
) {
    val webUrl: String get() = "$SCELE_URL/mod/assign/view.php?id=$moduleId"
}

internal data class AssignmentFeed(
    val items: List<Assignment>,
    val verifiedCourseIds: Set<Long>,
    val inaccessibleModuleIds: Set<Long>,
    val isPartial: Boolean,
)

internal enum class SceleFailure {
    CREDENTIALS, SESSION_EXPIRED, ACCESS_DENIED, CONNECTION, DNS, TIMEOUT, TLS,
    RATE_LIMITED, SERVICE_BUSY, ACCOUNT_SERVICE_UNAVAILABLE, SERVICE,
}

internal class SceleException(val failure: SceleFailure) : Exception()

internal class SceleClient(
    http: OkHttpClient.Builder = OkHttpClient.Builder(),
    private val now: () -> Instant = Instant::now,
    private val diagnostic: ((String) -> Unit)? = null,
) {
    private val requestLock = Mutex()
    private var lastRequest: TimeMark? = null
    private var retryNotBefore: Instant? = null
    private var cooldownFailure = SceleFailure.RATE_LIMITED

    private val baseUrl = SCELE_URL.toHttpUrl()
    private val client = http
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .eventListenerFactory { call -> call.request().tag(RequestProgress::class.java) ?: EventListener.NONE }
        .build()
    private val imageClient = client.newBuilder()
        .callTimeout(6, TimeUnit.SECONDS)
        .build()
    private val publicImageClient = imageClient.newBuilder()
        .followRedirects(true)
        .build()

    suspend fun signIn(username: String, password: String): String = network {
        val form = FormBody.Builder()
            .add("username", username)
            .add("password", password)
            .add("service", "moodle_mobile_app")
            .build()
        val response = request(LOGIN_OPERATION, baseUrl.newBuilder().addPathSegments("login/token.php").build(), form)
            as? JSONObject ?: serviceError()
        response.nonBlank("token") ?: serviceError()
    }

    suspend fun account(token: String): Account = network {
        val result = call(token, "core_webservice_get_site_info") as? JSONObject ?: serviceError()
        Account(result.getLong("userid"), result.nonBlank("fullname").orEmpty())
    }

    suspend fun courses(token: String, accountId: Long): List<Course> = network {
        val enrolled = call(token, "core_enrol_get_users_courses") {
            add("userid", accountId.toString())
        } as? JSONArray ?: serviceError()

        val courses = enrolled.objects()
            .filterNot { it.optBoolean("hidden") || it.optInt("hidden") == 1 }
            .map { course ->
                val code = course.nonBlank("shortname").orEmpty()
                Course(course.getLong("id"), course.nonBlank("fullname") ?: code, code)
            }
            .distinctBy(Course::id)
            .sortedWith(compareBy<Course, String>(String.CASE_INSENSITIVE_ORDER) { it.title }.thenBy { it.id })
        diagnostic?.invoke("Enrolled courses: ${courses.size}")
        courses
    }

    suspend fun assignments(token: String, courses: List<Course>): AssignmentFeed = network {
        if (courses.isEmpty()) {
            return@network AssignmentFeed(emptyList(), emptySet(), emptySet(), isPartial = false)
        }

        val coursesById = courses.associateBy(Course::id)
        val result = call(token, "mod_assign_get_assignments") {
            courses.forEachIndexed { index, course -> add("courseids[$index]", course.id.toString()) }
        } as? JSONObject ?: serviceError()

        val groups = result.getJSONArray("courses").objects()
        val items = groups.flatMap { group ->
            val course = coursesById[group.getLong("id")] ?: return@flatMap emptyList()
            group.getJSONArray("assignments").objects().map { item -> item.assignment(course) }
        }.distinctBy(Assignment::id)
        diagnostic?.let { report ->
            val moment = now()
            val recent = items.filterAndSort(AssignmentFilters(), true, moment, ZoneId.systemDefault())
            val passed = recent.count { it.dueAt?.isBefore(moment) == true }
            report("Assignments: ${items.size} accessible, ${recent.size - passed} upcoming, $passed recently passed")
        }

        val warnings = result.optJSONArray("warnings")?.objects().orEmpty()
        val verifiedCourses = groups.mapTo(HashSet()) { it.getLong("id") }.intersect(coursesById.keys)
        val blockedCourses = warnings.idsFor("course")
        val blockedModules = warnings.idsFor("module")
        val unscopedWarning = warnings.any {
            val item = it.optString("item")
            (item != "course" && item != "module") || it.optLong("itemid") <= 0
        }
        AssignmentFeed(
            items = items,
            verifiedCourseIds = if (unscopedWarning) emptySet() else verifiedCourses - blockedCourses,
            inaccessibleModuleIds = blockedModules,
            isPartial = unscopedWarning || blockedCourses.isNotEmpty() || verifiedCourses.size != courses.size,
        )
    }

    suspend fun siteNewsForum(token: String): SiteNewsForum? = network {
        val forums = call(token, "mod_forum_get_forums_by_courses") {
            add("courseids[0]", SITE_COURSE_ID.toString())
        } as? JSONArray ?: serviceError()
        val forum = forums.objects().firstOrNull { it.optString("type") == "news" }
            ?: return@network null
        SiteNewsForum(forum.getLong("id"), forum.optInt("numdiscussions", -1).takeIf { it >= 0 })
    }

    suspend fun announcementPage(token: String, forum: SiteNewsForum, page: Int): AnnouncementPage = network {
        val response = call(token, "mod_forum_get_forum_discussions") {
            add("forumid", forum.id.toString())
            add("sortorder", FORUM_SORT_CREATED_DESC.toString())
            add("page", page.toString())
            add("perpage", ANNOUNCEMENT_PAGE_SIZE.toString())
        } as? JSONObject ?: serviceError()
        val discussions = response.getJSONArray("discussions").objects()
        val warnings = response.optJSONArray("warnings")?.objects().orEmpty()
        val traversed = (page.toLong() + 1L) * ANNOUNCEMENT_PAGE_SIZE
        AnnouncementPage(
            items = discussions.map { it.toAnnouncement() }.distinctBy(Announcement::id),
            inaccessibleIds = warnings.idsFor("post"),
            partial = warnings.any { it.optString("item") != "post" || it.optLong("itemid") <= 0 },
            hasMore = discussions.size + warnings.size >= ANNOUNCEMENT_PAGE_SIZE &&
                (forum.total == null || traversed < forum.total),
        )
    }

    suspend fun previewImage(token: String, rawUrl: String): PreviewImage? = withContext(Dispatchers.IO) {
        val url = rawUrl.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?: return@withContext null
        val pluginImage = scelePluginImageUrl(rawUrl)
        val authenticatedUrl = pluginImage?.newBuilder()
            ?.encodedPath("/webservice${pluginImage.encodedPath}")
            ?.query(null)
            ?.addQueryParameter("token", token)
            ?.build()
        val publicUrl = if (pluginImage == null) url else url.newBuilder().query(null).build()

        requestLock.withLock {
            val onScele = url.host == baseUrl.host
            if (onScele && retryNotBefore?.isAfter(now()) == true) return@withLock null

            try {
                authenticatedUrl?.let { downloadPreviewImage(imageClient, it, onScele) }
                    ?: downloadPreviewImage(publicImageClient, publicUrl, onScele)
            } catch (_: IOException) {
                null
            } catch (_: SceleException) {
                null
            }
        }
    }

    private suspend fun downloadPreviewImage(http: OkHttpClient, url: HttpUrl, onScele: Boolean): PreviewImage? {
        waitForRequestGap()
        lastRequest = TimeSource.Monotonic.markNow()
        val request = Request.Builder().url(url).header("Accept", "image/*").build()

        return http.newCall(request).execute().use { response ->
            if (onScele) {
                when (response.code) {
                    429 -> startCooldown(response.header("Retry-After"), SceleFailure.RATE_LIMITED)
                    503 -> startCooldown(response.header("Retry-After"), SceleFailure.SERVICE_BUSY)
                }
            }
            if (!response.isSuccessful) return null

            val body = response.body
            val contentType = body.contentType()?.let { "${it.type}/${it.subtype}" }
            if (contentType !in PreviewImageTypes || body.contentLength() > MAX_PREVIEW_IMAGE_BYTES) return null
            if (body.source().request(MAX_PREVIEW_IMAGE_BYTES + 1)) return null

            PreviewImage(requireNotNull(contentType), body.bytes())
        }
    }

    private fun List<JSONObject>.idsFor(item: String): Set<Long> = mapNotNullTo(HashSet()) { warning ->
        warning.optLong("itemid").takeIf { it > 0 && warning.optString("item") == item }
    }

    private fun JSONObject.assignment(course: Course): Assignment = Assignment(
        id = getLong("id"),
        moduleId = getLong("cmid"),
        title = getString("name"),
        course = course,
        dueAt = timestamp("duedate"),
        updatedAt = timestamp("timemodified"),
        instructionsHtml = nonBlank("intro").orEmpty(),
        attachments = moodleAttachments("introattachments"),
    )

    private fun JSONObject.toAnnouncement(): Announcement = Announcement(
        id = optLong("discussion").takeIf { it > 0 } ?: serviceError(),
        title = nonBlank("name") ?: getString("subject"),
        publishedAt = timestamp("created") ?: timestamp("timemodified"),
        contentHtml = nonBlank("message").orEmpty(),
        attachments = moodleAttachments("attachments"),
    )

    private fun JSONObject.moodleAttachments(key: String): List<AssignmentAttachment> =
        optJSONArray(key)?.objects().orEmpty().mapNotNull { attachment ->
            attachment.nonBlank("filename")?.let { AssignmentAttachment(it, attachment.nonBlank("fileurl")) }
        }

    private fun JSONObject.timestamp(key: String): Instant? =
        optLong(key).takeIf { it > 0 }?.let(Instant::ofEpochSecond)

    private fun JSONObject.nonBlank(key: String): String? =
        (opt(key) as? String)?.takeIf(String::isNotBlank)

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private suspend fun call(
        token: String,
        function: String,
        parameters: FormBody.Builder.() -> Unit = {},
    ): Any {
        val form = FormBody.Builder()
            .add("wstoken", token)
            .add("wsfunction", function)
            .add("moodlewsrestformat", "json")
            .add("moodlewssettingfilter", "true")
            .add("moodlewssettingfileurl", "true")
            .apply(parameters)
            .build()
        val url = baseUrl.newBuilder().addPathSegments("webservice/rest/server.php").build()
        return request(function, url, form)
    }

    private suspend fun request(operation: String, url: HttpUrl, form: FormBody): Any = requestLock.withLock {
        if (retryNotBefore?.isAfter(now()) == true) throw SceleException(cooldownFailure)
        waitForRequestGap()

        val progress = RequestProgress()
        try {
            executeRequest(operation, url, form, progress)
        } catch (error: SocketTimeoutException) {
            if (operation == LOGIN_OPERATION || !progress.canRetryRead) throw error

            delay(READ_RETRY_DELAY_MS)
            client.connectionPool.evictAll()
            diagnostic?.invoke("$operation retrying on a fresh connection")
            executeRequest(operation, url, form, RequestProgress())
        }
    }

    private suspend fun waitForRequestGap() {
        val elapsed = lastRequest?.elapsedNow()?.inWholeMilliseconds ?: return
        val remaining = MIN_REQUEST_GAP_MS - elapsed
        if (remaining > 0) delay(remaining)
    }

    private fun executeRequest(operation: String, url: HttpUrl, form: FormBody, progress: RequestProgress): Any {
        val started = TimeSource.Monotonic.markNow()
        lastRequest = started
        val request = Request.Builder().url(url).post(form).tag(RequestProgress::class.java, progress).build()

        try {
            return client.newCall(request).execute().use { response ->
                diagnostic?.invoke("$operation HTTP ${response.code} in ${started.elapsedNow().inWholeMilliseconds} ms")
                readResponse(operation, response)
            }
        } catch (error: IOException) {
            diagnostic?.let { report ->
                val causes = generateSequence<Throwable>(error) { it.cause }
                    .take(4).joinToString(" -> ") { it.javaClass.simpleName }
                report("$operation $causes during ${progress.phase.label} after ${started.elapsedNow().inWholeMilliseconds} ms")
            }
            throw error
        }
    }

    private fun readResponse(operation: String, response: Response): Any {
        when (response.code) {
            401 -> throw SceleException(
                if (operation == LOGIN_OPERATION) SceleFailure.CREDENTIALS else SceleFailure.SESSION_EXPIRED,
            )
            403 -> throw SceleException(SceleFailure.ACCESS_DENIED)
            429 -> startCooldown(response.header("Retry-After"), SceleFailure.RATE_LIMITED)
            503 -> startCooldown(response.header("Retry-After"), SceleFailure.SERVICE_BUSY)
        }
        if (!response.isSuccessful) serviceError()

        val result = try {
            JSONTokener(response.body.string()).nextValue()
        } catch (error: JSONException) {
            diagnostic?.invoke("$operation returned a non-JSON response")
            throw error
        }
        if (result !is JSONObject || (!result.has("exception") && !result.has("errorcode"))) return result

        val failure = when (result.optString("errorcode")) {
            "invalidlogin", "invalidcredentials" -> SceleFailure.CREDENTIALS
            "invalidtoken", "invalidtokenexpired" -> SceleFailure.SESSION_EXPIRED
            "accessexception", "servicenotavailable", "enrolmentrequired",
            "webserviceaccessusercannotuse" -> SceleFailure.ACCESS_DENIED
            "auth_ldap_noconnect_all", "auth_ldap_noconnect" -> SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE
            else -> SceleFailure.SERVICE
        }

        diagnostic?.invoke("$operation Moodle error: ${failure.name}")
        if (failure == SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE) {
            startCooldown(response.header("Retry-After"), failure)
        }
        throw SceleException(failure)
    }

    private enum class RequestPhase(val label: String) {
        CONNECTING("connection setup"),
        HANDSHAKE("TLS handshake"),
        WAITING_FOR_HEADERS("waiting for response headers"),
        READING_BODY("reading response body"),
    }

    private class RequestProgress : EventListener() {
        @Volatile
        var phase = RequestPhase.CONNECTING
            private set

        val canRetryRead: Boolean get() = phase == RequestPhase.WAITING_FOR_HEADERS

        override fun secureConnectStart(call: Call) {
            phase = RequestPhase.HANDSHAKE
        }

        override fun requestBodyEnd(call: Call, byteCount: Long) {
            phase = RequestPhase.WAITING_FOR_HEADERS
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            phase = RequestPhase.READING_BODY
        }
    }

    private fun startCooldown(retryAfter: String?, failure: SceleFailure): Nothing {
        val receivedAt = now()
        val value = retryAfter?.trim()
        val retryAt = value?.toLongOrNull()?.takeIf { it >= 0 }?.let { seconds ->
            runCatching { receivedAt.plusSeconds(seconds) }.getOrNull()
        } ?: value?.let { date ->
            runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
        }
        retryNotBefore = retryAt?.let { maxOf(it, receivedAt.plusSeconds(1)) }
            ?: receivedAt.plusSeconds(DEFAULT_RETRY_DELAY_SECONDS)
        cooldownFailure = failure
        throw SceleException(failure)
    }

    private suspend fun <T> network(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (error: IOException) {
            throw SceleException(
                when (error) {
                    is UnknownHostException -> SceleFailure.DNS
                    is InterruptedIOException -> SceleFailure.TIMEOUT
                    is SSLException -> SceleFailure.TLS
                    else -> SceleFailure.CONNECTION
                },
            )
        } catch (_: JSONException) {
            serviceError()
        }
    }

    private fun serviceError(): Nothing = throw SceleException(SceleFailure.SERVICE)
}
