package app.fold.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/** GigaAM v4 CTC E2E, 16 kHz mono. Own one instance per dictation worker. */
internal class GigaRecognizer(context: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val tokens = context.assets.open("giga/tokens.txt").bufferedReader().use { reader ->
        reader.readLines().mapIndexed { id, row ->
            check(row.substringAfterLast(' ').toInt() == id)
            row.substringBeforeLast(' ').replace('▁', ' ')
        }.also { check(it.last() == "<blk>") }
    }
    private val frontend: OrtSession
    private val model: OrtSession

    init {
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            // Map both the bundled frontend and the verified weights without a JVM copy.
            frontend = context.assets.openFd("giga/preprocessor.onnx").use { asset ->
                FileInputStream(asset.fileDescriptor).use { file ->
                    val bytes = file.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                    env.createSession(bytes, options)
                }
            }
            try {
                val weights = ModelSlot(context.noBackupFilesDir, GIGA_MODEL)
                check(weights.ready) { "GigaAM ещё не загружена" }
                model = FileInputStream(weights.file).use { file ->
                    env.createSession(file.channel.map(FileChannel.MapMode.READ_ONLY, 0, GIGA_MODEL.size), options)
                }
            } catch (error: Throwable) {
                frontend.close()
                throw error
            }
        }
    }

    private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

    fun transcribe(samples: FloatArray): String {
        if (samples.size < 320) return "" // The frontend needs 20 ms.
        require(samples.size <= 30 * 16_000)
        // The decoder can emit a spurious character for digital silence.
        if (samples.all { it == 0f }) return ""
        val count = samples.size.toLong()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), longArrayOf(1, count)).use { audio ->
            OnnxTensor.createTensor(env, longArrayOf(count)).use { length ->
                frontend.run(mapOf("waveforms" to audio, "waveform_lengths" to length)).use { mel ->
                    val inputs = mapOf(
                        "features" to mel.tensor("features"),
                        "feature_lengths" to mel.tensor("feature_lengths")
                    )
                    model.run(inputs).use { output ->
                        val frames = output.tensor("encoded_lengths").longBuffer.get().toInt()
                        return decode(output.tensor("log_probs").floatBuffer, frames)
                    }
                }
            }
        }
    }

    private fun decode(scores: FloatBuffer, frames: Int): String {
        check(frames in 0..scores.remaining() / tokens.size)
        val blank = tokens.lastIndex
        var previous = blank
        return buildString {
            repeat(frames) { frame ->
                val start = frame * tokens.size
                var best = 0
                for (id in 1..blank) {
                    if (scores[start + id] > scores[start + best]) best = id
                }
                // CTC merges repeated labels only when no blank separates them.
                if (best != blank && best != previous) append(tokens[best])
                previous = best
            }
        }.trim()
    }

    override fun close() {
        try { model.close() } finally { frontend.close() }
    }
}
