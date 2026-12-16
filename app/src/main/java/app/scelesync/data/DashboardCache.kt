package app.scelesync.data

import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class DashboardSnapshot(
    val account: Account,
    val courses: List<Course>,
    val assignments: List<Assignment>,
    val syncedAt: Instant?,
    val partial: Boolean,
    val news: AnnouncementArchive = AnnouncementArchive(),
    val announcementsSyncedAt: Instant? = null,
    val dashboardSyncedAt: Instant? = null,
    val courseOutlines: Map<Long, CourseOutline> = emptyMap(),
    val calendarSchedules: List<CalendarSchedule> = emptyList(),
    val gradeOverview: GradeOverview? = null,
    val gradeReports: Map<Long, CourseGradeReport> = emptyMap(),
)

internal class DashboardCache(noBackupDirectory: File) {
    private val file = EncryptedFile(File(noBackupDirectory, "scele-dashboard"))

    suspend fun read(token: String): DashboardSnapshot? = withContext(Dispatchers.IO) {
        val bytes = file.read() ?: return@withContext null
        try {
            JSONObject(bytes.decodeToString()).toSnapshot(token)
        } catch (_: JSONException) {
            throw LocalStorageException()
        }
    }

    suspend fun write(token: String, snapshot: DashboardSnapshot): Unit = withContext(Dispatchers.IO) {
        val json = JSONObject()
            .put("version", 1)
            .put("session", fingerprint(token))
            .put("userId", snapshot.account.id)
            .put("name", snapshot.account.name)
            .put("syncedAt", snapshot.syncedAt?.epochSecond)
            .put("partial", snapshot.partial)
            .put("announcementsSyncedAt", snapshot.announcementsSyncedAt?.epochSecond)
            .put("dashboardSyncedAt", snapshot.dashboardSyncedAt?.epochSecond)
            .put("courses", JSONArray().apply {
                snapshot.courses.forEach { course ->
                    put(JSONObject().put("id", course.id).put("title", course.title).put("code", course.code))
                }
            })
            .put("assignments", JSONArray().apply {
                snapshot.assignments.forEach { put(it.toJson()) }
            })
            .put("news", snapshot.news.toJson())
            .put("courseOutlines", JSONArray(snapshot.courseOutlines.map { (id, outline) ->
                outline.toJson().put("courseId", id)
            }))
            .put("calendarSchedules", JSONArray(snapshot.calendarSchedules.map(CalendarSchedule::toJson)))
            .put("gradeOverview", snapshot.gradeOverview?.toJson())
            .put("gradeReports", JSONArray(snapshot.gradeReports.map { (courseId, report) ->
                report.toJson().put("courseId", courseId)
            }))
        file.write(json.toString().encodeToByteArray())
    }

    suspend fun clear() = file.clear()

    private fun JSONObject.toSnapshot(token: String): DashboardSnapshot? {
        if (optInt("version") != 1 || optString("session") != fingerprint(token)) return null
        val courses = getJSONArray("courses").objects().map {
            Course(it.getLong("id"), it.getString("title"), it.getString("code"))
        }
        val courseIndex = courses.associateBy(Course::id)
        val assignments = getJSONArray("assignments").objects().mapNotNull { data ->
            courseIndex[data.getLong("courseId")]?.let { data.toAssignment(it) }
        }
        return DashboardSnapshot(
            account = Account(getLong("userId"), getString("name")),
            courses = courses,
            assignments = assignments,
            syncedAt = epoch("syncedAt"),
            partial = getBoolean("partial"),
            news = optJSONObject("news")?.toNewsArchive() ?: AnnouncementArchive(
                items = optJSONArray("announcements")?.let { legacy ->
                    List(minOf(legacy.length(), ANNOUNCEMENT_PAGE_SIZE)) { legacy.getJSONObject(it).toAnnouncement() }
                }.orEmpty(),
            ),
            announcementsSyncedAt = epoch("announcementsSyncedAt"),
            dashboardSyncedAt = epoch("dashboardSyncedAt"),
            courseOutlines = optJSONArray("courseOutlines")?.objects().orEmpty().associate { outline ->
                val id = outline.getLong("courseId")
                id to CourseOutline(
                    parseCourseSections(outline.getJSONArray("sections"), coursePageUrl(id)),
                    Instant.ofEpochSecond(outline.getLong("syncedAt")),
                )
            }.filterKeys { it in courseIndex },
            calendarSchedules = optJSONArray("calendarSchedules")?.objects().orEmpty()
                .map(JSONObject::toCalendarSchedule).filter { it.courseId in courseIndex },
            gradeOverview = optJSONObject("gradeOverview")?.toGradeOverview(),
            gradeReports = optJSONArray("gradeReports")?.objects().orEmpty().associate {
                it.getLong("courseId") to it.toCourseGradeReport()
            }.filterKeys { it in courseIndex },
        )
    }

