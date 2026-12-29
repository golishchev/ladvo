package app.fold.voice

import ai.onnxruntime.OrtSession
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicReference

/** Reuse only the stateless encoder graph between nearby taps. Never retain PCM,
 * tokens, RNN state or any of the attention caches. Each checkout gets a new expiry. */
internal class StreamStandby(private val scope: CoroutineScope, private val idleMs: Long = 30_000) {
    private class Entry(val graph: OrtSession)
    private val idle = AtomicReference<Entry?>()

    fun take(): OrtSession? = idle.getAndSet(null)?.graph

    fun keep(graph: OrtSession) {
        val entry = Entry(graph)
        if (!idle.compareAndSet(null, entry)) {
            graph.close()
            return
        }
        // Start the finally block's protection even if the service is already shutting down.
        scope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try { delay(idleMs) }
            finally {
                if (idle.compareAndSet(entry, null)) graph.close()
            }
        }
    }

    fun clear() {
        val graph = take() ?: return
        // The caller can be on the main thread, and the service may be going away.
        scope.launch(NonCancellable + Dispatchers.Default) { graph.close() }
    }
}
