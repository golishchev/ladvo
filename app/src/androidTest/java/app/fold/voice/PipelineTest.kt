package app.fold.voice

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Real offline ASR, language detection, endpointing, and LLM on bundled synthetic speech. */
internal fun testPipeline(context: Context, results: Bundle) = runBlocking {
    val wav = context.assets.open("test.wav").use { it.readBytes() }
    val start = wav.toString(Charsets.ISO_8859_1).indexOf("data") + 8
    check(start > 8)
    val pcm = ByteBuffer.wrap(wav, start, wav.size - start).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val speech = FloatArray(pcm.remaining()) { pcm.get() / 32768f }
    // Feed identical samples and measure endpoint positions, independent of CPU speed.
    val endings = PAUSES.keys.map { pause ->
        PhraseDetector(context, pause).use { detector ->
            val frame = FloatArray(512)
            var boundary = 0
            var offset = 0
            while (offset < speech.size + 40000) {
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
    check(kotlin.math.abs(endings[1] - endings[0] - 500) <= 32)
    check(kotlin.math.abs(endings[2] - endings[1] - 1000) <= 32)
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
    var count = 0
    var fallbacks = 0
    var startCount = 0
    var stopCount = 0
    SpeechSession(context, { stream }).run(options, { startCount++ }, {}, { raw, result ->
        check(raw.contains("завтра", true))
        check(result.isNotBlank() && !result.endsWith('.'))
        results.putString("synthetic_${++count}", result)
    }, { fallbacks++ }, { error(it) }, {
        check(stream.closed)
        stopCount++
    })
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
    val mixed = "Давайте проверим code review в пятницу в 15:30."
    val edited = qwenEdit(context, instruction(Style.CLEAN, "", MIXED), mixed)
    results.putString("mixed_sample", edited)
    check(safeEdit(mixed, edited, MIXED))
    results.putString("pipeline", "OK")
}
