package app.scelesync.data

import java.io.File

internal data class StoredSession(val token: String, val accountId: Long?)

internal class SessionStore(noBackupDirectory: File) {
    private val file = EncryptedFile(File(noBackupDirectory, "scele-session"))

    suspend fun read(): StoredSession? = file.read()?.decodeToString()?.let { value ->
        val separator = value.indexOf('\n')
        if (separator == -1) StoredSession(value, null)
        else StoredSession(value.substring(separator + 1), value.substring(0, separator).toLongOrNull())
    }

    suspend fun write(token: String, accountId: Long) = file.write("$accountId\n$token".encodeToByteArray())

    suspend fun clear() = file.clear()
}
