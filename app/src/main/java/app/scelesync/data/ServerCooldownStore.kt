package app.scelesync.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.format.DateTimeParseException

internal data class ServerCooldown(val failure: SceleFailure, val until: Instant)

internal class ServerCooldownStore(private val file: File) {
    fun read(): ServerCooldown? {
        val fields = try {
            file.readText().split(' ', limit = 2)
        } catch (_: IOException) {
            return null
        }
        if (fields.size != 2) return null

        val failure = SceleFailure.entries.firstOrNull { it.name == fields[0] } ?: return null
        val until = try {
            Instant.parse(fields[1])
        } catch (_: DateTimeParseException) {
            return null
        }
        return ServerCooldown(failure, until)
    }

    fun write(cooldown: ServerCooldown) {
        try {
            val temporary = File.createTempFile("scele-cooldown-", ".tmp", file.parentFile)
            try {
                temporary.writeText("${cooldown.failure.name} ${cooldown.until}")
                Files.move(
                    temporary.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temporary.delete()
            }
        } catch (_: IOException) {
            // the current process still enforces the cooldown if storage is unavailable
        }
    }
}
