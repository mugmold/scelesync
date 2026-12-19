package app.scelesync.data

import app.scelesync.updates.shouldRetryBackgroundUpdate
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceleRequestPacingTest {
    @Test
    fun aWaitingRequestHonorsACooldownRecordedWhileItWaits() = runBlocking {
        val now = Instant.parse("2026-12-17T09:00:00Z")
        val clock = TestTimeSource()
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val pacing = SceleRequestPacing({ now }, null, clock) { wait ->
            assertEquals(350.milliseconds, wait)
            waiting.complete(Unit)
            resume.await()
        }

        pacing.awaitSlot()
        val secondRequest = async {
            try {
                pacing.awaitSlot()
                null
            } catch (error: SceleException) {
                error.failure
            }
        }
        val serverCooldown = ServerCooldown(SceleFailure.RATE_LIMITED, now.plusSeconds(60))
        try {
            waiting.await()
            assertEquals(serverCooldown, withTimeoutOrNull(1_000) { pacing.recordCooldown(serverCooldown) })
        } finally {
            clock += 350.milliseconds
            resume.complete(Unit)
        }
        assertEquals(SceleFailure.RATE_LIMITED, secondRequest.await())
    }

    @Test
    fun aFiveMinuteServerCooldownDoesNotUseUpTheBackgroundRetriesBeforeRequestsCanResume() = runBlocking {
        val started = Instant.parse("2026-12-17T09:00:00Z")
        var now = started
        val pacing = SceleRequestPacing({ now }, null)
        pacing.recordCooldown(ServerCooldown(SceleFailure.SERVICE_BUSY, started.plusSeconds(300)))

        assertTrue(shouldRetryBackgroundUpdate(0, pacing::isCoolingDown))
        now = started.plusSeconds(60)
        assertTrue(shouldRetryBackgroundUpdate(1, pacing::isCoolingDown))
        now = started.plusSeconds(180)
        assertTrue(pacing.isCoolingDown())
        assertTrue(shouldRetryBackgroundUpdate(2, pacing::isCoolingDown))

        now = started.plusSeconds(420)
        assertFalse(pacing.isCoolingDown())
        pacing.awaitSlot()
        assertFalse(shouldRetryBackgroundUpdate(3, pacing::isCoolingDown))

        assertFalse(shouldRetryBackgroundUpdate(2, pacing::isCoolingDown))
    }

}
