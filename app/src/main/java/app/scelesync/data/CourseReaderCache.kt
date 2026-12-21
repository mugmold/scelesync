package app.scelesync.data

import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class CourseReaderCache(noBackupDirectory: File) {
    private val directory = File(noBackupDirectory, "scele-reader")
    private val lock = Mutex()

    suspend fun read(accountId: Long, request: CourseReadRequest): SavedCourseReading? = onDisk {
        readEntry(accountId, request)
    }

    suspend fun readForDisplay(accountId: Long, request: CourseReadRequest): SavedCourseReading? = onDisk {
        val first = readEntry(accountId, request) ?: return@onDisk null
        if (request !is CourseReadRequest.Forum || request.page != 0) return@onDisk first
        val firstPage = (first.reading as CourseReading.Forum).firstPageOnly()
        var combined = firstPage
        var page = 0
        while (combined.hasMore) {
            val next = readEntry(accountId, request.copy(page = page + 1))?.reading as? CourseReading.Forum ?: break
            val appended = combined.append(next)
            if (appended.partial) break
            combined = appended
            page++
        }
        first.copy(reading = combined, firstForumPage = firstPage, lastForumPage = page)
    }

    private suspend fun readEntry(accountId: Long, request: CourseReadRequest): SavedCourseReading? {
        return try {
            val raw = location(accountId, request).read() ?: return null
            val value = JSONObject(raw.decodeToString())
            if (value.optLong("accountId") != accountId) return null

            val reading = value.toReading(request)
            if (request is CourseReadRequest.Forum && request.forumId != null &&
                reading is CourseReading.Forum && reading.forumId != request.forumId
            ) return null

            SavedCourseReading(reading, value.date("savedAt") ?: Instant.EPOCH)
        } catch (_: LocalStorageException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    suspend fun write(
        accountId: Long,
        request: CourseReadRequest,
        content: CourseReading,
        canSave: () -> Boolean,
    ): Boolean = onDisk {
        if (!canSave()) return@onDisk false
        if (request is CourseReadRequest.Forum && request.page == 0 && content is CourseReading.Forum) {
            val previous = readEntry(accountId, request)?.reading as? CourseReading.Forum
            if (previous == null || !previous.sameFirstPageOrder(content) || previous.hasMore != content.hasMore) {
                clearForumPages(accountId, request)
            }
        }
        val value = content.toJson().put("accountId", accountId).put("savedAt", Instant.now().epochSecond)
        location(accountId, request).write(value.toString().encodeToByteArray())
        true
    } == true

    suspend fun forget(accountId: Long, request: CourseReadRequest) {
        if (request is CourseReadRequest.Forum) {
            prune(accountId) { course, module -> course != request.courseId || module != request.moduleId }
        } else {
            onDisk { location(accountId, request).clear() }
        }
    }

    private suspend fun clearForumPages(accountId: Long, request: CourseReadRequest.Forum) {
        val prefix = "${request.courseId}-${request.moduleId}-forum-page-"
        accountDirectory(accountId).listFiles().orEmpty().filter { it.name.startsWith(prefix) }
            .forEach { EncryptedFile(it).clear() }
    }

    suspend fun retainCourses(accountId: Long, enrolled: Set<Long>) = prune(accountId) { course, _ -> course in enrolled }

    suspend fun retainActivities(accountId: Long, courseId: Long, readable: Set<Long>) {
        prune(accountId) { course, module -> course != courseId || module in readable }
    }

    private suspend fun prune(accountId: Long, keep: (Long, Long) -> Boolean) = onDisk {
        accountDirectory(accountId).listFiles().orEmpty().forEach { file ->
            val parts = file.name.split('-', limit = 3)
            val course = parts.getOrNull(0)?.toLongOrNull() ?: return@forEach
            val module = parts.getOrNull(1)?.toLongOrNull() ?: return@forEach
            if (!keep(course, module)) EncryptedFile(file).clear()
        }
    }

    private fun location(accountId: Long, request: CourseReadRequest): EncryptedFile {
        val suffix = when (request) {
            is CourseReadRequest.Forum -> if (request.page == 0) "forum" else "forum-page-${request.page}"
            is CourseReadRequest.Thread -> "thread-${request.discussionId}"
            is CourseReadRequest.Page -> "page"
        }
        return EncryptedFile(File(accountDirectory(accountId), "${request.courseId}-${request.moduleId}-$suffix"))
    }

    private suspend fun <T> onDisk(action: suspend () -> T): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                action()
            } catch (_: LocalStorageException) {
                null
            } catch (_: JSONException) {
                null
            }
        }
    }

    private fun accountDirectory(accountId: Long) = File(directory, "account-$accountId")

    suspend fun migrateLegacy(accountId: Long, token: String) {
        val session = fingerprint(token)
        onDisk {
            for (source in directory.listFiles().orEmpty()) {
                if (!source.isFile || source.name.substringBefore('-').toLongOrNull() == null) continue
                try {
                    val original = EncryptedFile(source)
                    val value = original.read()?.let { JSONObject(it.decodeToString()) } ?: continue
                    if (value.optString("session") != session) continue
                    val destination = EncryptedFile(File(accountDirectory(accountId), source.name))
                    if (destination.read() == null) {
                        value.remove("session")
                        destination.write(value.put("accountId", accountId).toString().encodeToByteArray())
                    }
                    original.clear()
                } catch (_: LocalStorageException) {
                    // keep the legacy item if its migration could not finish
                } catch (_: JSONException) {
                    // unreadable legacy data is not copied
                }
            }
        }
    }

    private fun fingerprint(token: String): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(token.encodeToByteArray()),
    )
}

