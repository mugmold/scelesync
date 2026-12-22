package app.scelesync.updates

import app.scelesync.data.Deadline
import app.scelesync.data.EncryptedFile
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class InboxMessage(val title: String, val body: String, val destination: UpdateDestination)

internal enum class InboxCategory { Deadlines, Reminders, Grades }

internal data class QuietInboxUpdate(val generation: String, val courseId: Long)

internal data class InboxEntry(
    val id: String,
    val postedAt: Instant,
    val message: InboxMessage,
    val reminder: ReminderDelivery? = null,
    val unread: Boolean = true,
    val quietUpdate: QuietInboxUpdate? = null,
) {
    val category: InboxCategory
        get() = when {
            reminder != null -> InboxCategory.Reminders
            message.destination.courseId != null -> InboxCategory.Grades
            else -> InboxCategory.Deadlines
        }
}

internal fun List<InboxEntry>.withinInboxRetention(now: Instant): List<InboxEntry> =
    filter { it.postedAt > now.minus(Duration.ofDays(30)) }

internal fun List<InboxEntry>.readEntry(id: String): List<InboxEntry> =
    map { if (it.id == id && it.unread) it.copy(unread = false) else it }

internal fun List<InboxEntry>.readAllEntries(): List<InboxEntry> =
    if (none(InboxEntry::unread)) this else map { if (it.unread) it.copy(unread = false) else it }

internal fun InboxEntry.needsQuietSummary(
    now: Instant,
    mutedCourses: Set<Long>,
    remindersEnabled: Boolean,
    deadlines: Map<String, Deadline>?,
    selectedWindows: (String) -> Set<ReminderWindow>,
): Boolean {
    if (!unread || quietUpdate == null || quietUpdate.courseId in mutedCourses) return false

    val delivery = reminder ?: return true
    if (!remindersEnabled || delivery.dueAt <= now) return false
    if (deadlines == null) return true

    val current = deadlines[delivery.deadlineKey] ?: return false
    return current.dueAt == delivery.dueAt && current.opensAt?.isAfter(now) != true &&
        delivery.window in selectedWindows(current.module)
}

internal class NotificationInbox(private val directory: File) {
    private val legacy = EncryptedFile(File(directory, "scele-notification-inbox"))
    private val entries = MutableStateFlow<List<InboxEntry>>(emptyList())
    val history = entries.asStateFlow()
    private var owner: Long? = null
    private val lock = Mutex()

    suspend fun load(
        accountId: Long,
        markAllRead: Boolean = false,
        isCurrentAccount: () -> Boolean = { true },
    ) = lock.withLock {
        if (isCurrentAccount()) loadLocked(accountId, Instant.now(), markAllRead)
    }

    private suspend fun loadLocked(accountId: Long, now: Instant, markAllRead: Boolean = false) {
        val current = if (owner == accountId) entries.value else read(accountId)
        val kept = current.withinInboxRetention(now)
        val updated = if (markAllRead) kept.readAllEntries() else kept
        if (updated != current) write(accountId, updated)
        entries.value = updated
        owner = accountId
    }

    suspend fun append(accountId: Long, entry: InboxEntry) = lock.withLock {
        loadLocked(accountId, entry.postedAt)
        write(accountId, listOf(entry) + entries.value)
    }

    suspend fun markRead(accountId: Long, id: String, isCurrentAccount: () -> Boolean) = lock.withLock {
        if (!isCurrentAccount()) return@withLock
        loadLocked(accountId, Instant.now())
        val current = entries.value
        val updated = current.readEntry(id)
        if (updated != current) write(accountId, updated)
    }

    suspend fun summarizeQuietUpdates(
        accountId: Long,
        generation: String,
        sendSummary: (List<InboxEntry>) -> Boolean,
    ) = lock.withLock {
        loadLocked(accountId, Instant.now())
        val current = entries.value
        val pending = current.filter { it.quietUpdate?.generation == generation }
        if (pending.isEmpty() || !sendSummary(pending)) return@withLock

        write(accountId, current.map {
            if (it.quietUpdate?.generation == generation) it.copy(quietUpdate = null) else it
        })
    }

    suspend fun reset() = lock.withLock {
        owner = null
        entries.value = emptyList()
    }

    private suspend fun read(accountId: Long): List<InboxEntry> = try {
        val file = accountFile(accountId)
        val content = file.read() ?: legacy.read()?.takeIf {
            JSONObject(it.decodeToString()).optLong("accountId") == accountId
        }?.also { bytes ->
            file.write(bytes)
            legacy.clear()
        }
        val root = content?.let { JSONObject(it.decodeToString()) }
        val items = root?.takeIf { it.optLong("accountId") == accountId }?.getJSONArray("entries")
        items?.let { rows -> List(rows.length()) { index -> rows.getJSONObject(index).inboxEntry() } }.orEmpty()
    } catch (_: JSONException) {
        emptyList()
    }

    private suspend fun write(accountId: Long, items: List<InboxEntry>) {
        val content = JSONObject().put("accountId", accountId).put("entries", JSONArray(items.map { it.toJson() }))
        accountFile(accountId).write(content.toString().encodeToByteArray())
        entries.value = items
    }

    private fun accountFile(id: Long) = EncryptedFile(File(directory, "scele-notification-inbox-$id"))
}

internal fun InboxEntry.toJson() = JSONObject()
    .put("id", id).put("postedAt", postedAt.epochSecond)
    .put("unread", unread)
    .put("quietGeneration", quietUpdate?.generation).put("quietCourse", quietUpdate?.courseId)
    .put("title", message.title).put("body", message.body)
    .put("deadlineKey", message.destination.deadlineKey).put("courseId", message.destination.courseId)
    .put("reminderDue", reminder?.dueAt?.epochSecond).put("reminderWindow", reminder?.window?.name)

internal fun JSONObject.inboxEntry(): InboxEntry {
    val postedAt = Instant.ofEpochSecond(getLong("postedAt"))
    val destination = UpdateDestination(opt("deadlineKey") as? String, optLong("courseId").takeIf { it > 0 })
    val window = ReminderWindow.entries.firstOrNull { it.name == optString("reminderWindow") }
    val reminder = if (window == null || destination.deadlineKey == null) null else ReminderDelivery(
        destination.deadlineKey, Instant.ofEpochSecond(getLong("reminderDue")), window, postedAt,
    )
    return InboxEntry(
        getString("id"), postedAt, InboxMessage(getString("title"), getString("body"), destination),
        reminder, unread = optBoolean("unread"),
        quietUpdate = (opt("quietGeneration") as? String)?.let { generation ->
            optLong("quietCourse").takeIf { it > 0 }?.let { QuietInboxUpdate(generation, it) }
        },
    )
}
