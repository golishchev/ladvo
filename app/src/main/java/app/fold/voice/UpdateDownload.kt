package app.fold.voice

import android.net.Network
import android.util.JsonReader
import android.util.JsonToken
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

internal data class AppRelease(
    val versionCode: Long, val versionName: String, override val size: Long, override val sha256: String
) : DownloadAsset {
    init {
        require(versionCode in 1L..Int.MAX_VALUE && size in 1L..Int.MAX_VALUE)
        require(Regex("""[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}""").matches(versionName))
        require(Regex("[0-9a-f]{64}").matches(sha256))
    }

    override val url get() = "https://ladvo.ru/releases/ladvo-$versionName-arm64.apk"
}

internal object UpdateDownload {
    private const val MAX_MANIFEST = 4096

    fun latest(network: Network): AppRelease = latest(network::openConnection)

    fun fetch(network: Network, release: AppRelease, file: File, active: () -> Boolean) {
        fetch(network::openConnection, release, file, active)
    }

    private inline fun <T> request(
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

    internal fun latest(open: (URL) -> URLConnection): AppRelease =
        request(open, "https://ladvo.ru/updates.json") { response ->
            if (response.responseCode != 200) throw ProtocolException("Invalid update response")
            val data = response.inputStream.use { it.readNBytes(MAX_MANIFEST + 1) }
            require(data.size <= MAX_MANIFEST)
            val fields = mutableMapOf<String, String>()
            JsonReader(data.decodeToString(throwOnInvalidSequence = true).reader()).use { json ->
                json.beginObject()
                while (json.hasNext()) {
                    val name = json.nextName()
                    val type = when (name) {
                        "size", "versionCode" -> JsonToken.NUMBER
                        "versionName", "packageName", "sha256" -> JsonToken.STRING
                        else -> throw ProtocolException("Unknown release field")
                    }
                    require(name !in fields && json.peek() == type)
                    fields[name] = json.nextString()
                }
                json.endObject()
                require(json.peek() == JsonToken.END_DOCUMENT)
            }
            require(fields.size == 5 && fields["packageName"] == "app.fold.voice")
            AppRelease(fields.getValue("versionCode").toLong(), fields.getValue("versionName"),
                fields.getValue("size").toLong(), fields.getValue("sha256"))
        }

    internal fun fetch(open: (URL) -> URLConnection, release: AppRelease, file: File, active: () -> Boolean) =
        transfer(open, release, file, active, {}, {})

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
