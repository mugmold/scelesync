package app.scelesync.data

import java.time.Instant

internal const val CACHE_LIFETIME_SECONDS = 5 * 60L

internal fun Instant?.isFresh(now: Instant = Instant.now()): Boolean =
    this != null && !isAfter(now) && isAfter(now.minusSeconds(CACHE_LIFETIME_SECONDS))

internal fun refreshRetryAt(error: SceleException?, now: Instant = Instant.now()): Instant =
    error?.retryAt ?: now.plusSeconds(
        when (error?.failure) {
            SceleFailure.SERVICE_BUSY, SceleFailure.ACCOUNT_SERVICE_UNAVAILABLE,
            SceleFailure.ACCESS_DENIED -> CACHE_LIFETIME_SECONDS
            else -> 60L
        },
    )

internal class RefreshSchedule {
    private var retryAt: Instant? = null

    fun isDue(lastSaved: Instant?, now: Instant): Boolean =
        retryAt?.let { !now.isBefore(it) } ?: !lastSaved.isFresh(now)

    fun record(success: Boolean, error: SceleException? = null, now: Instant = Instant.now()) {
        retryAt = if (success) null else refreshRetryAt(error, now)
    }
}
