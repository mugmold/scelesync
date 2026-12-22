package app.scelesync.data

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlin.coroutines.coroutineContext
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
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

private const val SITE_COURSE_ID = 1L
private const val FORUM_SORT_CREATED_DESC = 3
private val StudentOpeningEventTypes = setOf("open", "start")
private val StudentDeadlineEventTypes = setOf("due", "close", "cutoff", "end")
private const val LOGIN_OPERATION = "login"
private const val DEFAULT_RETRY_DELAY_SECONDS = 60L
private const val TRANSIENT_RETRY_DELAY_MS = 1200L
private val TransientHttpStatuses = setOf(408, 500, 502, 503, 504)
private const val MAX_PREVIEW_IMAGE_BYTES = 4L * 1024 * 1024
private val PreviewImageTypes = setOf("image/avif", "image/gif", "image/jpeg", "image/png", "image/webp")

internal data class Account(val id: Long, val name: String)

internal data class Course(
    val id: Long,
    val title: String,
    val code: String,
    val isTeaching: Boolean = false,
    val roleRefreshAt: Instant? = null,
    val roleVerified: Boolean = false,
)

internal data class AssignmentAttachment(
    val name: String,
    val url: String?,
    val directory: String = "",
)

internal class PreviewImage(val contentType: String, val bytes: ByteArray)

internal sealed interface PreviewImageResult {
    data class Loaded(val image: PreviewImage) : PreviewImageResult
    data object Unavailable : PreviewImageResult
    data object Missing : PreviewImageResult
}

internal typealias PreviewImageLoader = suspend (String) -> PreviewImage?

internal enum class TrackedActivityKind(val module: String) {
    Assignment("assign"), Quiz("quiz"),
}

internal data class Assignment(
    val id: Long,
    val moduleId: Long,
    val title: String,
    val course: Course,
    val dueAt: Instant?,
    val updatedAt: Instant?,
    val instructionsHtml: String,
    val attachments: List<AssignmentAttachment>,
    val kind: TrackedActivityKind = TrackedActivityKind.Assignment,
    val opensAt: Instant? = null,
) {
    val webUrl: String get() = "$SCELE_URL/mod/${kind.module}/view.php?id=$moduleId"
}

internal fun coursePageUrl(courseId: Long): String = "$SCELE_URL/course/view.php?id=$courseId"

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

internal class SceleException(
    val failure: SceleFailure,
    val retryAt: Instant? = null,
) : Exception()