    private fun Assignment.toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("moduleId", moduleId)
        .put("courseId", course.id)
        .put("title", title)
        .put("dueAt", dueAt?.epochSecond)
        .put("updatedAt", updatedAt?.epochSecond)
        .put("instructionsHtml", instructionsHtml)
        .put("attachments", attachments.toJson())
        .put("kind", kind.name)
        .put("opensAt", opensAt?.epochSecond)

    private fun JSONObject.toAssignment(course: Course): Assignment = Assignment(
        id = getLong("id"),
        moduleId = getLong("moduleId"),
        course = course,
        title = getString("title"),
        dueAt = epoch("dueAt"),
        updatedAt = epoch("updatedAt"),
        instructionsHtml = getString("instructionsHtml"),
        attachments = attachments(),
        kind = TrackedActivityKind.entries.firstOrNull { it.name == optString("kind") }
            ?: TrackedActivityKind.Assignment,
        opensAt = epoch("opensAt"),
    )

    private fun Announcement.toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("publishedAt", publishedAt?.epochSecond)
        .put("contentHtml", contentHtml)
        .put("attachments", attachments.toJson())

    private fun JSONObject.toAnnouncement(): Announcement = Announcement(
        id = getLong("id"),
        title = getString("title"),
        publishedAt = epoch("publishedAt"),
        contentHtml = getString("contentHtml"),
        attachments = attachments(),
    )

    private fun AnnouncementArchive.toJson(): JSONObject = JSONObject()
        .put("forumId", forum?.id)
        .put("forumTotal", forum?.total)
        .put("nextPage", nextPage)
        .put("partial", partial)
        .put("firstPageHasMore", firstPageHasMore)
        .put("firstPagePartial", firstPagePartial)
        .put("firstPage", JSONArray(firstPageIds))
        .put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })

    private fun JSONObject.toNewsArchive(): AnnouncementArchive {
        val firstPage = getJSONArray("firstPage")
        val forum = optLong("forumId").takeIf { it > 0 }?.let { SiteNewsForum(it, optionalInt("forumTotal")) }
        val savedCursor = optionalInt("nextPage")
        return AnnouncementArchive(
            items = getJSONArray("items").objects().map { it.toAnnouncement() },
            forum = forum,
            firstPageIds = List(firstPage.length()) { firstPage.getLong(it) },
            nextPage = savedCursor,
            partial = optBoolean("partial"),
            firstPageHasMore = optBoolean(
                "firstPageHasMore",
                savedCursor != null || (forum?.total ?: 0) > firstPage.length(),
            ),
            firstPagePartial = optBoolean("firstPagePartial", optBoolean("partial")),
        )
    }

    private fun JSONObject.optionalInt(key: String): Int? = if (isNull(key)) null else getInt(key)

    private fun List<AssignmentAttachment>.toJson(): JSONArray = JSONArray().also { json ->
        forEach { json.put(JSONObject().put("name", it.name).put("url", it.url)) }
    }

    private fun JSONObject.attachments(): List<AssignmentAttachment> =
        getJSONArray("attachments").objects().map {
            AssignmentAttachment(it.getString("name"), it.opt("url") as? String)
        }

    private fun JSONObject.epoch(key: String): Instant? =
        if (isNull(key)) null else Instant.ofEpochSecond(getLong(key))

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun fingerprint(token: String): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(token.encodeToByteArray()),
    )
}
