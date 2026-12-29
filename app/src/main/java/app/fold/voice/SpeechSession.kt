package app.fold.voice

import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class SpeechOptions(
    val voice: Voice,
    val language: String,
    val editor: Editor,
    val style: Style,
    val custom: String,
    val noPeriod: Boolean,
    val pauseMs: Int,
    val googleSpeechBeta: Boolean = false,
    val streaming: Boolean = false
) {
    /** Freeze the mode for one recording. A later download must never reset the user's preference. */
    internal fun forSession(root: File): SpeechOptions? {
        if (voice != Voice.GIGA) return this
        if (streaming && (BuildConfig.BUNDLED_STREAM || ModelSlot(root, STREAM_MODEL).ready)) return this
        if (!ModelSlot(root, GIGA_MODEL).ready) return null
        return copy(streaming = false)
    }

    companion object {
        const val STREAMING = "streaming"
        const val GOOGLE_SPEECH = "googleSpeechBeta"

        fun read(prefs: SharedPreferences): SpeechOptions {
            val language = prefs.getString("lang", MIXED) ?: MIXED
            val google = prefs.getBoolean(GOOGLE_SPEECH, false)
            val voice = if (!google || language == MIXED) Voice.GIGA else
                Voice.valueOf(prefs.getString(voicePreference(language), null) ?: "GIGA")
            val selection = StyleSelection.read(prefs)
            return SpeechOptions(
                voice, language,
                OpenAiAccess.editor(prefs),
                selection.style, selection.custom,
                prefs.getBoolean("noPeriod", false),
                prefs.getInt("pauseMs", 1000).takeIf { it in PAUSES } ?: 1000,
                google, voice == Voice.GIGA && prefs.getBoolean(STREAMING, true)
            )
        }
    }
}

// Strip a single full stop, including before closing punctuation. Keep ellipses intact.
fun finishText(input: String, noPeriod: Boolean): String {
    if (!noPeriod) return input
    val end = input.indexOfLast { !it.isWhitespace() && it !in "»”’\"')]}" }
    return if (end > 0 && input[end] == '.' && input[end - 1] != '.')
        input.removeRange(end, end + 1)
    else input
}

