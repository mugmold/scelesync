package app.scelesync.updates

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

internal data class InboxEntry(
    val id: String,
    val postedAt: Instant,
    val message: InboxMessage,
    val reminder: ReminderDelivery? = null,
    val unread: Boolean = true,
)

internal fun List<InboxEntry>.withinInboxRetention(now: Instant): List<InboxEntry> =
    filter { it.postedAt > now.minus(Duration.ofDays(30)) }

internal fun List<InboxEntry>.readEntry(id: String): List<InboxEntry> =
    map { if (it.id == id && it.unread) it.copy(unread = false) else it }

internal class NotificationInbox(directory: File) {
    private val file = EncryptedFile(File(directory, "scele-notification-inbox"))
    private val entries = MutableStateFlow<List<InboxEntry>>(emptyList())
    val history = entries.asStateFlow()
    private var owner: Long? = null
    private val lock = Mutex()

    suspend fun load(accountId: Long, now: Instant = Instant.now()) = lock.withLock { loadLocked(accountId, now) }

    private suspend fun loadLocked(accountId: Long, now: Instant) {
        if (owner != accountId) {
            entries.value = read(accountId)
            owner = accountId
        }
        val kept = entries.value.withinInboxRetention(now)
        if (kept != entries.value) write(accountId, kept)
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

    suspend fun clear() = lock.withLock {
        owner = null
        entries.value = emptyList()
        file.clear()
    }

    private suspend fun read(accountId: Long): List<InboxEntry> = try {
        val root = file.read()?.let { JSONObject(it.decodeToString()) }
        val items = root?.takeIf { it.optLong("accountId") == accountId }?.getJSONArray("entries")
        items?.let { rows -> List(rows.length()) { index -> rows.getJSONObject(index).inboxEntry() } }.orEmpty()
    } catch (_: JSONException) {
        emptyList()
    }

    private suspend fun write(accountId: Long, items: List<InboxEntry>) {
        val content = JSONObject().put("accountId", accountId).put("entries", JSONArray(items.map { it.toJson() }))
        file.write(content.toString().encodeToByteArray())
        entries.value = items
    }
}

internal fun InboxEntry.toJson() = JSONObject()
    .put("id", id).put("postedAt", postedAt.epochSecond)
    .put("unread", unread)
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
    )
}
