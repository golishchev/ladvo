package app.fold.voice

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URI
import java.net.URL
import java.net.URLConnection
import java.security.MessageDigest
import java.util.HexFormat

internal interface DownloadAsset {
    val url: String
    val size: Long
    val sha256: String
}

internal object AssetDownload {
    internal inline fun <T> request(
        open: (URL) -> URLConnection, url: String, offset: Long = 0, read: (HttpURLConnection) -> T
    ): T {
        val connection = open(URI.create(url).toURL()) as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            if (connection.responseCode in 500..599) throw IOException("Server unavailable")
            val encoding = connection.contentEncoding
            if (encoding != null && !encoding.equals("identity", true))
                throw ProtocolException("Unexpected update encoding")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    /** The caller chooses a private staging file keyed by the expected SHA-256. */
    internal fun transfer(
        open: (URL) -> URLConnection, asset: DownloadAsset, file: File, active: () -> Boolean,
        onBytes: (Long) -> Unit, onVerify: () -> Unit
    ) {
        fun ensureActive() {
            if (!active()) throw InterruptedIOException("Download stopped")
        }
        ensureActive()
        val size = asset.size
        val offset = file.length().takeIf { it <= size } ?: 0L
        val buffer = ByteArray(128 * 1024)
        if (offset < size) request(open, asset.url, offset) { response ->
            val code = response.responseCode
            val range = response.getHeaderField("Content-Range")
            val append = when {
                code == 200 && range == null -> false // The server ignored Range.
                code == 206 && offset > 0 && range == "bytes $offset-${size - 1}/$size" -> true
                else -> throw ProtocolException("Invalid file response")
            }
            var remaining = if (append) size - offset else size
            val length = response.contentLengthLong
            if (length != -1L && length != remaining) throw ProtocolException("Invalid file length")
            response.inputStream.use { input ->
                ensureActive()
                FileOutputStream(file, append).use { output ->
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count > remaining) throw ProtocolException("Excess data")
                        ensureActive()
                        output.write(buffer, 0, count)
                        remaining -= count
                        onBytes(size - remaining)
                    }
                }
            }
            if (remaining != 0L) throw EOFException("Incomplete file")
        }

        // Include any bytes persisted by earlier jobs, even for an already complete file.
        ensureActive()
        onVerify()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            while (true) {
                ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (file.length() != size || HexFormat.of().formatHex(digest.digest()) != asset.sha256) {
            file.delete()
            throw ProtocolException("Checksum mismatch")
        }
        ensureActive()
    }
}
