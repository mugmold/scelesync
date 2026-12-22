package app.scelesync.data

import java.io.File
import java.security.MessageDigest
import java.time.DateTimeException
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
    val lastFullSyncFailed: Boolean = false,
    val syncBreakdown: SyncBreakdown? = null,
    val courseOutlines: Map<Long, CourseOutline> = emptyMap(),
    val calendarSchedules: List<CalendarSchedule> = emptyList(),
    val gradeOverview: GradeOverview? = null,
    val gradeReports: Map<Long, CourseGradeReport> = emptyMap(),
    val submissions: Map<SubmissionTarget, SubmissionCheck> = emptyMap(),
    val dueDateChanges: Map<String, DueDateChange> = emptyMap(),
)

internal class DashboardCache(private val noBackupDirectory: File, private val onChange: (Long) -> Unit = {}) {
    private val legacy = EncryptedFile(File(noBackupDirectory, "scele-dashboard"))

    suspend fun read(session: StoredSession): DashboardSnapshot? = withContext(Dispatchers.IO) {
        val id = session.accountId
        if (id != null) {
            accountFile(id).read()?.let { bytes ->
                DashboardSnapshotCodec.decodeAccount(id, bytes)?.let { return@withContext it }
            }
        }
        legacy.read()?.let { DashboardSnapshotCodec.decode(session.token, it) }
            ?.takeIf { id == null || it.account.id == id }
    }

    suspend fun write(snapshot: DashboardSnapshot): Unit = withContext(Dispatchers.IO) {
        val id = snapshot.account.id
        accountFile(id).write(DashboardSnapshotCodec.encodeAccount(snapshot))
        onChange(id)
    }

    private fun accountFile(id: Long) = EncryptedFile(File(noBackupDirectory, "scele-dashboard-$id"))
}

internal object DashboardSnapshotCodec {
    fun encodeAccount(snapshot: DashboardSnapshot): ByteArray = encode("scele-account:${snapshot.account.id}", snapshot)

    fun decodeAccount(id: Long, bytes: ByteArray): DashboardSnapshot? =
        decode("scele-account:$id", bytes)?.takeIf { it.account.id == id }

    fun encode(token: String, snapshot: DashboardSnapshot): ByteArray {
        val json = JSONObject()
            .put("version", 1)
            .put("session", fingerprint(token))
            .put("userId", snapshot.account.id)
            .put("name", snapshot.account.name)
            .put("syncedAt", snapshot.syncedAt?.epochSecond)
            .put("partial", snapshot.partial)
            .put("announcementsSyncedAt", snapshot.announcementsSyncedAt?.epochSecond)
            .put("allListsSyncedAt", snapshot.dashboardSyncedAt?.epochSecond)
            .put("lastFullSyncFailed", snapshot.lastFullSyncFailed)
            .put("syncBreakdown", snapshot.syncBreakdown?.let {
                JSONObject().put("deadlines", it.deadlines.name).put("courses", it.courses.name)
                    .put("announcements", it.announcements.name).put("grades", it.grades.name)
            })
            .put("courses", JSONArray().apply {
                snapshot.courses.forEach { course ->
                    put(JSONObject().put("id", course.id).put("title", course.title).put("code", course.code)
                        .put("isTeaching", course.isTeaching).put("roleRefreshAt", course.roleRefreshAt?.epochSecond)
                        .put("roleVerified", course.roleVerified))
                }
            })
            .put("assignments", JSONArray().apply {
                snapshot.assignments.forEach { put(it.toJson()) }
            })
            .put("news", snapshot.news.firstPageOnly().toJson())
            .put("courseOutlines", JSONArray(snapshot.courseOutlines.map { (id, outline) ->
                outline.toJson().put("courseId", id)
            }))
            .put("calendarSchedules", JSONArray(snapshot.calendarSchedules.map(CalendarSchedule::toJson)))
            .put("gradeOverview", snapshot.gradeOverview?.toJson())
            .put("gradeReports", JSONArray(snapshot.gradeReports.map { (courseId, report) ->
                report.toJson().put("courseId", courseId)
            }))
            .put("dueDateChanges", JSONArray(snapshot.dueDateChanges.map { (key, change) ->
                JSONObject().put("key", key).put("previous", change.previous.epochSecond)
                    .put("current", change.current.epochSecond).put("seenAt", change.seenAt.epochSecond)
            }))
            .put("submissions", JSONArray(snapshot.submissions.map { (target, check) ->
                JSONObject().put("course", target.courseId).put("module", target.module).put("instance", target.instanceId)
                    .put("status", check.status.name).put("checkedAt", check.checkedAt.epochSecond)
                    .put("canRemind", check.canRemind).put("extensionDue", check.extensionDue?.epochSecond)
                    .put("verified", check.verified)
            }))
        return json.toString().encodeToByteArray()
    }

    fun decode(token: String, bytes: ByteArray): DashboardSnapshot? = readSection {
        JSONObject(bytes.decodeToString()).toSnapshot(token)
    }

