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
    fun backgroundFirstPageKeepsLoadedAnnouncementsWhenItsOrderIsUnchanged() {
        val current = saved.news
        val page = current.firstPageOnly().copy(items = listOf(latest.copy(title = "Updated")))
        val merged = current.withSyncedFirstPage(page)

        assertEquals(listOf("Updated", older.title), merged.items.map { it.title })
        assertEquals(current.nextPage, merged.nextPage)
        val changed = page.refresh(requireNotNull(page.forum),
            AnnouncementPage(listOf(latest.copy(id = 3)), emptySet(), partial = false, hasMore = true))
        assertEquals(listOf(3L), current.withSyncedFirstPage(changed).items.map { it.id })
    }

    @Test
    fun preservesAnIncompleteFullSyncAlongsideThePreviousSuccessfulTime() {
        val breakdown = SyncBreakdown(
            deadlines = SyncSectionStatus.Updated, courses = SyncSectionStatus.Partial,
            announcements = SyncSectionStatus.Failed, grades = SyncSectionStatus.NotChecked,
        )
        val failed = saved.copy(lastFullSyncFailed = true, syncBreakdown = breakdown)
        val restored = DashboardSnapshotCodec.decodeAccount(saved.account.id, DashboardSnapshotCodec.encodeAccount(failed))

        assertEquals(true, restored?.lastFullSyncFailed)
        assertEquals(breakdown, restored?.syncBreakdown)
        assertEquals(saved.dashboardSyncedAt, restored?.dashboardSyncedAt)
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

    @Test
    fun keepsTheLatestEffectiveDueDateChangeAcrossCacheRestore() {
        val extended = timestamp.plusSeconds(3600)
        val target = assignment.submissionTarget
        val updated = saved.copy(
            submissions = mapOf(target to SubmissionCheck(SubmissionStatus.NOT_SUBMITTED, timestamp, extensionDue = extended)),
        ).withDueDateChangesFrom(saved, timestamp)
        val change = DueDateChange(timestamp, extended, timestamp)

        assertEquals(mapOf("activity-100" to change), updated.dueDateChanges)
        assertEquals(updated.dueDateChanges, decode(JSONObject(DashboardSnapshotCodec.encode("test-session", updated).decodeToString())).dueDateChanges)
        assertTrue(change.appliesTo(extended, timestamp.plusSeconds(86_400)))
        assertTrue(!change.appliesTo(extended, timestamp.plusSeconds(30 * 86_400L)))

        val reverted = updated.copy(submissions = emptyMap()).withDueDateChangesFrom(updated, timestamp.plusSeconds(60))
        assertEquals(DueDateChange(extended, timestamp, timestamp.plusSeconds(60)), reverted.dueDateChanges["activity-100"])
        assertTrue(reverted.copy(assignments = emptyList()).withDueDateChangesFrom(reverted, timestamp).dueDateChanges.isEmpty())
    }

    @Test
    fun usesTheSameCalendarEventWhenMoodleAddsTheModuleId() {
        val previous = saved.calendarSchedules.single()
        val later = timestamp.plusSeconds(7200)
        val changed = saved.copy(calendarSchedules = listOf(previous.copy(moduleId = 21, dueAt = later)))
            .withDueDateChangesFrom(saved, timestamp)

        assertEquals(mapOf("calendar-21-14" to DueDateChange(timestamp, later, timestamp)), changed.dueDateChanges)
    }

    @Test
    fun calendarRowsWithTheSameNumericIdKeepIndependentDeadlineChanges() {
        val forum = saved.calendarSchedules.single().copy(moduleId = 21)
        val feedback = forum.copy(module = "feedback", instanceId = 7, moduleId = null, dueAt = timestamp.plusSeconds(3600))
        val before = saved.copy(calendarSchedules = listOf(forum, feedback))
        val later = timestamp.plusSeconds(7200)

        val updated = before.copy(calendarSchedules = listOf(forum.copy(dueAt = later), feedback))
            .withDueDateChangesFrom(before, timestamp)

        assertEquals(mapOf("calendar-21-14" to DueDateChange(timestamp, later, timestamp)), updated.dueDateChanges)
        val refreshed = updated.copy(calendarSchedules = listOf(feedback, forum.copy(dueAt = later)))
            .withDueDateChangesFrom(updated, timestamp.plusSeconds(1))
        assertEquals(updated.dueDateChanges, refreshed.dueDateChanges)
    }

    private fun savedJson() = JSONObject(DashboardSnapshotCodec.encode("test-session", saved).decodeToString())

    private fun decode(json: JSONObject) =
        requireNotNull(DashboardSnapshotCodec.decode("test-session", json.toString().encodeToByteArray()))
}
