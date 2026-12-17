package app.scelesync.data

import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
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
}
