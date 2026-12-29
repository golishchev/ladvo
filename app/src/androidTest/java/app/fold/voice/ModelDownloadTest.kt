package app.fold.voice

import android.content.Context
import android.content.ContextWrapper
import android.net.NetworkCapabilities
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.util.UUID

/** Small, isolated fixtures. No network calls and no changes to the user's model directory. */
internal fun testModelDownloads(context: Context, results: Bundle) {
    val root = File(context.cacheDir, "model-test-${UUID.randomUUID()}")
    check(root.mkdirs())
    val hash = "bef57ec7f53a6d40beb640a780a639c83bc29ac8a9816f1fc6c5c6dcd93c4721" // abcdef
    val spec = QWEN_MODEL.copy(size = 6L, sha256 = hash)
    val slot = ModelSlot(root, spec)
    val downloads = ModelDownloads(context)
    check(GIGA_MODEL.url == "https://ladvo.ru/models/giga-0f61ec8ca695.onnx")
    check(QWEN_MODEL.url == "https://ladvo.ru/models/qwen-c3ef5827b322.gguf")
    check(GIGA_MODEL.size == 242080937L && QWEN_MODEL.size == 590057728L)
    check(STREAM_MODEL.url == "https://ladvo.ru/models/stream-90cf4d5f9a7c.bin")
    check(STREAM_MODEL.size == 251696297L)
    val models = listOf(GIGA_MODEL, QWEN_MODEL, STREAM_MODEL)
    check(models.map { it.job }.distinct().size == 3)
    for (item in models) {
        val job = downloads.scheduleInfo(item, local = false)
        check(job.id != Updates.NOW && job.id != Updates.DAILY && job.id == item.job)
        check(job.isPersisted && !job.isPeriodic && job.requiredNetwork != null)
        check(!job.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        check(downloads.scheduleInfo(item, local = true).requiredNetwork == null)
    }
    results.putString("models_parallel_any_network", "OK")

    val seen = mutableListOf<Pair<ModelStage, Long>>()
    val offline: (URL) -> HttpURLConnection = { error("Unexpected network call") }
    fun response(data: String, resume: Boolean = false): (URL) -> HttpURLConnection = { link ->
        check(link.toString() == spec.url)
        object : HttpURLConnection(link) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                check(!instanceFollowRedirects && getRequestProperty("Authorization") == null)
                check(getRequestProperty("Range") == if (resume) "bytes=3-" else null)
                return if (resume) 206 else 200
            }
            override fun getHeaderField(name: String?) =
                if (resume && name == "Content-Range") "bytes 3-5/6" else null
            override fun getContentLengthLong() = data.length.toLong()
            override fun getInputStream() = object : ByteArrayInputStream(data.toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int) =
                    super.read(buffer, offset, minOf(3, length))
            }
        }
    }
    fun load(open: (URL) -> HttpURLConnection, active: () -> Boolean = { true }) {
        slot.fetch(open, active) { stage, bytes ->
            check(!slot.ready && !slot.file.exists())
            seen.add(stage to bytes)
        }
    }
    try {
        check(!slot.ready && !slot.local && slot.downloaded == 0L)
        check(runCatching { load(response("abcdef")) { slot.partial.length() < 3L } }
            .exceptionOrNull() is InterruptedIOException)
        check(!slot.ready && slot.partial.readText() == "abc" && slot.downloaded == 3L)
        load(response("def", resume = true))
        check(slot.ready && slot.file.readText() == "abcdef" && !slot.partial.exists())
        check(ModelStage.DOWNLOADING to 6L in seen && ModelStage.VERIFYING to 6L in seen)
        load(offline)
        check(slot.file.delete())
        check(runCatching { load(response("wrong!")) }.exceptionOrNull() is ProtocolException)
        check(!slot.ready && !slot.partial.exists() && !slot.file.exists())
        slot.partial.writeText("abcdef")
        check(slot.local)
        seen.clear()
        check(runCatching { load(offline) { seen.none { it.first == ModelStage.VERIFYING } } }
            .exceptionOrNull() is InterruptedIOException)
        check(!slot.ready && slot.local)
        load(offline)
        check(slot.ready && slot.file.delete())
        slot.partial.writeText("outdated")
        check(slot.downloaded == 0L)
        load(response("abcdef"))
        check(slot.ready && slot.file.delete())
        results.putString("models_resume_verify_and_reuse", "OK")

        val old = File(root, spec.filename)
        old.writeText("wrong!")
        check(slot.local && !slot.ready)
        check(runCatching { load(offline) }.exceptionOrNull() is IOException)
        check(!slot.ready && !slot.local && !old.exists())
        old.writeText("abcdef")
        load(offline)
        check(slot.ready && slot.file.readText() == "abcdef" && !old.exists())
        check(!ModelSlot(root, GIGA_MODEL).ready)
        results.putString("models_offline_qwen_migration", "OK")

        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = root
        }
        val storage = ModelDownloads(isolated)
        val giga = checkNotNull(storage.slot(GIGA_MODEL.job))
        val qwen = checkNotNull(storage.slot(QWEN_MODEL.job))
        val onlySpeech = GIGA_MODEL.size + 16L * 1024 * 1024
        check(storage.hasRoom(giga, onlySpeech) && !storage.hasRoom(qwen, onlySpeech))
        check(!storage.hasRoom(giga, onlySpeech - 1))
        giga.partial.writeBytes(byteArrayOf(42))
        check(storage.hasRoom(giga, onlySpeech - 1))
        check(storage.hasRoom(qwen, onlySpeech - 1 + QWEN_MODEL.size))
        check(!storage.hasRoom(qwen, onlySpeech - 2 + QWEN_MODEL.size))
        if (!BuildConfig.BUNDLED_STREAM) {
            val stream = checkNotNull(storage.slot(STREAM_MODEL.job))
            val all = onlySpeech - 1 + QWEN_MODEL.size + STREAM_MODEL.size
            check(!storage.hasRoom(stream, all - 1) && storage.hasRoom(stream, all))
            val live = SpeechOptions(Voice.GIGA, MIXED, Editor.ORIGINAL, Style.CLEAN, "", false, 1000, streaming = true)
            val paused = live.copy(streaming = false)
            check(live.forSession(root) == null)
            check(live.copy(voice = Voice.BASIC, streaming = false).forSession(root)?.voice == Voice.BASIC)
            fun markReady(model: ModelSlot) {
                java.io.RandomAccessFile(model.file, "rw").use { it.setLength(model.spec.size) }
            }
            markReady(giga)
            check(live.forSession(root) == paused && live.streaming)
            markReady(stream)
            check(live.forSession(root) == live && paused.forSession(root) == paused)
            check(giga.file.delete() && paused.forSession(root) == null && live.forSession(root) == live)
            results.putString("stream_ready_and_pause_fallback", "OK")
        }
        results.putString("models_storage_priority", "OK")
        val options = SpeechOptions(Voice.GIGA, MIXED, Editor.QWEN, Style.CLEAN, "", true, 1000)
        val prepared = Terms(Terms.examples).prepare("Проверь код ревью.", MIXED)
        val noCloud = lazy<CloudEditor> { error("Unexpected cloud access") }
        runBlocking {
            for (editor in listOf(Editor.QWEN, Editor.ORIGINAL)) {
                PhraseWorker(isolated, options.copy(editor = editor), noCloud).use { worker ->
                    val edited = worker.edit(prepared)
                    if (editor == Editor.QWEN) check(edited == null && "Qwen" in worker.fallbackNotice)
                    else check(edited == prepared.text)
                    check(finishText(edited ?: prepared.text, true) == "Проверь code review")
                }
            }
        }
        check(!noCloud.isInitialized())
        results.putString("models_local_fallback", "OK")
    } finally {
        root.deleteRecursively()
    }
}
