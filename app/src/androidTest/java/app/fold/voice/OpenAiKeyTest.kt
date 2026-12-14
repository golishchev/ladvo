package app.fold.voice

import android.content.Context
import android.os.Bundle
import java.security.KeyStore
import java.util.UUID

internal fun testOpenAiKey(context: Context, results: Bundle) {
    val testId = UUID.randomUUID()
    val alias = "test.openai.$testId"
    val storage = OpenAiKey(context, testId)
    val other = OpenAiKey(context, testId)
    val file = context.noBackupFilesDir.resolve(alias)
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val first = "sk-" + "test_only_".repeat(3)
    val second = "sk-proj-" + "not_a_key-".repeat(4)
    try {
        check(!storage.isSaved() && storage.read() == null)
        check(!store.containsAlias(alias))
        storage.save(first)
        check(other.isSaved() && other.read() == first)
        val encrypted = file.readBytes()
        check(!encrypted.toString(Charsets.ISO_8859_1).contains(first))
        other.save(first)
        check(!file.readBytes().contentEquals(encrypted))
        other.save(second)
        for (bad in listOf("", "sk-", "invalid-prefix-$first", "$first\r\n", "$first $second")) {
            check(!validOpenAiKey(bad))
            check(runCatching { storage.save(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
        check(storage.read() == second)

        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        check(runCatching { other.read() }.isFailure)
        file.writeBytes(byteArrayOf(1, 2, 3))
        check(runCatching { storage.read() }.isFailure)
        storage.save(first)
        store.deleteEntry(alias)
        check(runCatching { other.read() }.isFailure && !store.containsAlias(alias))

        other.save(second)
        check(store.containsAlias(alias) && storage.read() == second)
        storage.delete()
        check(!file.exists() && !other.isSaved() && other.read() == null && !store.containsAlias(alias))
        results.putString("openai_key", "OK")
    } finally {
        storage.delete()
    }
}
