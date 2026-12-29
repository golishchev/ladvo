package app.fold.voice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** One GigaAM v4 E2E RNN-T worker. PCM and all recurrent states belong to one utterance. */
internal class GigaStream(context: Context, private val standby: StreamStandby? = null) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val resources = mutableListOf<AutoCloseable>()
    private fun <T : AutoCloseable> own(value: T): T = value.also { resources.add(it) }

    private val symbols: List<String>
    private val mel: OrtSession
    private val front: Recurrent
    private val encoder: OrtSession
    private val step: Recurrent
    private val predictor: Recurrent
    private val joint: OrtSession

    init {
        try {
            val weights = StreamWeights(context)
            symbols = weights.tokens()
            check(symbols.size == 1025 && symbols.last() == "<blk>")
            fun open(name: String, threads: Int = 1) = own(OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                env.createSession(weights.graph(name), options)
            })
            mel = open("preprocessor")
            front = own(Recurrent(open("stream_frontend")))
            encoder = standby?.take()?.let { own(it) } ?: open("stream_step.int8", 2)
            step = own(Recurrent(encoder))
            predictor = own(Recurrent(open("e2e_decoder"), mapOf("hi" to "ho", "ci" to "co")))
            joint = open("e2e_joint")
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    // A 20 ms analysis window advances by 10 ms. Adjacent 64-frame chunks share 160 samples.
    private val samples = FloatArray(FIRST_BLOCK)
    private var filled = 0
    private val words = StringBuilder()
    val text get() = words.toString().trim()

    fun push(pcm: FloatArray, start: Int = 0) {
        var offset = start
        while (offset < pcm.size) {
            val take = minOf(samples.size - filled, pcm.size - offset)
            pcm.copyInto(samples, filled, offset, offset + take)
            offset += take
            filled += take
            if (filled == samples.size) {
                process(STEPS)
                samples.copyInto(samples, 0, BLOCK, samples.size)
                filled = HOP
            }
        }
    }

    fun finish(): String {
        try {
            if (filled >= 2 * HOP) process(filled / HOP - 1)
            return text
        } finally {
            reset()
        }
    }

    fun reset() {
        filled = 0
        words.clear()
        front.reset()
        step.reset()
        predictor.reset()
    }

    private fun process(count: Int) {
        val n = (count + 1) * HOP
        OnnxTensor.createTensor(env, FloatBuffer.wrap(samples, 0, n), longArrayOf(1, n.toLong())).use { pcm ->
            OnnxTensor.createTensor(env, longArrayOf(n.toLong())).use { length ->
                mel.run(mapOf("waveforms" to pcm, "waveform_lengths" to length)).use { features ->
                    val valid = features.tensor("feature_lengths")
                    check(valid.longBuffer.get().toInt() == count)
                    val bands = features.tensor("features")
                    if (count == STEPS) encode(bands, valid)
                    else {
                        // Pad log-mel columns, not PCM. Zero PCM has a nonzero log energy.
                        val data = bands.floatBuffer
                        val padded = floats(64 * STEPS)
                        repeat(64) { band ->
                            data.limit((band + 1) * count)
                            padded.position(band * STEPS)
                            padded.put(data)
                        }
                        padded.rewind()
                        OnnxTensor.createTensor(env, padded, longArrayOf(1, 64, STEPS.toLong()))
                            .use { encode(it, valid) }
                    }
                }
            }
        }
    }

    private fun encode(features: OnnxTensor, count: OnnxTensor) {
        val input = front.next("features" to features, "feature_lengths" to count)
        val output = step.next("features" to input.tensor("pre_encoded"),
            "feature_lengths" to input.tensor("encoded_lengths"))
        val frames = output.tensor("encoded_lengths").longBuffer.get().toInt()
        val encoded = output.tensor("encoded").floatBuffer
        val stride = encoded.remaining() / DIM
        check(frames in 0..stride)
        val vector = floats(DIM)
        OnnxTensor.createTensor(env, vector, longArrayOf(1, DIM.toLong(), 1)).use { frame ->
            repeat(frames) { t ->
                repeat(DIM) { i -> vector.put(i, encoded[i * stride + t]) }
                decode(frame)
            }
        }
    }

    private fun predict(id: Int) {
        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(id.toLong())), longArrayOf(1, 1)).use {
            predictor.next("x" to it)
        }
    }

    private fun decode(frame: OnnxTensor) {
        val blank = symbols.lastIndex
        if (predictor.output == null) predict(blank)
        repeat(10) { // max_symbols_per_step in the v4 streaming export
            val prediction = checkNotNull(predictor.output).tensor("dec").floatBuffer
            val best = OnnxTensor.createTensor(env, prediction, longArrayOf(1, 320, 1)).use { dec ->
                joint.run(mapOf("enc" to frame, "dec" to dec)).use { result ->
                    val scores = result.tensor("joint").floatBuffer
                    var argmax = blank
                    for (id in 0 until blank) if (scores[id] > scores[argmax]) argmax = id
                    argmax
                }
            }
            if (best == blank) return
            if (best != 0) words.append(symbols[best])
            predict(best)
        }
    }

    /** Keep native outputs alive until their consumer finishes. No per-step JVM copy of the 54 caches. */
    private inner class Recurrent(
        private val graph: OrtSession,
        private val names: Map<String, String> = graph.inputNames.filter { "next_$it" in graph.outputNames }
            .associateWith { "next_$it" }
    ) : AutoCloseable {
        private val zeros = graph.inputInfo.filterKeys { it in names }.mapValues { (_, node) ->
            val spec = node.info as TensorInfo
            val shape = spec.shape.map { if (it < 0) 1L else it }.toLongArray()
            val count = shape.fold(1) { n, v -> n * v.toInt() }
            own(if (spec.type == OnnxJavaType.INT64)
                OnnxTensor.createTensor(env, LongBuffer.allocate(count), shape)
            else OnnxTensor.createTensor(env, floats(count), shape))
        }
        var output: OrtSession.Result? = null
            private set

        fun next(vararg inputs: Pair<String, OnnxTensor>): OrtSession.Result {
            val previous = output
            val feeds = mutableMapOf(*inputs)
            for ((name, next) in names) feeds[name] = previous?.tensor(next) ?: zeros.getValue(name)
            val result = graph.run(feeds)
            output = result
            previous?.close()
            return result
        }

        fun reset() {
            output?.close()
            output = null
        }
        override fun close() = reset()
    }

    private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

    /** Transfer ownership only on a normal stop. A failed graph is never reused. */
    fun keepEncoder() {
        if (standby == null) return
        step.reset()
        if (resources.remove(encoder)) standby.keep(encoder)
    }

    override fun close() {
        for (item in resources.asReversed()) item.close()
        resources.clear()
    }

    companion object {
        const val STEPS = 64
        const val HOP = 160
        const val BLOCK = STEPS * HOP
        const val FIRST_BLOCK = BLOCK + HOP
        private const val DIM = 768
        private fun floats(size: Int) = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
