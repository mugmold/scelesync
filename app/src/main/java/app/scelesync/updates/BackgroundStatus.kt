package app.scelesync.updates

internal const val BackgroundFailureThreshold = 2

internal fun backgroundFailureCount(previous: Int, successful: Boolean): Int =
    if (successful) 0 else previous.coerceIn(0, BackgroundFailureThreshold - 1) + 1

internal enum class NotificationProblem { AndroidBlocked, UpdateCheckFailed }

internal fun notificationProblem(
    enabled: Boolean, systemAllowed: Boolean, backgroundCheckFailed: Boolean,
): NotificationProblem? = when {
    !enabled -> null
    !systemAllowed -> NotificationProblem.AndroidBlocked
    backgroundCheckFailed -> NotificationProblem.UpdateCheckFailed
    else -> null
}
