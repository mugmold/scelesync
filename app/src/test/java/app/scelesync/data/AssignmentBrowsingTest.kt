package app.scelesync.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssignmentBrowsingTest {
    private val now = Instant.parse("2026-12-13T12:00:00Z")
    private val jakarta = ZoneId.of("Asia/Jakarta")
    private val course = Course(1, "Basis Data", "BD")

    @Test
    fun upcomingShowsTheNearestDeadlineFirstAndSkipsUndatedWork() {
        val items = listOf(
            item(1, "2026-12-15T00:00:00Z"),
            item(2, "2026-12-13T11:59:59Z"),
            item(3, null),
            item(4, "2026-12-13T12:00:00Z"),
        )
        val upcoming = AssignmentFilters(DateRange.UPCOMING)
        assertEquals(listOf(4L, 1L), items.filterAndSort(upcoming, true, now, jakarta).map(Assignment::id))
        val all = AssignmentFilters(DateRange.ALL_DATES, AssignmentSort.LATEST_DEADLINE)
        assertEquals(listOf(1L, 4L, 2L, 3L), items.filterAndSort(all, false, now, jakarta).map(Assignment::id))
        assertEquals(listOf(1L, 4L, 2L), items.filterAndSort(all, true, now, jakarta).map(Assignment::id))
    }

    @Test
    fun defaultCoversFiveDaysBackAndFourteenDaysAheadInTheDeviceTimeZone() {
        val items = listOf(
            item(1, "2026-12-08T11:59:59Z"),
            item(2, "2026-12-08T12:00:00Z"),
            item(3, "2026-12-13T11:59:59Z"),
            item(4, "2026-12-13T12:00:00Z"),
            item(5, "2026-12-27T12:00:00Z"),
            item(6, "2026-12-27T12:00:01Z"),
            item(7, null),
        )
        assertEquals(listOf(2L, 3L, 4L, 5L), items.filterAndSort(AssignmentFilters(), true, now, jakarta).map(Assignment::id))
        val upcoming = AssignmentFilters(DateRange.UPCOMING)
        assertEquals(listOf(4L, 5L), items.filterAndSort(upcoming, true, now, jakarta).map(Assignment::id))
    }

    @Test
    fun homeShowsOnlyTheTwoMostRecentPassedAndThreeNearestUpcomingDeadlines() {
        val items = listOf(
            item(7, "2026-12-16T00:00:00Z"),
            item(1, "2026-12-11T12:00:00Z"),
            item(4, "2026-12-13T12:00:00Z"),
            item(2, "2026-12-12T12:00:00Z"),
            item(6, "2026-12-15T00:00:00Z"),
            item(3, "2026-12-13T11:59:59Z"),
            item(5, "2026-12-14T00:00:00Z"),
        )
        val deadlines = courseDeadlines(listOf(course), items, emptyList(), emptyMap())
        val recent = deadlines.filterAndSort(AssignmentFilters(), now, jakarta)
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), recent.recentDeadlineRows(now).map { it.assignment?.id })
        assertEquals(listOf(2L, 3L), recent.take(3).recentDeadlineRows(now).map { it.assignment?.id })
    }

    @Test
    fun customRangeIncludesTheEntireEndDateInJakarta() {
        val items = listOf(
            item(1, "2026-12-12T16:59:59Z"),
            item(2, "2026-12-12T17:00:00Z"),
            item(3, "2026-12-13T16:59:59Z"),
            item(4, "2026-12-13T17:00:00Z"),
        )
        val date = LocalDate.of(2026, 12, 13)
        val custom = AssignmentFilters(DateRange.CUSTOM, customWindow = DateWindow(date, date))
        assertEquals(listOf(2L, 3L), items.filterAndSort(custom, true, now, jakarta).map(Assignment::id))
        val nextWeek = AssignmentFilters(DateRange.NEXT_WEEK)
        assertEquals(listOf(4L), items.filterAndSort(nextWeek, true, now, jakarta).map(Assignment::id))
    }

    @Test
    fun sameInstantCanFallOnDifferentLocalDays() {
        val items = listOf(item(1, "2026-12-13T17:30:00Z"))
        val filters = AssignmentFilters(DateRange.TODAY)
        assertEquals(emptyList<Assignment>(), items.filterAndSort(filters, true, now, jakarta))
        val losAngeles = ZoneId.of("America/Los_Angeles")
        assertEquals(items, items.filterAndSort(filters, true, now, losAngeles))
    }

    @Test
    fun successfulSyncRemovesConfirmedDeletionsButKeepsUnverifiedCourses() {
        val unverified = Course(2, "Other", "O")
        val withdrawn = Course(3, "Withdrawn", "W")
        val previous = listOf(
            item(1, null), item(2, null).copy(course = unverified),
            item(3, null).copy(course = withdrawn), item(4, null).copy(course = unverified),
        )
        val fresh = item(5, null).copy(instructionsHtml = """<p>Open the <a href="/guide">guide</a></p>""")
        val response = AssignmentFeed(listOf(fresh), setOf(course.id), setOf(104), isPartial = true)

        val result = response.reconcileWith(previous.retainEnrolledCourses(listOf(course, unverified)))

        assertEquals(listOf(5L, 2L), result.map(Assignment::id))
        assertEquals(fresh.instructionsHtml, result.first().instructionsHtml)
    }

    @Test
    fun deadlinesExcludeActivitiesInRestrictedSectionsAfterReopening() {
        val sections = JSONArray(
            """
            [
              {"id":10,"name":"Locked section","uservisible":false,"modules":[
                {"id":101,"name":"Restricted assignment","modname":"assign","instance":1},
                {"id":30,"name":"Restricted feedback","modname":"feedback","instance":8}
              ]},
              {"id":20,"name":"Open section","modules":[
                {"id":102,"name":"Available assignment","modname":"assign","instance":2,
                 "visibleoncoursepage":false,"uservisible":true}
              ]}
            ]
            """.trimIndent(),
        )
        val courseUrl = coursePageUrl(course.id)
        val reopened = parseCourseOutline(sections, courseUrl, now).toJson().toCourseOutline(courseUrl)

        val assignments = listOf(item(1, "2026-12-14T00:00:00Z"), item(2, "2026-12-14T00:00:00Z"))
        val restrictedEvent = CalendarSchedule(9, course.id, 8, "feedback", "Locked", now, null, "")
        val allowedEvent = restrictedEvent.copy(id = 10, module = "forum", title = "Available forum")
        val deadlines = courseDeadlines(
            listOf(course), assignments, listOf(restrictedEvent, allowedEvent), mapOf(course.id to reopened),
        )

        assertEquals(listOf("Task 2", "Available forum"), deadlines.map(Deadline::title))
    }

    @Test
    fun browserLinksResolveRelativeUrlsAndKeepMoodleCredentialsOutOfTheBrowser() {
        val base = "$SCELE_URL/mod/assign/view.php?id=10"
        assertEquals("$SCELE_URL/course/view.php?id=4", moodleBrowserUrl("/course/view.php?id=4", base))
        assertEquals(
            "$SCELE_URL/pluginfile.php/5/notes.pdf?forcedownload=1",
            moodleBrowserUrl("/webservice/pluginfile.php/5/notes.pdf?token=app-token&forcedownload=1", base),
        )
        assertNull(moodleBrowserUrl("javascript:alert(1)", base))
    }

    @Test
    fun tokenizedFileLinksOpenWithTheBrowserSession() {
        val page = "$SCELE_URL/mod/assign/view.php?id=10"
        val file = "$SCELE_URL/pluginfile.php/5/intro/notes%20draft.pdf?forcedownload=1"
        val unsecuredSite = SCELE_URL.replaceFirst("https://", "http://")
        val externalLink = "https://example.com/file?token=public-link"
        assertEquals(
            file,
            moodleBrowserUrl("/tokenpluginfile.php/example-token/5/intro/notes%20draft.pdf?forcedownload=1", page),
        )
        assertEquals(
            file,
            moodleBrowserUrl(
                "$unsecuredSite/tokenpluginfile.php/5/intro/notes%20draft.pdf?TOKEN=example&forcedownload=1", page,
            ),
        )
        assertNull(moodleBrowserUrl("/tokenpluginfile.php/example-token", page))
        assertEquals(externalLink, moodleBrowserUrl(externalLink, page))
    }

    private fun item(id: Long, dueAt: String?) = Assignment(
        id = id,
        moduleId = 100 + id,
        title = "Task $id",
        course = course,
        dueAt = dueAt?.let(Instant::parse),
        updatedAt = null,
        instructionsHtml = "",
        attachments = emptyList(),
    )
}
