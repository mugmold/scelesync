package app.scelesync.data

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class SceleRequestPacing(
    private val now: () -> Instant,
    private val cooldownStore: ServerCooldownStore?,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    private val lock = Mutex()
    private val minimumGap = 350.milliseconds
    private var lastRequest: TimeMark? = null
    private var currentCooldown: ServerCooldown? = null
    private var cooldownLoaded = false

    suspend fun awaitSlot() {
        while (true) {
            val wait = lock.withLock {
                val cooldown = loadCooldown()
                if (cooldown != null && cooldown.until.isAfter(now())) {
                    throw SceleException(cooldown.failure, cooldown.until)
                }

                val remaining = lastRequest?.let { minimumGap - it.elapsedNow() } ?: Duration.ZERO
                if (remaining <= Duration.ZERO) {
                    lastRequest = clock.markNow()
                    return
                }
                remaining
            }
            pause(wait)
        }
    }

    suspend fun recordCooldown(cooldown: ServerCooldown): ServerCooldown = lock.withLock {
        val previous = loadCooldown()
        if (previous != null && previous.until.isAfter(cooldown.until)) return@withLock previous

        currentCooldown = cooldown
        cooldownStore?.write(cooldown)
        cooldown
    }

    private fun loadCooldown(): ServerCooldown? {
        if (!cooldownLoaded) {
            currentCooldown = cooldownStore?.read()
            cooldownLoaded = true
        }
        return currentCooldown
    }
}
