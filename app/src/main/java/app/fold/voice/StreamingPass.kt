package app.fold.voice

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/**
 * The recorder never waits for an inference step or a model to load. Only immutable,
 * VAD-confirmed prefixes cross this queue. If inference falls behind, coalesce
 * updates and let the final packet supply every sample that has not yet been sent.
 */
internal class StreamingPass(
    scope: CoroutineScope,
    open: () -> GigaStream,
    onDraft: (String) -> Unit
) : AutoCloseable {
    private class Packet(
        val turn: Int,
        val samples: FloatArray,
        val start: Int = 0,
        val final: CompletableDeferred<String?>? = null
    )
    // Reserve a final for each queued phrase and the one under edit. Only one
    // additional prefix can wait, regardless of the speed of microphone input.
    private val queue = Channel<Packet>(MAX_PENDING_PHRASES + 2,
        onUndeliveredElement = { it.final?.complete(null) })
    @Volatile private var prefixWaiting = false
    private var turn = 0 // advanced on Main at the pause, also used to reject late partials
    private var sent = 0

    init {
        scope.launch(Dispatchers.Default) {
            try {
                open().use { engine ->
                    var active = -1
                    var previous = ""
                    for (packet in queue) {
                        try {
                            ensureActive()
                            if (packet.final == null) prefixWaiting = false
                            if (active != packet.turn) {
                                engine.reset()
                                previous = ""
                                active = packet.turn
                            }
                            engine.push(packet.samples, packet.start)
                            if (packet.final != null) {
                                packet.final.complete(engine.finish())
                            } else {
                                val text = engine.text
                                if (text.isNotEmpty() && text != previous) {
                                    previous = text
                                    withContext(Dispatchers.Main.immediate) {
                                        if (packet.turn == turn) onDraft(text)
                                    }
                                }
                            }
                        } catch (error: Throwable) {
                            packet.final?.complete(null)
                            throw error
                        }
                    }
                    ensureActive()
                    engine.keepEncoder()
                }
            } catch (_: Exception) {
                ensureActive()
                // Missing/damaged graph or runtime failure. Leave the microphone running.
            } finally {
                queue.cancel()
            }
        }
    }

    fun offer(detector: PhraseDetector) {
        if (prefixWaiting) return
        val needed = if (sent == 0) GigaStream.FIRST_BLOCK else GigaStream.BLOCK
        val part = detector.confirmedPrefix(sent, needed) ?: return
        prefixWaiting = true
        val result = queue.trySend(Packet(turn, part))
        if (result.isSuccess) sent += part.size
        else prefixWaiting = result.isClosed
    }

    fun finish(audio: FloatArray): Deferred<String?>? {
        val final = CompletableDeferred<String?>()
        val queued = sent <= audio.size &&
            queue.trySend(Packet(turn, audio, sent, final)).isSuccess
        turn++
        sent = 0
        return if (queued) final else null
    }

    override fun close() { queue.close() }
}
