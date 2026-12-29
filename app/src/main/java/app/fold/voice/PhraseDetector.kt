package app.fold.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer

/** One 16 kHz mono stream. Call accept, flush and close on the same worker. */
internal class PhraseDetector(context: Context, pauseMs: Int) : AutoCloseable {
    private companion object {
        const val FRAME = 512 // 32 ms
        const val HISTORY = 64
        const val PAD = 6 * FRAME // 192 ms on each side
        const val MIN_VOICE = 4 // 128 ms
        const val MAX = 24 * 16000

        fun floats(size: Int) = ByteBuffer.allocateDirect(size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    init { require(pauseMs in PAUSES) }
    private val pause = pauseMs * 16
    private val audio = FloatArray(MAX)
    private var length = 0
    private var lastVoice = 0
    private var voicedFrames = 0

    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        val model = context.assets.open("giga/silero.onnx").use { it.readBytes() }
        env.createSession(model, options)
    }
    private val input = floats(HISTORY + FRAME)
    private val state = floats(2 * 128)
    private val feeds = buildMap {
        put("input", OnnxTensor.createTensor(env, input, longArrayOf(1, input.capacity().toLong())))
        put("state", OnnxTensor.createTensor(env, state, longArrayOf(2, 1, 128)))
        if ("sr" in session.inputNames) {
            put("sr", OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000)), longArrayOf()))
        }
    }

    private fun probability(samples: FloatArray): Float {
        // Silero expects the previous frame's final 64 samples before the new block.
        input.position(HISTORY)
        input.put(samples)
        val score = session.run(feeds).use { outputs ->
            state.rewind()
            state.put((outputs[1] as OnnxTensor).floatBuffer)
            (outputs[0] as OnnxTensor).floatBuffer.get(0)
        }
        input.rewind()
        input.put(samples, FRAME - HISTORY, HISTORY)
        return score
    }

    fun accept(samples: FloatArray): FloatArray? {
        require(samples.size == FRAME)
        val speaking = probability(samples) >= if (voicedFrames == 0) 0.55f else 0.35f
        samples.copyInto(audio, length)
        length += FRAME
        if (speaking) {
            lastVoice = length
            voicedFrames++
        } else if (voicedFrames < MIN_VOICE && length - lastVoice >= 3 * FRAME) {
            // Reject a transient without discarding the lead-in to a possible new word.
            voicedFrames = 0
            lastVoice = 0
            if (length > PAD) {
                audio.copyInto(audio, 0, length - PAD, length)
                length = PAD
            }
        }
        return if (length == MAX || (voicedFrames >= MIN_VOICE && length - lastVoice >= pause))
            finishPhrase() else null
    }

    // Keep trailing silence provisional. If speech resumes it becomes an interior
    // pause, otherwise finishPhrase trims it to PAD. Never stream samples it can trim.
    private val confirmedEnd get() = minOf(length, lastVoice + PAD)

    fun confirmedPrefix(from: Int, minimum: Int): FloatArray? {
        if (voicedFrames < MIN_VOICE || confirmedEnd - from < minimum) return null
        return audio.copyOfRange(from, confirmedEnd)
    }

    private fun finishPhrase(): FloatArray? {
        val result = if (voicedFrames >= MIN_VOICE) audio.copyOf(confirmedEnd) else null
        length = 0
        lastVoice = 0
        voicedFrames = 0
        return result
    }

    fun flush(): FloatArray? {
        repeat(HISTORY) { input.put(it, 0f) }
        repeat(state.capacity()) { state.put(it, 0f) }
        return finishPhrase()
    }

    override fun close() {
        feeds.values.forEach { it.close() }
        session.close()
    }
}