    private fun JSONObject.toSnapshot(token: String): DashboardSnapshot? {
        if (optInt("version") != 1 || optString("session") != fingerprint(token)) return null
        val courses = getJSONArray("courses").objects().map {
            val teaching = it.optBoolean("isTeaching")
            val roleRefresh = if (it.has("roleVerified") || teaching) it.epoch("roleRefreshAt") else null
            Course(
                it.getLong("id"), it.getString("title"), it.getString("code"), teaching,
                roleRefresh, it.optBoolean("roleVerified", teaching),
            )
        }
        val courseIndex = courses.associateBy(Course::id)
        val outlines = readSection {
            optionalArray("courseOutlines").objects().associate { outline ->
                val id = outline.getLong("courseId")
                id to outline.toCourseOutline(coursePageUrl(id))
            }.filterKeys { it in courseIndex }
        }
        val assignments = readSection {
            getJSONArray("assignments").objects().mapNotNull { data ->
                courseIndex[data.getLong("courseId")]?.let { data.toAssignment(it) }
            }
        }
        val calendar = readSection {
            optionalArray("calendarSchedules").objects().map(JSONObject::toCalendarSchedule)
                .filter { it.courseId in courseIndex }
        }
        val news = readSection {
            if (isNull("news")) {
                val legacy = optionalArray("announcements")
                AnnouncementArchive(items = List(minOf(legacy.length(), ANNOUNCEMENT_PAGE_SIZE)) {
                    legacy.getJSONObject(it).toAnnouncement()
                })
            } else getJSONObject("news").toNewsArchive().firstPageOnly()
        }
        val workComplete = outlines != null && assignments != null && calendar != null
        val gradeReports = optJSONArray("gradeReports") ?: JSONArray()
        return DashboardSnapshot(
            account = Account(getLong("userId"), getString("name")),
            courses = courses,
            assignments = if (outlines != null) assignments.orEmpty() else emptyList(),
            syncedAt = if (workComplete) readSection { epoch("syncedAt") } else null,
            partial = optBoolean("partial") || !workComplete,
            news = news ?: AnnouncementArchive(),
            announcementsSyncedAt = if (news != null) readSection { epoch("announcementsSyncedAt") } else null,
            dashboardSyncedAt = if (workComplete && news != null) readSection { epoch("allListsSyncedAt") } else null,
            lastFullSyncFailed = optBoolean("lastFullSyncFailed"),
            syncBreakdown = optJSONObject("syncBreakdown")?.let {
                SyncBreakdown(it.syncStatus("deadlines"), it.syncStatus("courses"), it.syncStatus("announcements"), it.syncStatus("grades"))
            },
            courseOutlines = outlines.orEmpty(),
            calendarSchedules = if (outlines != null) calendar.orEmpty() else emptyList(),
            gradeOverview = readSection { optJSONObject("gradeOverview")?.toGradeOverview() },
            gradeReports = buildMap {
                for (index in 0 until gradeReports.length()) {
                    val row = gradeReports.optJSONObject(index) ?: continue
                    val id = row.optLong("courseId")
                    if (id !in courseIndex) continue
                    readSection { row.toCourseGradeReport() }?.let { put(id, it) }
                }
            },
            dueDateChanges = readSection {
                optionalArray("dueDateChanges").objects().associate { row ->
                    row.getString("key") to DueDateChange(
                        Instant.ofEpochSecond(row.getLong("previous")),
                        Instant.ofEpochSecond(row.getLong("current")),
                        Instant.ofEpochSecond(row.getLong("seenAt")),
                    )
                }
            }.orEmpty(),
            submissions = readSection {
                optionalArray("submissions").objects().mapNotNull { row ->
                    val course = row.getLong("course")
                    if (course !in courseIndex) return@mapNotNull null
                    val status = SubmissionStatus.entries.firstOrNull { it.name == row.optString("status") }
                        ?: return@mapNotNull null
                    SubmissionTarget(course, row.getString("module"), row.getLong("instance")) to SubmissionCheck(
                        status, Instant.ofEpochSecond(row.getLong("checkedAt")), row.optBoolean("canRemind"),
                        row.epoch("extensionDue"),
                        row.optBoolean("verified", status != SubmissionStatus.UNKNOWN),
                    )
                }.toMap()
            }.orEmpty(),
        )
    }

    private fun JSONObject.syncStatus(key: String): SyncSectionStatus =
        SyncSectionStatus.entries.firstOrNull { it.name == optString(key) } ?: SyncSectionStatus.NotChecked

    private fun JSONObject.optionalArray(key: String): JSONArray = if (isNull(key)) JSONArray() else getJSONArray(key)

    private inline fun <T> readSection(parse: () -> T): T? = try {
        parse()
    } catch (_: JSONException) {
        null
    } catch (_: DateTimeException) {
        null
    } catch (_: NumberFormatException) {
        null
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
