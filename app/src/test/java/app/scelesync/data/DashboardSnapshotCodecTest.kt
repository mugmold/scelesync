package app.scelesync.data

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardSnapshotCodecTest {
    private val timestamp = Instant.parse("2026-12-17T09:00:00Z")
    private val course = Course(12, "Course", "CO")
    private val assignment = Assignment(
        20, 100, "Assignment", course, timestamp, null, "<p>Instructions</p>", emptyList(),
    )
    private val latest = Announcement(2, "Latest", timestamp, "<p>Announcement</p>", emptyList())
    private val older = latest.copy(id = 1, title = "Older")
    private val report = CourseGradeReport(emptyList(), timestamp)
    private val saved = DashboardSnapshot(
        account = Account(27, "Student"),
        courses = listOf(course),
        assignments = listOf(assignment),
        syncedAt = timestamp,
        partial = false,
        news = AnnouncementArchive()
            .refresh(SiteNewsForum(5, 21), AnnouncementPage(listOf(latest), emptySet(), false, true))
            .append(AnnouncementPage(listOf(older), emptySet(), false, false)),
        announcementsSyncedAt = timestamp,
        dashboardSyncedAt = timestamp,
        courseOutlines = mapOf(course.id to CourseOutline(emptyList(), timestamp)),
        calendarSchedules = listOf(CalendarSchedule(14, course.id, 65, "forum", "Discussion", timestamp, null, "")),
        gradeOverview = GradeOverview(mapOf(course.id to "90"), timestamp),
        gradeReports = mapOf(course.id to report),
    )

    @Test
    fun accountCacheIsReadableAfterLoginAndRejectsAnotherAccount() {
        val payload = DashboardSnapshotCodec.encodeAccount(saved)

        assertEquals(saved.copy(news = saved.news.firstPageOnly()), DashboardSnapshotCodec.decodeAccount(saved.account.id, payload))
        assertNull(DashboardSnapshotCodec.decodeAccount(saved.account.id + 1, payload))
        assertNull(DashboardSnapshotCodec.decode("new-session", payload))
    }

    @Test
    fun reopensTheFirstAnnouncementPageAndKeepsOtherOfflineContent() {
        val loaded = decode(savedJson())

        assertEquals(saved.copy(news = saved.news.firstPageOnly()), loaded)
        assertEquals(listOf(latest), loaded.news.items)
        assertEquals(1, loaded.news.nextPage)
        assertNull(DashboardSnapshotCodec.decode("another-session", savedJson().toString().encodeToByteArray()))
    }

    @Test
    fun legacySyncTimestampDoesNotClaimAllListsWereChecked() {
        val legacy = savedJson().apply {
            remove("allListsSyncedAt")
            put("dashboardSyncedAt", timestamp.epochSecond)
        }
        val loaded = decode(legacy)

        assertNull(loaded.dashboardSyncedAt)
        assertEquals(timestamp, loaded.syncedAt)
        assertEquals(timestamp, loaded.announcementsSyncedAt)
    }

    @Test
    fun readsTheDashboardFieldsFromBeforeOutlinesSchedulesAndGradesWereAdded() {
        val legacy = savedJson().apply {
            listOf("courseOutlines", "calendarSchedules", "gradeOverview", "gradeReports").forEach { remove(it) }
            getJSONArray("assignments").getJSONObject(0).remove("kind")
        }
        val loaded = decode(legacy)

        assertEquals(listOf(assignment), loaded.assignments)
        assertEquals(timestamp, loaded.syncedAt)
        assertTrue(loaded.courseOutlines.isEmpty())
        assertTrue(loaded.gradeReports.isEmpty())
    }

    @Test
    fun recoversOtherSectionsWhenTheGradeOverviewCannotBeRead() {
        val broken = savedJson().apply {
            getJSONObject("gradeOverview").getJSONObject("totals").put("invalid-course-id", "90")
        }
        val loaded = decode(broken)

        assertNull(loaded.gradeOverview)
        assertEquals(saved.gradeReports, loaded.gradeReports)
        assertEquals(saved.assignments, loaded.assignments)
        assertEquals(listOf(latest), loaded.news.items)
    }

    @Test
    fun skipsCachedDeadlinesWhenTheOutlineRestrictionsCannotBeRead() {
        val broken = savedJson().apply {
            getJSONArray("courseOutlines").getJSONObject(0).put("restrictedModules", "invalid")
        }
        val loaded = decode(broken)

        assertTrue(loaded.assignments.isEmpty())
        assertTrue(loaded.calendarSchedules.isEmpty())
        assertTrue(loaded.partial)
        assertNull(loaded.syncedAt)
        assertEquals(listOf(latest), loaded.news.items)
        assertEquals(saved.gradeReports, loaded.gradeReports)
    }

    private fun savedJson() = JSONObject(DashboardSnapshotCodec.encode("test-session", saved).decodeToString())

    private fun decode(json: JSONObject) =
        requireNotNull(DashboardSnapshotCodec.decode("test-session", json.toString().encodeToByteArray()))
}
