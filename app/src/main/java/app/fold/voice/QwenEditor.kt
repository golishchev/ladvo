package app.fold.voice

import android.content.Context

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
    fun edit(selection: StyleSelection, language: String, input: String, punctuationOnly: Boolean): String {
        check(handle != 0L)
        fun complete(text: String, markers: List<String> = emptyList()): String {
            val prompt = qwenPrompt(selection, language, text, punctuationOnly, markers)
            return prompt.finish(generate(handle, prompt.text.toByteArray())?.decodeToString().orEmpty())
        }
        if (!input.contains(Regex("[А-Яа-яёЁ]")) || "@X" in input) return complete(input)
        val terms = mutableListOf<String>()
        val masked = Regex("[A-Za-z]+(?:[- ][A-Za-z]+)*").replace(input) {
            terms.add(it.value)
            "@X${terms.size}"
        }
        if (terms.isEmpty()) return complete(input)
        val keys = (1..terms.size).map { "@X$it" }
        val result = complete(masked, keys)
        val tag = Regex("@X[0-9]+")
        if (tag.findAll(result).map { it.value }.toList() != keys) return complete(input)
        return tag.replace(result) { terms[it.value.substring(2).toInt() - 1] }
    }

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }
}
