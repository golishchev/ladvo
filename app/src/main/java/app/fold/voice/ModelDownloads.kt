package app.fold.voice

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLConnection

internal data class ModelAsset(
    val job: Int, val title: String, val filename: String, override val size: Long, override val sha256: String
) : DownloadAsset {
    override val url get() = "https://ladvo.ru/models/$filename"
}

internal val GIGA_MODEL = ModelAsset(3003, "GigaAM", "giga-0f61ec8ca695.onnx", 242080937L,
    "0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462")
internal val QWEN_MODEL = ModelAsset(3004, "Qwen", "qwen-c3ef5827b322.gguf", 590057728L,
    "c3ef5827b322c4be08a3a26ce424460d8b37daf593356c2cc1f4e40a7ab0581b")
internal val STREAM_MODEL = ModelAsset(3005, "GigaAM · поток", "stream-90cf4d5f9a7c.bin", 251696297L,
    "90cf4d5f9a7c01eda3dc9e810f7c3dd09e947f7f8252fce1ada66e5764a3ff4b")

// In storage priority order. Separate jobs may still run in parallel.
internal val downloadableModels = buildList {
    add(GIGA_MODEL)
    add(QWEN_MODEL)
    if (!BuildConfig.BUNDLED_STREAM) add(STREAM_MODEL)
}

internal enum class ModelStage { WAITING, DOWNLOADING, VERIFYING, RETRY, NO_SPACE, FAILED, READY }

internal data class ModelProgress(val stage: ModelStage, val model: String, val downloaded: Long, val size: Long)

/** Only a verified file can enter the model directory under its final name. */
internal class ModelSlot(root: File, val spec: ModelAsset) {
    private val directory = File(root, "models")
    val file = File(directory, spec.filename)
    val partial = File(directory, spec.filename + ".part")
    // Earlier versions unpacked Qwen here. Check the whole file before trusting it.
    private val legacy = File(root, spec.filename)
    val ready get() = file.length() == spec.size
    val local get() = partial.length() == spec.size || legacy.length() == spec.size
    val downloaded get() = if (ready || local) spec.size else partial.length().takeIf { it < spec.size } ?: 0L

    fun fetch(open: (URL) -> URLConnection, active: () -> Boolean, report: (ModelStage, Long) -> Unit) {
        if (ready) return
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create model storage")
        if (legacy.length() == spec.size && !legacy.renameTo(partial)) throw IOException("Cannot move old model")
        if (partial.length() < spec.size) report(ModelStage.DOWNLOADING, downloaded)
        AssetDownload.transfer(open, spec, partial, active,
            onBytes = { report(ModelStage.DOWNLOADING, it) },
            onVerify = { report(ModelStage.VERIFYING, spec.size) })
        if (!partial.renameTo(file)) throw IOException("Cannot install model")
    }
}

internal class ModelDownloads(context: Context) {
    private val app = context.applicationContext
    private val root = app.noBackupFilesDir
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val slots = downloadableModels.map { ModelSlot(root, it) }
    fun slot(job: Int) = slots.find { it.spec.job == job }

    // Jobs live outside Activity lifetimes. Rebuild the first snapshot from disk on process restart.
    val progress = states.map { latest ->
        slots.map { slot ->
            latest[slot.spec.job] ?: ModelProgress(if (slot.ready) ModelStage.READY else ModelStage.WAITING,
                slot.spec.title, slot.downloaded, slot.spec.size)
        }
    }

    fun report(slot: ModelSlot, stage: ModelStage, bytes: Long = slot.downloaded) {
        val spec = slot.spec
        states.update { it + (spec.job to ModelProgress(stage, spec.title, bytes, spec.size)) }
    }

    fun scheduleInfo(item: ModelAsset, local: Boolean): JobInfo =
        JobInfo.Builder(item.job, ComponentName(app, ModelJob::class.java)).apply {
            setPersisted(true)
            if (local) setMinimumLatency(0) else setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }.build()

    fun hasRoom(slot: ModelSlot, available: Long = StatFs(root.path).availableBytes): Boolean {
        if (slot.local || slot.ready) return true
        // Streaming must not consume the space needed for basic dictation and editing.
        val reserved = slots.takeWhile { it.spec != slot.spec }.sumOf { it.spec.size - it.downloaded }
        val needed = slot.spec.size - slot.downloaded + reserved
        return available >= needed + 16L * 1024 * 1024
    }

    fun ensure() = schedule(retry = false)
    fun retry() = schedule(retry = true)

    private fun schedule(retry: Boolean) {
        for (slot in slots) {
            if (slot.ready) {
                report(slot, ModelStage.READY)
                continue
            }
            val id = slot.spec.job
            val pending = scheduler.getPendingJob(id)
            val state = states.value[id]?.stage
            val local = slot.local
            // An interrupted verification can resume offline. A bad legacy file needs the network.
            if (pending != null && !(retry && state == ModelStage.RETRY)) {
                if (state == ModelStage.VERIFYING || (pending.requiredNetwork == null) == local) continue
            }
            if (!hasRoom(slot)) {
                report(slot, ModelStage.NO_SPACE)
                continue
            }
            report(slot, if (local) ModelStage.VERIFYING else ModelStage.WAITING)
            val scheduled = runCatching { scheduler.schedule(scheduleInfo(slot.spec, local)) }
            if (scheduled.getOrNull() != JobScheduler.RESULT_SUCCESS) report(slot, ModelStage.FAILED)
        }
    }

    private companion object {
        val states = MutableStateFlow<Map<Int, ModelProgress>>(emptyMap())
    }
}
