package app.scelesync.calendar

internal data class WritableCalendar(
    val id: Long,
    val name: String,
    val account: String,
    val provider: String,
    val primary: Boolean,
    val local: Boolean,
)

internal fun canOfferCalendar(
    account: String,
    owner: String,
    local: Boolean,
    synced: Boolean,
): Boolean = local || synced && account.isNotBlank() && account.equals(owner, ignoreCase = true)

internal fun List<WritableCalendar>.preferredCalendars(current: Long?): List<WritableCalendar> =
    sortedWith(compareBy<WritableCalendar> { it.id != current }.thenBy { !it.local }.thenBy { !it.primary })
        .take(3)

internal fun WritableCalendar.displayName(fallback: String): String =
    name.trim().takeUnless { it.isBlank() || '@' in it } ?: fallback

internal fun WritableCalendar.accountHint(): String? {
    if (local || account.isBlank() || '@' !in account) return null
    val address = account.trim()
    val handle = address.substringBefore('@')
    if (handle.length <= 2) return address
    return "${handle.take(2)}…${handle.takeLast(1)}@${address.substringAfter('@')}"
}
