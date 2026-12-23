package app.scelesync.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackgroundStatusTest {
    @Test
    fun waitsForARepeatedFailureAndResetsAfterRecovery() {
        val firstFailure = backgroundFailureCount(0, successful = false)
        val repeatFailure = backgroundFailureCount(firstFailure, successful = false)

        assertEquals(1, firstFailure)
        assertEquals(2, repeatFailure)
        assertEquals(2, backgroundFailureCount(repeatFailure, successful = false))
        assertEquals(0, backgroundFailureCount(repeatFailure, successful = true))
    }

    @Test
    fun onlyShowsAnActionableNotificationProblemWhileAlertsAreEnabled() {
        assertNull(notificationProblem(enabled = false, systemAllowed = false, backgroundCheckFailed = true))
        assertNull(notificationProblem(enabled = true, systemAllowed = true, backgroundCheckFailed = false))
        assertEquals(
            NotificationProblem.AndroidBlocked,
            notificationProblem(enabled = true, systemAllowed = false, backgroundCheckFailed = true),
        )
        assertEquals(
            NotificationProblem.UpdateCheckFailed,
            notificationProblem(enabled = true, systemAllowed = true, backgroundCheckFailed = true),
        )
    }
}
