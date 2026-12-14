package app.fold.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val MAX_LENGTH = 1024
private const val IV_BYTES = 12
private const val TAG_BITS = 128
private const val PROVIDER = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"

internal fun validOpenAiKey(value: String): Boolean =
    value.length in 16..MAX_LENGTH && value.startsWith("sk-") &&
        value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-._~+/=" }

internal class OpenAiKey(context: Context, testId: UUID? = null) {
    private companion object {
        // AtomicFile handles interrupted writes, but does not serialize callers.
        val lock = Any()
    }

    private val alias = if (testId == null) "app.fold.voice.openai.v1" else "test.openai.$testId"
    private val blob = AtomicFile(File(context.noBackupFilesDir, alias))

    // A UI hint only. The encrypted value is authenticated on read.
    fun isSaved(): Boolean = blob.baseFile.isFile

    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun generateKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(spec)
        }.generateKey()
    }

    fun save(value: String) = synchronized(lock) {
        require(validOpenAiKey(value)) { "Проверьте формат ключа OpenAI" }
        val key = store().getKey(alias, null) ?: generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = checkNotNull(cipher.iv)
        check(iv.size == IV_BYTES)
        val clear = value.toByteArray(Charsets.US_ASCII)
        val encrypted = try { iv + cipher.doFinal(clear) } finally { clear.fill(0) }

        val stream = blob.startWrite()
        try {
            stream.write(encrypted)
            stream.fd.sync()
            blob.finishWrite(stream)
        } catch (e: Exception) {
            blob.failWrite(stream)
            throw e
        }
        // Android's finishWrite can log a failed rename without throwing.
        check(blob.readFully().contentEquals(encrypted)) { "Не удалось сохранить ключ OpenAI" }
    }

    fun read(): String? = synchronized(lock) {
        if (!isSaved()) return@synchronized null
        val overhead = IV_BYTES + TAG_BITS / 8
        check(blob.baseFile.length() in (overhead + 1L)..(overhead + MAX_LENGTH.toLong()))
        val bytes = blob.readFully()
        val key = checkNotNull(store().getKey(alias, null)) { "Сохранённый ключ OpenAI недоступен" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        val clear = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
        try {
            clear.toString(Charsets.US_ASCII).also { check(validOpenAiKey(it)) }
        } finally {
            clear.fill(0)
        }
    }

    fun delete() = synchronized(lock) {
        try {
            val store = store()
            if (store.containsAlias(alias)) store.deleteEntry(alias)
            check(!store.containsAlias(alias)) { "Не удалось удалить ключ шифрования" }
        } finally {
            blob.delete()
            check(!isSaved()) { "Не удалось удалить сохранённый ключ OpenAI" }
        }
    }
}
