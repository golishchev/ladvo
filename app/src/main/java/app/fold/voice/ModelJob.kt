package app.fold.voice

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.ProtocolException

class ModelJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tasks = mutableMapOf<Int, Job>()
    private val downloads by lazy { ModelDownloads(this) }

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId
        val slot = downloads.slot(id) ?: return false
        tasks[id] = scope.launch {
            var retry = false
            var replaceLocal = false
            try {
                // Stopped network reads can take time to unwind. Only serialize writes to the same file.
                locks.getValue(id).withLock {
                    withContext(Dispatchers.IO) {
                        if (!downloads.hasRoom(slot)) {
                            downloads.report(slot, ModelStage.NO_SPACE)
                            return@withContext
                        }
                        var last = -250L
                        slot.fetch({ url ->
                            val network = params.network ?: throw IOException("Network lost")
                            network.openConnection(url)
                        }, { isActive }) { stage, bytes ->
                            val now = SystemClock.elapsedRealtime()
                            if (stage != ModelStage.DOWNLOADING || now - last >= 250) {
                                ensureActive()
                                downloads.report(slot, stage, bytes)
                                last = now
                            }
                        }
                        ensureActive()
                        downloads.report(slot, ModelStage.READY)
                    }
                }
            } catch (e: Exception) {
                ensureActive()
                val stage = when {
                    e is CancellationException -> throw e
                    !downloads.hasRoom(slot) -> ModelStage.NO_SPACE
                    params.network == null && !slot.local -> {
                        // The legacy model failed verification. Replace the offline job with a download.
                        replaceLocal = true
                        ModelStage.WAITING
                    }
                    e is ProtocolException || e !is IOException -> ModelStage.FAILED
                    else -> {
                        retry = true
                        ModelStage.RETRY
                    }
                }
                downloads.report(slot, stage)
            }
            ensureActive()
            tasks.remove(id)
            jobFinished(params, retry)
            if (replaceLocal) downloads.ensure()
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        tasks.remove(params.jobId)?.cancel()
        val slot = downloads.slot(params.jobId) ?: return false
        downloads.report(slot, if (slot.ready) ModelStage.READY else ModelStage.WAITING)
        return !slot.ready
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        val locks = mapOf(GIGA_MODEL.job to Mutex(), QWEN_MODEL.job to Mutex())
    }
}
