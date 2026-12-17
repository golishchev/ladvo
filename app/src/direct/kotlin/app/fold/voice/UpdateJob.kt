package app.fold.voice

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.ProtocolException

class UpdateJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val tasks = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val updates = Updates(this)
        if (params.jobId == Updates.DAILY && !updates.enabled) return false
        tasks[params.jobId] = scope.launch {
            val retry = try {
                val network = params.network ?: throw IOException("Network lost")
                // A manual check and a periodic one can start together. Only one writes the APK.
                lock.withLock {
                    withContext(Dispatchers.IO) {
                        updates.update(network) { isActive }
                    }
                }
                false
            } catch (e: Exception) {
                // Canceled network IO can finish after Android has replaced this job.
                ensureActive()
                when (e) {
                    is CancellationException -> throw e
                    is Updates.Dictating -> {
                        updates.status("Дождёмся окончания диктовки.")
                        true
                    }
                    is ProtocolException -> {
                        updates.status("Файл обновления не прошёл проверку.")
                        false
                    }
                    is IOException -> {
                        updates.status("Не удалось получить обновление. Попробуем позже.")
                        true
                    }
                    else -> {
                        updates.status("Не удалось установить обновление.")
                        false
                    }
                }
            }
            ensureActive()
            tasks.remove(params.jobId)
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        tasks.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        val lock = Mutex()
    }
}