private fun CourseReading.toJson(): JSONObject = when (this) {
    is CourseReading.Forum -> JSONObject().put("forumId", forumId).put("description", description).put("files", files.toJson())
        .put("more", hasMore).put("partial", partial).put("items", JSONArray(discussions.map { discussion ->
            JSONObject().put("id", discussion.id).put("subject", discussion.subject).put("author", discussion.author)
                .put("created", discussion.createdAt?.epochSecond).put("count", discussion.replyCount)
                .put("pinned", discussion.pinned).put("locked", discussion.locked)
        }))
    is CourseReading.Thread -> JSONObject().put("partial", partial).put("items", JSONArray(posts.map { post ->
        JSONObject().put("id", post.id).put("parent", post.parentId).put("subject", post.subject)
            .put("author", post.author).put("created", post.createdAt?.epochSecond)
            .put("modified", post.modifiedAt?.epochSecond).put("html", post.html).put("files", post.files.toJson())
            .put("deleted", post.deleted).put("private", post.privateReply)
    }))
    is CourseReading.Page -> JSONObject().put("html", html).put("files", files.toJson())
}

private fun JSONObject.toReading(request: CourseReadRequest): CourseReading = when (request) {
    is CourseReadRequest.Forum -> CourseReading.Forum(
        forumId = getLong("forumId"),
        description = getString("description"),
        files = files(),
        discussions = getJSONArray("items").entries().map { item ->
            ForumDiscussion(
                id = item.getLong("id"),
                subject = item.getString("subject"),
                author = item.opt("author") as? String,
                createdAt = item.date("created"),
                replyCount = item.getInt("count"),
                pinned = item.getBoolean("pinned"),
                locked = item.getBoolean("locked"),
            )
        },
        hasMore = getBoolean("more"),
        partial = getBoolean("partial"),
    )
    is CourseReadRequest.Thread -> CourseReading.Thread(
        posts = getJSONArray("items").entries().map { item ->
            ForumPost(
                id = item.getLong("id"),
                parentId = item.optLong("parent").takeIf { it > 0 },
                subject = item.getString("subject"),
                author = item.opt("author") as? String,
                createdAt = item.date("created"),
                modifiedAt = item.date("modified"),
                html = item.getString("html"),
                files = item.files(),
                deleted = item.getBoolean("deleted"),
                privateReply = item.getBoolean("private"),
            )
        },
        partial = getBoolean("partial"),
    )
    is CourseReadRequest.Page -> CourseReading.Page(getString("html"), files())
}

private fun List<AssignmentAttachment>.toJson(): JSONArray = JSONArray(map {
    JSONObject().put("name", it.name).put("url", it.url)
})

private fun JSONObject.files(): List<AssignmentAttachment> = getJSONArray("files").entries().map {
    AssignmentAttachment(it.getString("name"), it.opt("url") as? String)
}

private fun JSONObject.date(key: String): Instant? = optLong(key).takeIf { it > 0 }?.let(Instant::ofEpochSecond)

private fun JSONArray.entries(): List<JSONObject> = List(length(), ::getJSONObject)
