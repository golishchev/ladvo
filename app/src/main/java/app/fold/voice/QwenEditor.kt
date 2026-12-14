package app.fold.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The native decoder is confined to the worker consuming completed phrases. */
internal class QwenEditor(context: Context) : AutoCloseable {
    private external fun create(path: ByteArray): Long
    private external fun generate(handle: Long, prompt: ByteArray): ByteArray?
    private external fun destroy(handle: Long)

    companion object {
        private const val SIZE = 590057728L
        // llama.cpp needs a seekable standalone file for mmap. APK data is read-only.
        @Synchronized
        private fun weights(context: Context): File {
            val model = File(context.noBackupFilesDir, "qwen-c3ef5827b322.gguf")
            if (model.length() == SIZE) return model
            val tmp = File(model.parentFile, model.name + ".part")
            try {
                context.assets.open("llm/editor.gguf").use { source ->
                    tmp.outputStream().use { source.copyTo(it, 256 * 1024) }
                }
                check(tmp.length() == SIZE && tmp.renameTo(model)) { "Не удалось подготовить Qwen" }
            } finally { tmp.delete() }
            return model
        }
    }

    private var handle: Long
    init {
        System.loadLibrary("rech")
        handle = create(weights(context).absolutePath.toByteArray())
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
