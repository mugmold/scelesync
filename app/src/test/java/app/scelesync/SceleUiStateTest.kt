package app.scelesync

import app.scelesync.data.CalendarSchedule
import app.scelesync.data.CourseOutline
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SceleUiStateTest {
    @Test
    fun aFailedCacheWriteMarksARemovedOutlineWithoutRestoringItToTheScreen() {
        val previous = SceleUiState.SignedIn(
            accountName = "Student",
            courseOutlines = mapOf(12L to CourseOutline(emptyList(), Instant.EPOCH)),
        )
        val latest = previous.copy(courseOutlines = emptyMap())

        val shown = latest.withCacheWriteError(previous)

        assertFalse(shown.courseOutlines.containsKey(12L))
        assertEquals(R.string.error_cache, shown.courseOutlineErrors[12L])
        assertNull(shown.error)
    }

    @Test
    fun failedCourseDeadlineCacheWriteMarksOnlyTheCourseForRetry() {
        val previous = SceleUiState.SignedIn(accountName = "Student")
        val event = CalendarSchedule(1, 12, 7, "forum", "Discussion", Instant.EPOCH, null, "")
        val refreshed = previous.copy(calendarSchedules = listOf(event), courseDeadlinesSynced = setOf(12))

        val shown = refreshed.withCacheWriteError(previous, courseDeadlineId = 12)

        assertEquals(mapOf(12L to R.string.error_cache), shown.courseDeadlineErrors)
        assertFalse(12L in shown.courseDeadlinesSynced)
        assertEquals(listOf(event), shown.calendarSchedules)
        assertNull(shown.error)
    }
}
