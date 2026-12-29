package app.fold.voice

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID

internal fun testPauseOptions(context: Context, results: Bundle) {
    val name = "pauses-${UUID.randomUUID()}"
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    try {
        val defaults = SpeechOptions.read(prefs)
        check(defaults.pauseMs == 1000)
        check(defaults.streaming)
        prefs.edit().putBoolean(SpeechOptions.STREAMING, false).apply()
        check(!SpeechOptions.read(prefs).streaming)
        prefs.edit().putBoolean(SpeechOptions.STREAMING, true).apply()
        check(SpeechOptions.read(prefs).streaming)
        results.putString("stream_preferences", "OK")
        check(defaults.voice == Voice.GIGA && defaults.editor == Editor.QWEN)
        results.putString("default_giga_qwen", "OK")
        for ((saved, expected) in mapOf(500 to 1000, 1000 to 1000, 2000 to 2000, 3000 to 3000, 9000 to 1000)) {
            prefs.edit().putInt("pauseMs", saved).apply()
            check(SpeechOptions.read(prefs).pauseMs == expected)
        }
        results.putString("pause_preferences", "OK")
    } finally {
        context.deleteSharedPreferences(name)
    }
}

/** Real offline ASR, language detection, endpointing, and LLM on bundled synthetic speech. */
internal fun syntheticSpeech(context: Context): FloatArray {
    val wav = context.assets.open("test.wav").use { it.readBytes() }
    val start = wav.toString(Charsets.ISO_8859_1).indexOf("data") + 8
    check(start > 8)
    val pcm = ByteBuffer.wrap(wav, start, wav.size - start).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return FloatArray(pcm.remaining()) { pcm.get() / 32768f }
}