/** All engines receive exactly the same PCM segment. No audio file or clipboard. */
private suspend fun recognizeGoogle(voice: Voice, locale: String, audio: FloatArray) =
    withTimeout(18000) {
        voiceClient(voice, locale).use { client ->
            val (read, write) = ParcelFileDescriptor.createPipe()
            val result = mutableListOf<String>()
            AudioSource.fromPfd(read, AudioSource.Mode.ONE_SHOT).use { source ->
                val writer = launch(Dispatchers.IO) {
                    ParcelFileDescriptor.AutoCloseOutputStream(write).use { sink ->
                        val bytes = ByteBuffer.allocate(audio.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                        audio.forEach { bytes.putShort((it * 32767).toInt().toShort()) }
                        sink.write(bytes.array())
                    }
                }
                try {
                    val request = speechRecognizerRequest { audioSource = source }
                    client.startRecognition(request).collect {
                        when (it) {
                            is SpeechRecognizerResponse.FinalTextResponse -> result.add(it.text)
                            is SpeechRecognizerResponse.ErrorResponse -> throw it.e
                            else -> Unit
                        }
                    }
                } finally { writer.cancel() }
            }
            result.joinToString(" ").trim()
        }
    }

/** One ordered consumer keeps the cursor edits independent of microphone capture. */
internal class PhraseWorker(
    private val context: Context,
    private val options: SpeechOptions,
    private val cloud: Lazy<CloudEditor> = lazy {
        CloudEditor(context.getSharedPreferences("options", Context.MODE_PRIVATE), OpenAiKey(context))
    }
) : AutoCloseable {
    private val checkLanguage = LanguageGuard(options.language)
    private val gigaFile = ModelSlot(context.noBackupFilesDir, GIGA_MODEL)
    private val qwenFile = ModelSlot(context.noBackupFilesDir, QWEN_MODEL)
    private val giga = lazy { GigaRecognizer(context) }
    private val qwen = lazy { QwenEditor(context) }
    var fallbackNotice = "Не удалось проверить правку."
        private set

    fun warmUp() {
        if (options.voice == Voice.GIGA && !options.streaming) giga.value
        if (options.editor == Editor.QWEN && qwenFile.ready) runCatching { qwen.value }
    }

    suspend fun recognize(audio: FloatArray, streamed: String? = null): String? {
        if (options.streaming && streamed != null && checkLanguage.accepts(streamed)) return streamed
        suspend fun attempt(block: suspend () -> String): String? = try {
            block().takeIf { checkLanguage.accepts(it) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        val kind = options.voice
        if (options.googleSpeechBeta && kind != Voice.GIGA) {
            attempt { recognizeGoogle(kind, options.language, audio) }?.let { return it }
        }
        if (gigaFile.ready) {
            // An isolated language mismatch should not keep a second acoustic model
            // resident for the rest of the session. Cache CTC only on a hard fallback.
            val text = if (options.streaming && streamed != null && !giga.isInitialized())
                GigaRecognizer(context).use { it.transcribe(audio) }
            else giga.value.transcribe(audio)
            if (checkLanguage.accepts(text)) return text
        }
        if (!options.googleSpeechBeta) return null
        // Retry from the same waveform. Translating a bad transcript would invent words.
        val locales = if (options.language == MIXED) listOf("ru-RU", "en-US") else listOf(options.language)
        for (locale in locales) {
            if (kind == Voice.BASIC && locale == options.language) continue
            attempt { recognizeGoogle(Voice.BASIC, locale, audio) }?.let { return it }
        }
        return null
    }

    suspend fun edit(phrase: Terms.Prepared, selection: StyleSelection = StyleSelection(options.style, options.custom)): String? {
        val raw = phrase.text
        if (options.editor == Editor.ORIGINAL) return raw
        if (options.editor == Editor.QWEN && !qwenFile.ready) {
            fallbackNotice = "Qwen ещё не загружена."
            return null
        }
        fallbackNotice = "Не удалось проверить правку."
        // A paid request must not be retried implicitly.
        repeat(if (options.editor == Editor.OPENAI) 1 else 2) { pass ->
            try {
                currentCoroutineContext().ensureActive()
                val edited = if (options.editor == Editor.OPENAI) {
                    cloud.value.edit(instruction(selection.style, selection.custom, options.language), raw)
                } else qwen.value.edit(selection, options.language, raw, punctuationOnly = pass != 0)
                if (options.editor == Editor.QWEN &&
                    !keepsQwenDetails(raw, edited, selection.style, punctuationOnly = pass != 0)) return@repeat
                if (phrase.preserves(edited) && safeEdit(raw, edited, options.language) &&
                    checkLanguage.accepts(edited)) return edited
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (options.editor == Editor.OPENAI) {
                    fallbackNotice = (e as? CloudFailure)?.notice ?: "Нет ответа от OpenAI."
                }
                return null
            }
        }
        return null
    }

    override fun close() {
        if (qwen.isInitialized()) qwen.value.close()
        if (giga.isInitialized()) giga.value.close()
        checkLanguage.close()
    }
}

internal const val MAX_PENDING_PHRASES = 12

internal class SpeechSession(
    context: Context,
    private val input: () -> PcmStream = { Microphone() },
    private val standby: StreamStandby? = null,
    private val createWorker: (Context, SpeechOptions) -> PhraseWorker = { app, options -> PhraseWorker(app, options) },
    private val onLevel: (Int) -> Unit = {}
) {
    private data class CapturedPhrase(
        val audio: FloatArray, val selection: StyleSelection, val streamed: Deferred<String?>?
    )

    private val app = context.applicationContext
    @Volatile private var stopping = false

    fun stop() { stopping = true }

    suspend fun run(
        options: SpeechOptions,
        onReady: () -> Unit,
        onProcessing: (Boolean) -> Unit,
        onPhrase: (raw: String, edited: String) -> Unit,
        onFallback: (String) -> Unit,
        onRejected: (String) -> Unit = {},
        onCaptureStopped: () -> Unit = {},
        onDraft: (text: String, complete: Boolean) -> Unit = { _, _ -> },
        currentStyle: () -> StyleSelection = { StyleSelection(options.style, options.custom) }
    ) = coroutineScope {
        val phrases = Channel<CapturedPhrase>(MAX_PENDING_PHRASES)
        // Only one phrase owns text in the editor. Keep recognizing the next one
        // while the previous final is being edited, without interleaving their drafts.
        var pending = 0
        var latest = ""
        val stream = if (options.streaming) StreamingPass(this, { GigaStream(app, standby) }) { text ->
            if (!stopping && scriptsAllowed(text, options.language)) {
                latest = finishText(text, options.noPeriod)
                if (pending == 0) onDraft(latest, false)
            }
        } else null
        // Bind the style at the pause (also on Stop), before recognition can lag behind typing.
        suspend fun enqueue(audio: FloatArray) = withContext(Dispatchers.Main.immediate) {
            val captured = CapturedPhrase(audio, currentStyle(), stream?.finish(audio))
            latest = ""
            pending++
            check(phrases.trySend(captured).isSuccess) { "Очередь фраз заполнена" }
        }
        val levels = Channel<Int>(Channel.CONFLATED)
        launch(Dispatchers.Main.immediate) { for (level in levels) onLevel(level) }
        val processor = launch(Dispatchers.Default) {
            createWorker(app, options).use { worker ->
                val terms = Terms.read(app.getSharedPreferences("options", Context.MODE_PRIVATE))
                worker.warmUp()
                for ((audio, selection, streamed) in phrases) {
                    withContext(Dispatchers.Main.immediate) { onProcessing(true) }
                    val raw = worker.recognize(audio, streamed?.await())
                    val prepared = raw?.let { terms.prepare(it, options.language) }
                    if (stream != null && prepared != null && options.editor != Editor.ORIGINAL) {
                        withContext(Dispatchers.Main.immediate) { onDraft(finishText(prepared.text, options.noPeriod), true) }
                    }
                    val edited = prepared?.let { worker.edit(it, selection) }
                    withContext(Dispatchers.Main.immediate) {
                        if (raw == null || prepared == null) onRejected("Не удалось распознать фразу на выбранных языках")
                        else {
                            if (edited == null) onFallback(worker.fallbackNotice)
                            onPhrase(raw, finishText(edited ?: prepared.text, options.noPeriod))
                        }
                        onProcessing(false)
                        pending--
                        if (pending == 0 && !stopping && latest.isNotEmpty()) onDraft(latest, false)
                    }
                }
            }
        }
        try {
            withContext(Dispatchers.IO) {
                if (stopping) return@withContext
                input().use { source ->
                    withContext(Dispatchers.Main.immediate) { onReady() }
                    PhraseDetector(app, options.pauseMs).use { vad ->
                        val frame = FloatArray(512)
                        var frames = 0
                        while (isActive && !stopping && source.read(frame)) {
                            if (++frames % 3 == 0) {
                                val peak = frame.maxOf { kotlin.math.abs(it) }
                                levels.trySend((peak * 300).toInt())
                            }
                            val phrase = vad.accept(frame)
                            if (phrase != null) enqueue(phrase) else stream?.offer(vad)
                        }
                        ensureActive()
                        vad.flush()?.let { enqueue(it) }
                    }
                }
            }
        } finally {
            stream?.close()
            levels.close()
            phrases.close()
            // The microphone is released even if the last phrase is still being edited.
            withContext(NonCancellable + Dispatchers.Main.immediate) { onCaptureStopped() }
        }
        processor.join()
    }
}
