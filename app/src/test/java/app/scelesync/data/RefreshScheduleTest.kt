package app.scelesync.data

import java.time.Instant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshScheduleTest {
    private val now = Instant.parse("2026-12-17T09:00:00Z")

    @Test
    fun freshDataBecomesDueAtFiveMinutes() {
        val schedule = RefreshSchedule()
        assertTrue(schedule.isDue(null, now))
        assertFalse(schedule.isDue(now, now.plusSeconds(299)))
        assertTrue(schedule.isDue(now, now.plusSeconds(300)))
    }

    @Test
    fun ordinaryFailureIsDueInOneMinuteEvenWhenTheCacheIsStillFresh() {
        val schedule = RefreshSchedule()
        schedule.record(false, SceleException(SceleFailure.TIMEOUT), now)

        assertFalse(schedule.isDue(null, now.plusSeconds(59)))
        assertTrue(schedule.isDue(now, now.plusSeconds(60)))

        val updatedAt = now.plusSeconds(60)
        schedule.record(true, now = updatedAt)
        assertFalse(schedule.isDue(updatedAt, updatedAt.plusSeconds(299)))
    }

    @Test
    fun serverOutageUsesFiveMinutesUnlessTheServerSuppliesADifferentWait() {
        val schedule = RefreshSchedule()
        schedule.record(false, SceleException(SceleFailure.SERVICE_BUSY), now)
        assertFalse(schedule.isDue(null, now.plusSeconds(299)))
        assertTrue(schedule.isDue(null, now.plusSeconds(300)))

        val retryAt = now.plusSeconds(420)
        schedule.record(false, SceleException(SceleFailure.RATE_LIMITED, retryAt), now)
        assertFalse(schedule.isDue(null, retryAt.minusSeconds(1)))
        assertTrue(schedule.isDue(null, retryAt))
    }
}