internal class SceleClient(
    http: OkHttpClient.Builder = OkHttpClient.Builder(),
    private val now: () -> Instant = Instant::now,
    private val diagnostic: ((String) -> Unit)? = null,
    cooldownStore: ServerCooldownStore? = null,
) {
    private val requestLock = Mutex()
    private val requestPacing = SceleRequestPacing(now, cooldownStore)
    private val imageSlots = Semaphore(3)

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
        .connectionPool(ConnectionPool())
        .callTimeout(6, TimeUnit.SECONDS)
        .build()
    private val publicImageClient = imageClient.newBuilder()
        .followRedirects(true)
        .build()

    suspend fun isCoolingDown(): Boolean = withContext(Dispatchers.IO) { requestPacing.isCoolingDown() }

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

    suspend fun courseGradebookAccess(token: String, courses: List<Course>): Map<Long, Boolean> = network {
        val result = call(token, "core_course_get_user_administration_options") {
            courses.forEachIndexed { index, course -> add("courseids[$index]", course.id.toString()) }
        } as? JSONObject ?: serviceError()
        result.getJSONArray("courses").objects().mapNotNull { row ->
            val options = row.optJSONArray("options") ?: return@mapNotNull null
            val gradebook = options.objects().firstOrNull { it.optString("name") == "gradebook" } ?: return@mapNotNull null
            if (!gradebook.has("available") || gradebook.isNull("available")) return@mapNotNull null
            row.getLong("id") to (gradebook.optBoolean("available") || gradebook.optInt("available") == 1)
        }.toMap()
    }

    suspend fun ownCourseRoles(token: String, accountId: Long, courseId: Long): Set<String>? = network {
        val result = call(token, "core_user_get_course_user_profiles") {
            add("userlist[0][userid]", accountId.toString())
            add("userlist[0][courseid]", courseId.toString())
        } as? JSONArray ?: serviceError()
        val profile = result.objects().firstOrNull { it.optLong("id") == accountId }
        profile?.optJSONArray("roles")?.objects()?.mapTo(HashSet()) { it.optString("shortname") }
    }

    suspend fun courseOutline(token: String, courseId: Long): CourseOutline = network {
        val result = call(token, "core_course_get_contents") {
            add("courseid", courseId.toString())
        } as? JSONArray ?: serviceError()

        parseCourseOutline(result, coursePageUrl(courseId), now())
    }

    suspend fun submission(token: String, accountId: Long, target: SubmissionTarget): SubmissionCheck = network {
        val result = when (target.module) {
            "assign" -> call(token, "mod_assign_get_submission_status") {
                add("assignid", target.instanceId.toString())
            }
            "quiz" -> call(token, "mod_quiz_get_user_attempts") {
                add("quizid", target.instanceId.toString())
                add("status", "all")
            }
            "feedback" -> call(token, "mod_feedback_get_feedback_access_information") {
                add("feedbackid", target.instanceId.toString())
            }
            "questionnaire" -> return@network questionnaireSubmissions(token, accountId, target.courseId)[target]
                ?: SubmissionCheck(SubmissionStatus.UNKNOWN, now())
            else -> return@network SubmissionCheck(SubmissionStatus.UNKNOWN, now())
        } as? JSONObject ?: serviceError()
        val checkedAt = now()
        if ((result.optJSONArray("warnings")?.length() ?: 0) > 0) {
            return@network SubmissionCheck(SubmissionStatus.UNKNOWN, checkedAt)
        }
        when (target.module) {
            "assign" -> result.assignmentSubmission(accountId, checkedAt)
            "quiz" -> result.quizSubmission(checkedAt)
            else -> result.feedbackSubmission(checkedAt)
        }
    }

    suspend fun questionnaireSubmissions(token: String, accountId: Long, courseId: Long): Map<SubmissionTarget, SubmissionCheck> = network {
        val result = call(token, "core_completion_get_activities_completion_status") {
            add("courseid", courseId.toString())
            add("userid", accountId.toString())
        } as? JSONObject ?: serviceError()
        result.questionnaireSubmissions(courseId, now())
    }

    suspend fun quizzes(token: String, courses: List<Course>): AssignmentFeed = network {
        if (courses.isEmpty()) return@network AssignmentFeed(emptyList(), emptySet(), emptySet(), isPartial = false)

        val coursesById = courses.associateBy(Course::id)
        val result = call(token, "mod_quiz_get_quizzes_by_courses") {
            courses.forEachIndexed { index, course -> add("courseids[$index]", course.id.toString()) }
        } as? JSONObject ?: serviceError()
        val quizzes = result.getJSONArray("quizzes").objects().mapNotNull { quiz ->
            val course = coursesById[quiz.getLong("course")] ?: return@mapNotNull null
            // moodle omits timing and instructions when the account cannot view the quiz
            if (!quiz.has("timeclose")) return@mapNotNull null

            Assignment(
                id = quiz.getLong("id"),
                moduleId = quiz.getLong("coursemodule"),
                title = quiz.getString("name"),
                course = course,
                dueAt = quiz.timestamp("timeclose"),
                updatedAt = quiz.timestamp("timemodified"),
                instructionsHtml = quiz.nonBlank("intro").orEmpty(),
                attachments = quiz.moodleAttachments("introfiles"),
                kind = TrackedActivityKind.Quiz,
                opensAt = quiz.timestamp("timeopen"),
            )
        }.distinctBy(Assignment::moduleId)

        result.activityFeed(quizzes, coursesById.keys, coursesById.keys)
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

        val verifiedCourses = groups.mapTo(HashSet()) { it.getLong("id") }.intersect(coursesById.keys)
        result.activityFeed(items, coursesById.keys, verifiedCourses)
    }

    suspend fun calendarSchedules(token: String, courses: List<Course>): List<CalendarSchedule> = network {
        if (courses.isEmpty()) return@network emptyList()
        val result = call(token, "core_calendar_get_calendar_events") {
            courses.forEachIndexed { index, course -> add("events[courseids][$index]", course.id.toString()) }
            add("options[timestart]", "1")
            add("options[siteevents]", "0")
            add("options[userevents]", "1")
            add("options[ignorehidden]", "1")
        } as? JSONObject ?: serviceError()
        if (result.optJSONArray("warnings")?.length()?.let { it > 0 } == true) serviceError()
        val enrolled = courses.mapTo(HashSet(), Course::id)
        val events = result.getJSONArray("events").objects().filter {
            it.optInt("visible", 1) != 0 && it.optBoolean("visible", true)
        }
        val openings = events.filter { it.optString("eventtype") in StudentOpeningEventTypes }
            .groupBy { Triple(it.optLong("courseid"), it.optString("modulename"), it.optLong("instance")) }
        val explicitDeadlines = events.filter { it.optString("eventtype") in StudentDeadlineEventTypes &&
            it.timestamp("timestart") != null
        }.mapTo(HashSet()) { Triple(it.optLong("courseid"), it.optString("modulename"), it.optLong("instance")) }
        val deadlines = events.mapNotNull { event ->
            val module = event.nonBlank("modulename") ?: return@mapNotNull null
            val courseId = event.getLong("courseid")
            // assignments and quizzes use their own endpoints, including the student's overrides
            if (module == "assign" || module == "quiz" || courseId !in enrolled) return@mapNotNull null

            val instanceId = event.optLong("instance")
            val start = event.timestamp("timestart") ?: return@mapNotNull null
            val activity = Triple(courseId, module, instanceId)
            val type = event.optString("eventtype")
            val duration = event.optLong("timeduration")
            val dueAt = when {
                type in StudentDeadlineEventTypes -> start
                type in StudentOpeningEventTypes && duration > 0 && instanceId > 0 && activity !in explicitDeadlines ->
                    runCatching { start.plusSeconds(duration) }.getOrNull() ?: return@mapNotNull null
                else -> return@mapNotNull null
            }
            val opensAt = openings[Triple(courseId, module, instanceId)].orEmpty()
                .mapNotNull { it.timestamp("timestart") }.filter { it <= dueAt }.maxOrNull()
            CalendarSchedule(
                event.getLong("id"), courseId, instanceId, module, event.getString("name"),
                dueAt, event.timestamp("timemodified"), event.nonBlank("description").orEmpty(), opensAt,
            )
        }
        val forumDeadlines = forums(token, courses.map(Course::id)).mapNotNull { forum ->
            val dueAt = forum.timestamp("duedate") ?: forum.timestamp("cutoffdate") ?: return@mapNotNull null
            val courseId = forum.getLong("course")
            if (courseId !in enrolled) return@mapNotNull null
            val forumId = forum.getLong("id")
            val opensAt = openings[Triple(courseId, "forum", forumId)].orEmpty()
                .mapNotNull { it.timestamp("timestart") }.filter { it <= dueAt }.maxOrNull()
            CalendarSchedule(
                forumId, courseId, forumId, "forum", forum.getString("name"), dueAt,
                forum.timestamp("timemodified"), forum.nonBlank("intro").orEmpty(), opensAt, forum.getLong("cmid"),
            )
        }
        val forumsWithDeadline = forumDeadlines.mapTo(HashSet()) { it.courseId to it.instanceId }
        val calendarDeadlines = deadlines.filterNot { event ->
            event.module == "forum" && (event.courseId to event.instanceId) in forumsWithDeadline
        }
        val scheduledDeadlines = (forumDeadlines + calendarDeadlines).distinctBy { event ->
            Triple(event.courseId, event.module to event.instanceId, event.dueAt)
        }
        val scheduledActivities = scheduledDeadlines.mapTo(HashSet()) { event ->
            Triple(event.courseId, event.module, event.instanceId)
        }
        val openingOnly = openings.flatMap { (activity, events) ->
            val (courseId, module, instanceId) = activity
            if (activity in scheduledActivities || courseId !in enrolled || instanceId <= 0 ||
                module.isBlank() || module == "assign" || module == "quiz"
            ) return@flatMap emptyList()
            events.mapNotNull { event ->
                val opensAt = event.timestamp("timestart") ?: return@mapNotNull null
                CalendarSchedule(
                    event.getLong("id"), courseId, instanceId, module, event.getString("name"),
                    null, event.timestamp("timemodified"), event.nonBlank("description").orEmpty(), opensAt,
                )
            }
        }
        scheduledDeadlines + openingOnly
    }

    suspend fun gradeOverview(token: String, accountId: Long, courseIds: Set<Long>? = null): GradeOverview = network {
        if (courseIds?.isEmpty() == true) return@network GradeOverview(emptyMap(), now())

        val result = call(token, "gradereport_overview_get_course_grades") {
            add("userid", accountId.toString())
        } as? JSONObject ?: serviceError()
        if (result.optJSONArray("warnings")?.length()?.let { it > 0 } == true) serviceError()
        val totals = result.getJSONArray("grades").objects().associate { row ->
            row.getLong("courseid") to row.getString("grade")
        }
        val visibleTotals = if (courseIds == null) totals else totals.filterKeys(courseIds::contains)
        GradeOverview(visibleTotals, now())
    }

    suspend fun gradeReport(
        token: String,
        accountId: Long,
        courseId: Long,
        includeCategories: Boolean = true,
    ): CourseGradeReport = network {
        val result = call(token, "gradereport_user_get_grade_items") {
            add("userid", accountId.toString())
            add("courseid", courseId.toString())
        } as? JSONObject ?: serviceError()
        if (result.optJSONArray("warnings")?.length()?.let { it > 0 } == true) serviceError()
        val report = result.getJSONArray("usergrades").objects().firstOrNull { row ->
            row.optLong("userid") == accountId
        } ?: accessDenied()
        val items = report.getJSONArray("gradeitems").objects()
            .filterNot { it.isHiddenGrade() }
            .map { row ->
                val type = row.getString("itemtype")
                val instance = row.optLong("iteminstance").takeIf { it > 0 }
                GradeItem(
                    row.getLong("id"), row.nonBlank("itemname").orEmpty(), type,
                    row.nonBlank("itemmodule").orEmpty(), row.nonBlank("gradeformatted").orEmpty(),
                    row.nonBlank("rangeformatted").orEmpty(), row.nonBlank("percentageformatted").orEmpty(),
                    row.nonBlank("feedback").orEmpty(),
                    row.optLong("categoryid").takeIf { it > 0 },
                    instance.takeIf { type == "category" || type == "course" },
                    activityInstanceId = instance.takeIf { type == "mod" },
                    itemNumber = row.optInt("itemnumber", -1).takeIf { it >= 0 },
                )
            }
        val categorized = items.any { it.type == "category" } || items.mapNotNull(GradeItem::categoryId).distinct().size > 1
        val parsed = CourseGradeReport(items, now(), hasCategoryMetadata = !categorized)
        if (categorized && includeCategories) loadGradeCategories(token, accountId, courseId, parsed) else parsed
    }

    suspend fun loadGradeCategories(
        token: String,
        accountId: Long,
        courseId: Long,
        report: CourseGradeReport,
    ): CourseGradeReport = try {
        val categories = network {
            val table = call(token, "gradereport_user_get_grades_table") {
                add("userid", accountId.toString())
                add("courseid", courseId.toString())
            } as? JSONObject ?: serviceError()
            if (table.optJSONArray("warnings")?.length()?.let { it > 0 } == true) serviceError()
            val rows = table.optJSONArray("tables")?.objects().orEmpty()
                .firstOrNull { it.optLong("userid") == accountId }?.optJSONArray("tabledata") ?: serviceError()
            gradeCategories(rows)
        }
        val hasCategoryMetadata = report.items.asSequence().filter { it.type == "category" }
            .mapNotNull(GradeItem::categoryInstanceId)
            .all { !categories[it]?.name.isNullOrBlank() }
        report.copy(categories = categories, hasCategoryMetadata = hasCategoryMetadata)
    } catch (_: SceleException) {
        // keep the verified grade items if the optional labels are unavailable
        report
    }

    suspend fun siteNewsForum(token: String): SiteNewsForum? = network {
        val forums = forums(token, SITE_COURSE_ID)
        val forum = forums.firstOrNull { it.optString("type") == "news" }
            ?: return@network null
        SiteNewsForum(forum.getLong("id"), forum.optInt("numdiscussions", -1).takeIf { it >= 0 })
    }

    suspend fun announcementPage(token: String, forum: SiteNewsForum, page: Int): AnnouncementPage = network {
        val response = forumDiscussions(token, forum.id, page, ANNOUNCEMENT_PAGE_SIZE, FORUM_SORT_CREATED_DESC)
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

    suspend fun readCourseContent(token: String, request: CourseReadRequest): CourseReading = network {
        when (request) {
            is CourseReadRequest.Forum -> {
                val forum = if (request.page == 0 || request.forumId == null) {
                    forums(token, request.courseId).firstOrNull { it.optLong("cmid") == request.moduleId } ?: accessDenied()
                } else {
                    null
                }
                val forumId = forum?.getLong("id") ?: requireNotNull(request.forumId)
                val result = forumDiscussions(token, forumId, request.page, COURSE_FORUM_PAGE_SIZE)
                val rows = result.getJSONArray("discussions").objects()
                val warnings = result.optJSONArray("warnings")?.objects().orEmpty()
                val hiddenIds = warnings.idsFor("post")
                val total = forum?.optLong("numdiscussions", -1) ?: -1
                val traversed = (request.page.toLong() + 1) * COURSE_FORUM_PAGE_SIZE
                CourseReading.Forum(
                    forumId = forumId,
                    description = forum?.nonBlank("intro").orEmpty(),
                    files = forum?.readerAttachments("introfiles", forumModuleUrl(request.moduleId)).orEmpty(),
                    discussions = rows.filterNot { it.optLong("discussion") in hiddenIds }.map { row ->
                        ForumDiscussion(
                            id = row.getLong("discussion"),
                            subject = row.nonBlank("name") ?: row.getString("subject"),
                            author = row.nonBlank("userfullname"),
                            createdAt = row.timestamp("created"),
                            replyCount = row.optInt("numreplies").coerceAtLeast(0),
                            pinned = row.optBoolean("pinned") || row.optInt("pinned") == 1,
                            locked = row.optBoolean("locked") || row.optInt("locked") == 1,
                        )
                    }.distinctBy(ForumDiscussion::id),
                    hasMore = rows.size + warnings.size >= COURSE_FORUM_PAGE_SIZE && (total < 0 || traversed < total),
                    partial = warnings.any { it.optString("item") != "post" || it.optLong("itemid") <= 0 },
                )
            }
            is CourseReadRequest.Thread -> {
                val result = call(token, "mod_forum_get_discussion_posts") {
                    add("discussionid", request.discussionId.toString())
                    add("sortby", "created")
                    add("sortdirection", "ASC")
                } as? JSONObject ?: serviceError()
                if (result.getLong("courseid") != request.courseId || result.getLong("forumid") != request.forumId) {
                    accessDenied()
                }
                val url = forumThreadUrl(request.discussionId)
                CourseReading.Thread(
                    posts = result.getJSONArray("posts").objects().map { row ->
                        val deleted = row.optBoolean("isdeleted")
                        ForumPost(
                            id = row.getLong("id"),
                            parentId = row.optLong("parentid").takeIf { it > 0 },
                            subject = row.nonBlank("subject").orEmpty(),
                            author = row.optJSONObject("author")?.takeUnless { it.optBoolean("isdeleted") }
                                ?.nonBlank("fullname")?.takeUnless { deleted },
                            createdAt = row.timestamp("timecreated"),
                            modifiedAt = row.timestamp("timemodified"),
                            html = if (deleted) "" else row.nonBlank("message").orEmpty(),
                            files = if (deleted) emptyList() else row.readerAttachments("attachments", url),
                            deleted = deleted,
                            privateReply = row.optBoolean("isprivatereply"),
                        )
                    }.distinctBy(ForumPost::id),
                    partial = (result.optJSONArray("warnings")?.length() ?: 0) > 0,
                )
            }
            is CourseReadRequest.Page -> {
                val result = call(token, "mod_page_get_pages_by_courses") {
                    add("courseids[0]", request.courseId.toString())
                } as? JSONObject ?: serviceError()
                val page = result.getJSONArray("pages").objects()
                    .firstOrNull { it.optLong("coursemodule") == request.moduleId } ?: accessDenied()
                if (!page.has("content")) accessDenied()
                CourseReading.Page(
                    html = page.nonBlank("content").orEmpty(),
                    files = page.readerAttachments("contentfiles", pageModuleUrl(request.moduleId)),
                )
            }
        }
    }

    private suspend fun forums(token: String, courseId: Long): List<JSONObject> = forums(token, listOf(courseId))

    private suspend fun forums(token: String, courseIds: List<Long>): List<JSONObject> {
        val result = call(token, "mod_forum_get_forums_by_courses") {
            courseIds.forEachIndexed { index, courseId -> add("courseids[$index]", courseId.toString()) }
        } as? JSONArray ?: serviceError()
        return result.objects()
    }

    private suspend fun forumDiscussions(
        token: String,
        forumId: Long,
        page: Int,
        pageSize: Int,
        sortOrder: Int? = null,
    ): JSONObject = call(token, "mod_forum_get_forum_discussions") {
        add("forumid", forumId.toString())
        sortOrder?.let { add("sortorder", it.toString()) }
        add("page", page.toString())
        add("perpage", pageSize.toString())
    } as? JSONObject ?: serviceError()

    private fun JSONObject.readerAttachments(key: String, pageUrl: String): List<AssignmentAttachment> =
        moodleAttachments(key).map { it.copy(url = it.url?.let { url -> moodleBrowserUrl(url, pageUrl) }) }

    suspend fun previewImage(token: String, rawUrl: String): PreviewImageResult = withContext(Dispatchers.IO) {
        val url = rawUrl.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?: return@withContext PreviewImageResult.Missing
        val pluginImage = scelePluginImageUrl(rawUrl)
        val authenticatedUrl = pluginImage?.newBuilder()
            ?.encodedPath("/webservice${pluginImage.encodedPath}")
            ?.query(null)
            ?.addQueryParameter("token", token)
            ?.build()
        val publicUrl = if (pluginImage == null) url else url.newBuilder().query(null).build()
        imageSlots.withPermit {
            try {
                val authenticated = authenticatedUrl?.let { downloadPreviewImage(imageClient, it) }
                if (authenticated != null && authenticated != PreviewImageResult.Missing) authenticated
                else downloadPreviewImage(publicImageClient, publicUrl)
            } catch (_: IOException) {
                PreviewImageResult.Unavailable
            } catch (_: SceleException) {
                PreviewImageResult.Unavailable
            }
        }
    }

    private fun HttpUrl.isSceleOrigin(): Boolean =
        scheme == baseUrl.scheme && host == baseUrl.host && port == baseUrl.port

    private suspend fun downloadPreviewImage(http: OkHttpClient, url: HttpUrl): PreviewImageResult {
        if (url.isSceleOrigin()) requestPacing.awaitSlot()
        val request = Request.Builder().url(url).header("Accept", "image/*").build()

        return http.newCall(request).useResponse { response ->
            if (response.request.url.isSceleOrigin()) {
                when (response.code) {
                    429 -> startCooldown(response.header("Retry-After"), SceleFailure.RATE_LIMITED)
                    503 -> startCooldown(response.header("Retry-After"), SceleFailure.SERVICE_BUSY)
                }
            }
            if (response.code in TransientHttpStatuses || response.code == 429) return@useResponse PreviewImageResult.Unavailable
            if (!response.isSuccessful) return@useResponse PreviewImageResult.Missing

            val body = response.body
            val contentType = body.contentType()?.let { "${it.type}/${it.subtype}" }
            if (contentType !in PreviewImageTypes || body.contentLength() > MAX_PREVIEW_IMAGE_BYTES) {
                return@useResponse PreviewImageResult.Missing
            }
            if (body.source().request(MAX_PREVIEW_IMAGE_BYTES + 1)) return@useResponse PreviewImageResult.Missing

            PreviewImageResult.Loaded(PreviewImage(requireNotNull(contentType), body.bytes()))
        }
    }

    private fun JSONObject.activityFeed(
        items: List<Assignment>,
        requestedCourses: Set<Long>,
        verifiedCourses: Set<Long>,
    ): AssignmentFeed {
        val warnings = optJSONArray("warnings")?.objects().orEmpty()
        val blockedCourses = warnings.idsFor("course")
        val unscopedWarning = warnings.any {
            val item = it.optString("item")
            (item != "course" && item != "module") || it.optLong("itemid") <= 0
        }

        return AssignmentFeed(
            items = items,
            verifiedCourseIds = if (unscopedWarning) emptySet() else verifiedCourses - blockedCourses,
            inaccessibleModuleIds = warnings.idsFor("module"),
            isPartial = unscopedWarning || blockedCourses.isNotEmpty() || verifiedCourses != requestedCourses,
        )
    }

    private fun List<JSONObject>.idsFor(item: String): Set<Long> = mapNotNullTo(HashSet()) { warning ->
        warning.optLong("itemid").takeIf { it > 0 && warning.optString("item") == item }
    }

    private fun JSONObject.assignment(course: Course): Assignment = Assignment(
        id = getLong("id"),
        moduleId = getLong("cmid"),
        title = getString("name"),
        course = course,
        dueAt = timestamp("duedate") ?: timestamp("cutoffdate"),
        opensAt = timestamp("allowsubmissionsfromdate"),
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

    private fun JSONObject.isHiddenGrade(): Boolean =
        optBoolean("gradeishidden") || optInt("gradeishidden") == 1 ||
            optBoolean("gradehiddenbydate") || optInt("gradehiddenbydate") == 1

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
        try {
            executeRequest(operation, url, form, canRetry = true)
        } catch (error: IOException) {
            if (error is SSLException) throw error

            retryRequest(operation, url, form)
        } catch (_: RetryableResponse) {
            retryRequest(operation, url, form)
        }
    }

    private suspend fun retryRequest(operation: String, url: HttpUrl, form: FormBody): Any {
        coroutineContext.ensureActive()
        diagnostic?.invoke("$operation retrying once on a fresh connection")
        delay(TRANSIENT_RETRY_DELAY_MS)
        client.connectionPool.evictAll()
        return executeRequest(operation, url, form, canRetry = false)
    }

    private class RetryableResponse : Exception()

    private suspend fun executeRequest(operation: String, url: HttpUrl, form: FormBody, canRetry: Boolean): Any {
        requestPacing.awaitSlot()
        val progress = RequestProgress()
        val started = TimeSource.Monotonic.markNow()
        val request = Request.Builder().url(url).post(form).tag(RequestProgress::class.java, progress).build()

        try {
            return client.newCall(request).useResponse { response ->
                diagnostic?.invoke("$operation HTTP ${response.code} in ${started.elapsedNow().inWholeMilliseconds} ms")
                readResponse(operation, response, canRetry)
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

    private suspend fun <T> Call.useResponse(read: suspend (Response) -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) this@useResponse.cancel()
            }
        }

        try {
            execute().use { read(it) }
        } finally {
            finished.set(true)
            cancellation.cancel()
        }
    }

    private suspend fun readResponse(operation: String, response: Response, canRetry: Boolean): Any {
        val retryAfter = response.header("Retry-After")
        if (response.code in TransientHttpStatuses && canRetry && retryAfter.isNullOrBlank()) {
            throw RetryableResponse()
        }
        when (response.code) {
            401 -> throw SceleException(
                if (operation == LOGIN_OPERATION) SceleFailure.CREDENTIALS else SceleFailure.SESSION_EXPIRED,
            )
            403 -> throw SceleException(SceleFailure.ACCESS_DENIED)
            429 -> startCooldown(retryAfter, SceleFailure.RATE_LIMITED)
            502, 503, 504 -> startCooldown(retryAfter, SceleFailure.SERVICE_BUSY)
            in TransientHttpStatuses -> if (!retryAfter.isNullOrBlank()) {
                startCooldown(retryAfter, SceleFailure.SERVICE_BUSY)
            }
        }
        if (!response.isSuccessful) serviceError()

        val result = try {
            val parser = JSONTokener(response.body.string())
            val payload = parser.nextValue()
            if ((payload !is JSONObject && payload !is JSONArray) || parser.nextClean() != '\u0000') {
                throw JSONException("Expected a Moodle JSON object or array")
            }
            payload
        } catch (error: JSONException) {
            diagnostic?.invoke("$operation returned a non-JSON response")
            if (canRetry) throw RetryableResponse()
            throw error
        }
        if (result !is JSONObject || (!result.has("exception") && !result.has("errorcode"))) return result

        val failure = when (result.optString("errorcode")) {
            "invalidlogin", "invalidcredentials" -> SceleFailure.CREDENTIALS
            "invalidtoken", "invalidtokenexpired" -> SceleFailure.SESSION_EXPIRED
            "accessexception", "servicenotavailable", "enrolmentrequired",
            "webserviceaccessusercannotuse", "cannotviewdiscussion", "cannotviewpost",
            "invaliddiscussionid", "invalidrecord" -> SceleFailure.ACCESS_DENIED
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

    private suspend fun startCooldown(retryAfter: String?, failure: SceleFailure): Nothing {
        val receivedAt = now()
        val value = retryAfter?.trim()
        val retryAt = value?.toLongOrNull()?.takeIf { it >= 0 }?.let { seconds ->
            runCatching { receivedAt.plusSeconds(seconds) }.getOrNull()
        } ?: value?.let { date ->
            runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
        }
        val until = retryAt?.let { maxOf(it, receivedAt.plusSeconds(1)) }
            ?: receivedAt.plusSeconds(
                if (failure == SceleFailure.RATE_LIMITED) DEFAULT_RETRY_DELAY_SECONDS else CACHE_LIFETIME_SECONDS,
            )
        val cooldown = requestPacing.recordCooldown(ServerCooldown(failure, until))
        throw SceleException(cooldown.failure, cooldown.until)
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

    private fun accessDenied(): Nothing = throw SceleException(SceleFailure.ACCESS_DENIED)

    private fun serviceError(): Nothing = throw SceleException(SceleFailure.SERVICE)
}
