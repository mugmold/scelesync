package app.scelesync.data

import java.time.Instant

internal fun Instant?.isFresh(now: Instant = Instant.now()): Boolean =
    this != null && !isAfter(now) && isAfter(now.minusSeconds(5 * 60L))
