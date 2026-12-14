package app.scelesync.data

import java.io.File

internal class SessionStore(noBackupDirectory: File) {
    private val file = EncryptedFile(File(noBackupDirectory, "scele-session"))

    suspend fun read(): String? = file.read()?.decodeToString()

    suspend fun write(token: String) = file.write(token.encodeToByteArray())

    suspend fun clear() = file.clear()
}
