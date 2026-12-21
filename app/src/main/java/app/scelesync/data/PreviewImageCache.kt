package app.scelesync.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val ImageCacheSizeBytes = 32L * 1024 * 1024
private const val ImageFreshnessSeconds = 24L * 60 * 60

internal data class CachedPreviewImage(val image: PreviewImage, val fetchedAt: Instant) {
    fun isFresh(now: Instant): Boolean = fetchedAt.isAfter(now.minusSeconds(ImageFreshnessSeconds))

    fun encode(): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.writeLong(fetchedAt.epochSecond)
            output.writeUTF(image.contentType)
            output.write(image.bytes)
        }
        return buffer.toByteArray()
    }

    companion object {
        fun decode(content: ByteArray): CachedPreviewImage = DataInputStream(content.inputStream()).use { input ->
            val fetchedAt = Instant.ofEpochSecond(input.readLong())
            val contentType = input.readUTF()
            CachedPreviewImage(PreviewImage(contentType, input.readBytes()), fetchedAt)
        }
    }
}

internal class PreviewImageCache(noBackupDirectory: File) {
    private val directory = File(noBackupDirectory, "scele-preview-images")
    private val lock = Mutex()

    suspend fun read(accountId: Long, token: String, url: String): CachedPreviewImage? = onDisk {
        val file = fileFor(accountScope(accountId), url)
        val stored = EncryptedFile(file)
        val legacy = EncryptedFile(fileFor(token, url))
        val content = stored.read() ?: legacy.read()?.also { bytes ->
            stored.write(bytes)
            legacy.clear()
        } ?: return@onDisk null
        CachedPreviewImage.decode(content).also { file.setLastModified(System.currentTimeMillis()) }
    }

    suspend fun write(accountId: Long, url: String, image: PreviewImage, isCurrent: () -> Boolean) = onDisk {
        if (!isCurrent()) return@onDisk
        val file = fileFor(accountScope(accountId), url)
        EncryptedFile(file).write(CachedPreviewImage(image, Instant.now()).encode())
        trim()
    }

    suspend fun forget(accountId: Long, token: String, url: String) = onDisk {
        EncryptedFile(fileFor(accountScope(accountId), url)).clear()
        EncryptedFile(fileFor(token, url)).clear()
    }

    private fun fileFor(token: String, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("$token\n$url".encodeToByteArray())
        return File(directory, Base64.getUrlEncoder().withoutPadding().encodeToString(digest) + ".image")
    }

    private fun accountScope(accountId: Long) = "scele-account:$accountId"

    private fun entries(): List<File> = directory.listFiles { file -> file.isFile && file.extension == "image" }
        ?.toList().orEmpty()

    private suspend fun trim() {
        val files = entries()
        var used = files.sumOf(File::length)
        if (used <= ImageCacheSizeBytes) return

        for (file in files.sortedBy(File::lastModified)) {
            val bytes = file.length()
            EncryptedFile(file).clear()
            used -= bytes
            if (used <= ImageCacheSizeBytes) break
        }
    }

    private suspend fun <T> onDisk(action: suspend () -> T): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                action()
            } catch (_: LocalStorageException) {
                null
            } catch (_: IOException) {
                null
            }
        }
    }
}
