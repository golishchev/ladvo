package app.fold.voice

import android.content.Context
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal class StreamWeights(context: Context) {
    private val assets = context.assets
    private val pack = ModelSlot(context.noBackupFilesDir, STREAM_MODEL)

    // Byte ranges in the pinned file assembled by scripts/models.sh. No second copy on disk.
    private fun range(start: Long, end: Long): ByteBuffer {
        check(pack.ready)
        return FileInputStream(pack.file).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, start, end - start)
        }
    }

    fun tokens(): List<String> {
        val stream = if (BuildConfig.BUNDLED_STREAM) assets.open("giga/stream/tokens.e2e.txt") else {
            val bytes = range(251686315, STREAM_MODEL.size)
            ByteArray(bytes.remaining()).also { bytes.get(it) }.inputStream()
        }
        return stream.bufferedReader().use { reader ->
            reader.readLines().mapIndexed { i, line ->
                check(line.substringAfterLast(' ').toInt() == i)
                line.substringBeforeLast(' ').replace('▁', ' ')
            }
        }
    }

    fun graph(name: String): ByteBuffer {
        if (!BuildConfig.BUNDLED_STREAM && name != "preprocessor") return when (name) {
            "stream_frontend" -> range(0, 3228803)
            "stream_step.int8" -> range(3228803, 244373405)
            "e2e_decoder" -> range(244373405, 248973376)
            "e2e_joint" -> range(248973376, 251686315)
            else -> error("Unknown streaming graph")
        }
        val path = if (name == "preprocessor") "giga/preprocessor.onnx"
            else "giga/stream/v4_rnnt_640ms_$name.onnx"
        return assets.openFd(path).use { fd ->
            FileInputStream(fd.fileDescriptor).use { file ->
                file.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
            }
        }
    }
}