internal fun testPipeline(context: Context, results: Bundle) = runBlocking {
    val speech = syntheticSpeech(context)
    // Feed identical samples and measure endpoint positions, independent of CPU speed.
    check(PAUSES.keys.toList() == listOf(1000, 2000, 3000))
    val endings = PAUSES.keys.map { pause ->
        PhraseDetector(context, pause).use { detector ->
            val frame = FloatArray(512)
            var boundary = 0
            var offset = 0
            while (offset < speech.size + 64000) {
                frame.fill(0f)
                if (offset < speech.size)
                    speech.copyInto(frame, 0, offset, minOf(speech.size, offset + frame.size))
                offset += frame.size
                if (detector.accept(frame) != null) boundary = offset / 16
            }
            check(boundary > 0)
            boundary
        }
    }
    check(endings.zipWithNext().all { (a, b) -> kotlin.math.abs(b - a - 1000) <= 32 })
    results.putString("pause_endpoints_ms", endings.joinToString())
    val audio = speech + FloatArray(24000) + speech
    val stream = object : PcmStream {
        var offset = 0
        override fun read(frame: FloatArray): Boolean {
            if (offset >= audio.size) return false
            frame.fill(0f)
            audio.copyInto(frame, 0, offset, minOf(audio.size, offset + frame.size))
            offset += frame.size
            return true
        }
        var closed = false
        override fun close() { closed = true }
    }
    val options = SpeechOptions(Voice.GIGA, MIXED, Editor.QWEN, Style.CLEAN, "", true, 1000)
    // Expose each verified file to a separate test directory in turn. The worker must
    // pick up Qwen on the next phrase without restarting the dictation session.
    val folder = Files.createTempDirectory(context.cacheDir.toPath(), "model-arrival").toFile()
    try {
        val fixture = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = folder
        }
        fun expose(spec: ModelAsset) {
            val original = ModelSlot(context.noBackupFilesDir, spec)
            check(original.ready) { "Wait for ${spec.title} to finish downloading before the pipeline test" }
            val destination = ModelSlot(folder, spec).file
            destination.parentFile!!.mkdirs()
            Files.createSymbolicLink(destination.toPath(), original.file.toPath())
        }
        expose(GIGA_MODEL)
        PhraseWorker(fixture, options).use { worker ->
            worker.warmUp()
            val first = checkNotNull(worker.recognize(speech))
            check(first.contains("завтра", true))
            val phrase = Terms(Terms.examples).prepare(first, MIXED)
            check(worker.edit(phrase) == null && "Qwen" in worker.fallbackNotice)
            expose(QWEN_MODEL)
            check(!worker.edit(phrase).isNullOrBlank())
        }
        results.putString("qwen_arrives_mid_session", "OK")
    } finally {
        folder.deleteRecursively()
    }
    val file = "pipeline-style-${UUID.randomUUID()}"
    val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
    var count = 0
    var fallbacks = 0
    var startCount = 0
    var stopCount = 0
    val styles = mutableListOf<Style>()
    try {
        SpeechSession(context, { stream }).run(options, {
            startCount++
            StyleSelection.select(prefs, Style.CASUAL)
        }, {}, { raw, result ->
            check(raw.contains("завтра", true))
            check(result.isNotBlank() && !result.endsWith('.'))
            results.putString("synthetic_${++count}", result)
        }, { fallbacks++ }, { error(it) }, {
            check(stream.closed)
            stopCount++
        }, currentStyle = {
            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            StyleSelection.read(prefs).also { styles.add(it.style) }
        })
        check(styles == listOf(Style.CASUAL, Style.CASUAL))
        check(SpeechOptions.read(prefs).style == Style.CASUAL)
        results.putString("persistent_phrase_style", "OK")
    } finally { context.deleteSharedPreferences(file) }
    check(startCount == 1 && stopCount == 1)
    results.putString("capture_lifecycle", "OK")
    check(count == 2)
    check(fallbacks == 0) { "Qwen skipped ${fallbacks} phrase(s)" }
    results.putInt("fallbacks", fallbacks)
    LanguageGuard(MIXED).use { verifier ->
        check(verifier.accepts("Обсудим API и code review завтра после встречи."))
        check(!verifier.accepts("Бүгін жұмысты аяқтаймыз."))
        check(!verifier.accepts("Buenos días, mañana estaremos en Madrid."))
        check(!scriptsAllowed("Привет", "en-US"))
        check(!scriptsAllowed("How are you?", "ru-RU"))
        check(!safeEdit("Пришли code review завтра", "Пришли обзор завтра", MIXED))
        check(!safeEdit("Не звони в 16:00", "Звони в 16:00", MIXED))
        check(!safeEdit("Встреча в 17", "Встреча в 16", MIXED))
    }
    results.putString("languages", "OK")
    PhraseWorker(context, options).use { worker ->
        // Exercise the actual local decoder, including the opening and edit guards.
        for ((spoken, expected) in listOf(
            "Мы вчера ходил в магазин." to "Мы вчера ходили в магазин",
            "Я хотеть купить хлеб." to "Я хочу купить хлеб"
        )) {
            val corrected = checkNotNull(worker.edit(Terms.Prepared(spoken)))
            check(corrected.trimEnd('.') == expected) { "Unexpected correction: $corrected" }
        }
        results.putString("qwen_agreement", "OK")
        val request = "до 15 часов проверь договор отправь счёт и напиши мне"
        val addressed = checkNotNull(worker.edit(Terms.Prepared(request)))
        val words = Regex("[а-яё]+").findAll(addressed.lowercase()).map { it.value }.toSet()
        check(words.containsAll(listOf("проверь", "отправь", "напиши")))
        results.putString("qwen_keeps_address", "OK")

        val mixed = "Давайте проверим code review в пятницу в 15:30."
        val edited = checkNotNull(worker.edit(Terms.Prepared(mixed)))
        results.putString("mixed_sample", edited)
        check(safeEdit(mixed, edited, MIXED))

        val tasks = Terms.Prepared("нужно купить молоко забрать посылку и позвонить маме")
        val notes = checkNotNull(worker.edit(tasks, StyleSelection(Style.NOTES, "")))
        check(notes.lines().count { it.trimStart().startsWith("- ") } >= 2)
        check(listOf("молоко", "посылк", "маме").all { notes.contains(it, ignoreCase = true) })
        results.putString("qwen_list_actions", "OK")
    }
    results.putString("pipeline", "OK")
}
