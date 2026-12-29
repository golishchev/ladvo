package app.fold.voice

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun testStreaming(context: Context, results: Bundle) {
    val speech = syntheticSpeech(context)
    GigaRecognizer(context).use { ctc ->
        check(ctc.transcribe(speech).contains("завтра", true))
        val times = List(5) { elapsed { ctc.transcribe(speech) } }
        results.putLong("stream_ctc_warm_ms", times.sorted()[2])
    }
    val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val standby = StreamStandby(owner, 3_000)
    val started = SystemClock.elapsedRealtime()
    GigaStream(context, standby).use { engine ->
        results.putLong("stream_open_ms", SystemClock.elapsedRealtime() - started)
        fun decode(chunk: Int): String {
            var offset = 0
            var heardEarly = false
            while (offset < speech.size) {
                val end = minOf(offset + chunk, speech.size)
                engine.push(speech.copyOfRange(offset, end))
                if (end < speech.size && engine.text.isNotBlank()) heardEarly = true
                offset = end
            }
            check(heardEarly)
            val final = engine.finish()
            check(engine.text.isEmpty() && engine.finish().isEmpty())
            check(final.contains("завтра", true)) { "Unexpected synthetic transcript: $final" }
            return final
        }
        for (n in listOf(159, 319, 320, 10_239, 10_399, 10_400, 10_560)) {
            engine.push(speech.copyOf(n))
            engine.finish()
            check(engine.text.isEmpty())
        }
        val reference = decode(512)
        for (n in listOf(10240, 10400, 10560, 20640)) check(decode(n) == reference)
        val times = List(5) {
            engine.push(speech)
            elapsed { check(engine.finish() == reference) }
        }
        results.putLong("stream_tail_warm_ms", times.sorted()[2])
        results.putString("stream_synthetic", reference)
        results.putString("stream_chunk_independence", "OK")
        engine.push(speech)
        check(engine.text.isNotEmpty())
        engine.keepEncoder()
    }
    val next = SystemClock.elapsedRealtime()
    GigaStream(context, standby).use { engine ->
        results.putLong("stream_reopen_ms", SystemClock.elapsedRealtime() - next)
        check(engine.text.isEmpty() && engine.finish().isEmpty())
        engine.push(speech)
        check(engine.finish() == results.getString("stream_synthetic"))
        engine.keepEncoder()
    }
    standby.clear()
    owner.cancel()
    val custom = Terms(Terms.examples + ("колд ревью" to "code review"))
    check(custom.prepare("Давай проверим колд ревью завтра.", MIXED).text ==
        "Давай проверим code review завтра.")
    check(custom.prepare("Не меняй колд ревьюер.", MIXED).text == "Не меняй колд ревьюер.")
    results.putString("stream_exact_dictionary", "OK")
    testStreamBoundaries(context, speech, results)
    runBlocking {
        withTimeout(90_000) {
            testStreamCapture(context, speech, results)
            testStreamRecovery(context, speech, results)
        }
    }
}

private inline fun elapsed(block: () -> Unit): Long {
    val start = SystemClock.elapsedRealtime()
    block()
    return SystemClock.elapsedRealtime() - start
}

