package app.fold.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The native decoder is confined to the worker consuming completed phrases. */
internal class QwenEditor(context: Context) : AutoCloseable {
    private external fun create(path: ByteArray): Long
    private external fun generate(handle: Long, prompt: ByteArray): ByteArray?
    private external fun destroy(handle: Long)

    private var handle: Long
    init {
        val weights = ModelSlot(context.noBackupFilesDir, QWEN_MODEL)
        check(weights.ready) { "Qwen ещё не загружена" }
        System.loadLibrary("rech")
        handle = create(weights.file.absolutePath.toByteArray())
        check(handle != 0L) { "Не удалось открыть Qwen" }
    }

    // Small models can transliterate English technical terms in a Russian clause.
    // Use numbered placeholders and verify the restored text before delivery.
    fun edit(rules: String, input: String): String {
        if (!input.contains(Regex("[А-Яа-яёЁ]")) || "@X" in input) return complete(rules, input)
        val terms = mutableListOf<String>()
        val masked = Regex("[A-Za-z]+(?:[- ][A-Za-z]+)*").replace(input) {
            terms.add(it.value)
            "@X${terms.size}"
        }
        if (terms.isEmpty()) return complete(rules, input)
        val keys = (1..terms.size).map { "@X$it" }
        val result = complete("Никогда не меняй метки ${keys.joinToString()}. $rules", masked)
        val tag = Regex("@X[0-9]+")
        if (tag.findAll(result).map { it.value }.toList() != keys) return complete(rules, input)
        return tag.replace(result) { terms[it.value.substring(2).toInt() - 1] }
    }

    private fun complete(rules: String, input: String): String {
        check(handle != 0L)
        fun plain(s: String) = s.replace("<|", "< |")
        val prompt = "<|im_start|>system\n${plain(rules)}<|im_end|>\n" +
            "<|im_start|>user\n${plain(input)}<|im_end|>\n" +
            "<|im_start|>assistant\n<think>\n\n</think>\n\n"
        val result = generate(handle, prompt.toByteArray())?.decodeToString()?.trim().orEmpty()
        check(result.isNotEmpty() && "<think>" !in result && "<|im_" !in result) {
            "Qwen не завершила правку. Попробуйте более короткий текст."
        }
        return result
    }

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }
}

internal suspend fun qwenEdit(context: Context, rules: String, input: String, languages: String = MIXED) =
    withContext(Dispatchers.Default) {
        QwenEditor(context).use { model ->
            val edited = model.edit(rules, input)
            check(safeEdit(input, edited, languages)) { "Проверьте языки или стиль. Исходный текст сохранён." }
            edited
        }
    }
