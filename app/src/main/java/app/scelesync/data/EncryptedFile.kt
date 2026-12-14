package app.scelesync.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class LocalStorageException : Exception()

internal class EncryptedFile(location: File) {
    private val file = AtomicFile(location)

    suspend fun read(): ByteArray? = onDisk {
        val payload = try {
            file.readFully()
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return@onDisk null
        }
        val key = loadKeyStore().getKey(KEY_ALIAS, null) as? SecretKey
        if (key == null || payload.size <= IV_BYTES + AUTH_TAG_BYTES) {
            throw GeneralSecurityException()
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(AUTH_TAG_BYTES * 8, payload, 0, IV_BYTES))
        cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES)
    }

    suspend fun write(content: ByteArray): Unit = onDisk {
        val key = loadKeyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        if (cipher.iv.size != IV_BYTES) throw GeneralSecurityException()
        val ciphertext = cipher.doFinal(content)
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(ciphertext)
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
    }

    suspend fun clear(): Unit = onDisk {
        file.delete()
        if (file.baseFile.exists()) throw IOException()
    }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(KEY_STORE).apply { load(null) }

    private fun generateKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEY_STORE)
        .apply {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()

    private suspend fun <T> onDisk(block: () -> T): T = withContext(Dispatchers.IO) {
        fileLock.withLock {
            try {
                block()
            } catch (_: IOException) {
                throw LocalStorageException()
            } catch (_: GeneralSecurityException) {
                throw LocalStorageException()
            } catch (_: ProviderException) {
                throw LocalStorageException()
            }
        }
    }

    private companion object {
        val fileLock = Mutex()
        const val KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "app.scelesync.session"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val AUTH_TAG_BYTES = 16
    }
}