private suspend fun testStreamCapture(context: Context, speech: FloatArray, results: Bundle) {
    val audio = speech + FloatArray(24_000) + speech
    val partial = CountDownLatch(1)
    val sent = AtomicInteger()
    val captureEnded = CompletableDeferred<Unit>()
    var previews = 0
    var finals = 0
    var endpoints = 0
    var preview = ""
    lateinit var session: SpeechSession
    val source = object : PcmStream {
        var offset = 0
        var closed = false
        override fun read(frame: FloatArray): Boolean {
            check(offset < audio.size) { "Recording continued after stop" }
            if (offset >= speech.size - 512 && offset < speech.size) {
                check(partial.await(12, TimeUnit.SECONDS)) { "No live transcript during speech" }
                check(finals == 0 && endpoints == 0 && sent.get() == 0)
            }
            frame.fill(0f)
            audio.copyInto(frame, 0, offset, minOf(offset + frame.size, audio.size))
            offset += frame.size
            if (offset >= audio.size) session.stop()
            return true
        }
        override fun close() { closed = true }
    }
    // Consent and network transport are isolated from the app. Hold the editor until
    // the second utterance has been recorded, to exercise slow editing and ordering.
    val id = UUID.randomUUID()
    val name = "stream-editor-$id"
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val storage = OpenAiKey(context, id)
    val fake = "sk-" + "not-a-real-key".repeat(3)
    val model = "gpt-6-luna"
    val styles = listOf(Style.CLEAN, Style.BUSINESS)
    try {
        storage.save(fake)
        OpenAiAccess.configure(prefs, model)
        OpenAiAccess.approve(prefs, model)
        val cloud = CloudEditor(prefs, storage) { key, body ->
            val index = sent.getAndIncrement()
            check(key == fake && body.length() == 4)
            check(body.getString("instructions") == instruction(styles[index], "", MIXED))
            val text = body.getString("input")
            check(text.contains("завтра", true) && text.contains("часов", true))
            captureEnded.await()
            text.trimEnd('.') + "!"
        }
        val options = SpeechOptions(Voice.GIGA, MIXED, Editor.OPENAI, Style.CLEAN, "", true, 1000,
            streaming = true)
        session = SpeechSession(context, { source }, createWorker = { app, settings ->
            // No CTC model in this worker's directory. Both finals must come from RNN-T.
            val noFallback = object : android.content.ContextWrapper(app) {
                override fun getNoBackupFilesDir() = app.cacheDir.resolve("stream-test-$id")
            }
            PhraseWorker(noFallback, settings.copy(googleSpeechBeta = false), lazyOf(cloud))
        })
        session.run(options, {}, {}, { raw, result ->
            check(raw.contains("завтра", true) && result.endsWith('!'))
            check(++finals <= endpoints)
            preview = ""
        }, { error(it) }, { error(it) }, onCaptureStopped = {
            check(source.closed)
            captureEnded.complete(Unit)
        }, currentStyle = {
            StyleSelection(styles[endpoints++], "")
        }, onDraft = { text, complete ->
            preview = text
            if (!complete && text.isNotBlank() && endpoints == 0) {
                previews++
                partial.countDown()
            }
        })
        check(finals == 2 && endpoints == 2 && previews > 0 && preview.isEmpty())
        check(sent.get() == 2)
        results.putInt("stream_previews", previews)
        results.putInt("stream_final_count", finals)
        results.putString("stream_mock_editor_only_after_pause", "OK")
    } finally {
        storage.delete()
        context.deleteSharedPreferences(name)
    }
}

private fun testStreamBoundaries(context: Context, speech: FloatArray, results: Bundle) {
    // An inner pause can be longer than the 192 ms padding. Every streamed prefix
    // must still be byte-for-byte identical to the audio used by the fallback.
    for (pause in PAUSES.keys) {
        val samples = FloatArray(16_384) + speech + FloatArray(5_120) + speech + FloatArray(64_000)
        PhraseDetector(context, pause).use { vad ->
            var prefix = FloatArray(0)
            var count = 0
            for (start in 0..samples.size - 512 step 512) {
                val audio = vad.accept(samples.copyOfRange(start, start + 512))
                if (audio == null) {
                    val min = if (prefix.isEmpty()) GigaStream.FIRST_BLOCK else GigaStream.BLOCK
                    vad.confirmedPrefix(prefix.size, min)?.let { prefix += it }
                } else {
                    check(prefix.isNotEmpty() && prefix.size <= audio.size)
                    check(prefix.contentEquals(audio.copyOf(prefix.size)))
                    check(audio.size - prefix.size <= GigaStream.BLOCK + 512)
                    prefix = FloatArray(0)
                    count++
                }
            }
            check(count == 1 && prefix.isEmpty() && vad.flush() == null)
        }
    }
    results.putString("stream_vad_1_2_3", "OK")
}

private suspend fun testStreamRecovery(context: Context, speech: FloatArray, results: Bundle) = coroutineScope {
    val allowFailure = CountDownLatch(1)
    val pass = StreamingPass(this, {
        check(allowFailure.await(10, TimeUnit.SECONDS))
        throw java.io.IOException("Injected missing encoder")
    }) { error("A failed stream emitted a draft") }
    val replies = try {
        withContext(Dispatchers.Main) { List(MAX_PENDING_PHRASES + 4) { pass.finish(speech) } }
    } finally {
        allowFailure.countDown()
        pass.close()
    }
    check(replies.any { it == null } && replies.any { it != null })
    check(replies.all { it?.await() == null })
    val options = SpeechOptions(Voice.GIGA, MIXED, Editor.ORIGINAL, Style.CLEAN, "", false, 1000, streaming = true)
    PhraseWorker(context, options).use { worker ->
        // Both queue pressure and a wrong-language hypothesis retry the original PCM.
        for (hypothesis in listOf(null, "Бүгін жұмысты аяқтаймыз.")) {
            check(worker.recognize(speech, hypothesis)?.contains("завтра", true) == true)
        }
    }
    results.putString("stream_recovery", "OK")
}
