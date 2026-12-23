package app.scelesync.updates

import app.scelesync.data.Assignment
import app.scelesync.data.Course
import app.scelesync.data.Deadline
import app.scelesync.data.SceleClient
import app.scelesync.data.SubmissionStatus
import app.scelesync.data.submissionTarget
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadlineReminderScannerTest {
    @Test
    fun rechecksTheSubmissionAtTheNextWindowBeforeDeliveringAQuietlyReopenedTask() = runBlocking {
        val due = Instant.parse("2026-12-24T08:00:00Z")
        var now = due.minus(Duration.ofHours(1))
        var submitted = true
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val form = request.body as FormBody
            assertTrue((0 until form.size).any {
                form.name(it) == "wsfunction" && form.value(it) == "mod_assign_get_submission_status"
            })
            val submission = if (submitted) ""","submission":{"status":"submitted"}""" else ""
            val body = """{"lastattempt":{"submissionsenabled":true,"caneditowner":true$submission}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }
        val client = SceleClient(http = http, now = { now })
        val dismissed = mutableSetOf<String>()
        val scanner = DeadlineReminderScanner(client, dismissed::add, clock = { now })
        val course = Course(12, "Networks", "NET")
        val assignment = Assignment(8, 3, "Lab", course, due, null, "", emptyList())
        val deadline = Deadline("activity-3", assignment.title, course, "assign", due, null, assignment = assignment)
        val batch = ReminderBatch(listOf(deadline), emptyMap(), emptyMap(), emptySet())
        val windows = { _: String -> setOf(ReminderWindow.HOUR_1, ReminderWindow.MINUTES_10) }
        val notices = mutableListOf<SceleUpdate.DeadlineReminder>()

        val first = scanner.scan("test-token", 42, batch, windows) { notices.add(it) }
        assertTrue(notices.isEmpty())
        assertEquals(setOf(deadline.key), dismissed)
        assertEquals(SubmissionStatus.SUBMITTED, first.statuses[assignment.submissionTarget]?.status)

        val changed = scanner.scan(
            "test-token", 42, batch.copy(changedKeys = setOf(deadline.key)),
            activeWindows = { emptySet() },
        ) { error("A deadline change must not send a separate reminder") }
        assertEquals(SubmissionStatus.SUBMITTED, changed.statuses[assignment.submissionTarget]?.status)

        val visible = mutableListOf<SceleUpdate.DeadlineReminder>()
        scanner.scan("test-token", 42, batch.copy(cached = first.statuses), windows, hideSubmitted = { false }) {
            visible.add(it)
        }
        assertTrue(visible.single().submitted)
        assertTrue(!visible.single().confirmedPending)

        now = due.minus(Duration.ofMinutes(10))
        submitted = false
        val final = scanner.scan("test-token", 42, batch.copy(cached = first.statuses), windows) { notices.add(it) }
        assertEquals(SubmissionStatus.NOT_SUBMITTED, final.statuses[assignment.submissionTarget]?.status)
        assertTrue(notices.single().confirmedPending)
        assertEquals(ReminderWindow.MINUTES_10, notices.single().delivery.window)
    }
}
