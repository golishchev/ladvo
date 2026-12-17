package app.fold.voice

import android.net.Network
import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.net.ProtocolException
import java.net.URL
import java.net.URLConnection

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

    internal fun latest(open: (URL) -> URLConnection): AppRelease =
        AssetDownload.request(open, "https://ladvo.ru/updates.json") { response ->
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
        AssetDownload.transfer(open, release, file, active, {}, {})
}
