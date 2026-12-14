package app.fold.voice

import android.os.Bundle
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private class UpdateReply(
    url: URL, private val body: String, private val status: Int = 200,
    private val range: String? = null, private val length: Long = -1, private val encoding: String? = null
) : HttpURLConnection(url) {
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy() = false
    override fun getResponseCode() =
        if (status == 206 && getRequestProperty("Range") != "bytes=3-") 416 else status
    override fun getHeaderField(name: String?) = if (name == "Content-Range") range else null
    override fun getContentLengthLong() = length
    override fun getContentEncoding() = encoding
    override fun getInputStream() = object : ByteArrayInputStream(body.toByteArray()) {
        override fun read(buffer: ByteArray, offset: Int, length: Int) =
            super.read(buffer, offset, minOf(3, length))
    }
}

internal fun testUpdateDownload(results: Bundle) {
    val hash = "bef57ec7f53a6d40beb640a780a639c83bc29ac8a9816f1fc6c5c6dcd93c4721" // abcdef
    val json = """{"packageName":"app.fold.voice","versionCode":13,"versionName":"0.7.0","size":6,"sha256":"$hash"}"""
    fun latest(body: String, code: Int = 200) = UpdateDownload.latest { url ->
        check(url.toString() == "https://ladvo.ru/updates.json")
        UpdateReply(url, body, code)
    }
    val release = latest(json)
    check(release == AppRelease(13, "0.7.0", 6, hash))
    check(release.url == "https://ladvo.ru/releases/ladvo-0.7.0-arm64.apk")
    for (invalid in listOf(
        json.replace("app.fold.voice", "another.app"), json.replace("0.7.0", "../a"),
        json.replace(hash, hash.uppercase()), json.replace(":13", ":0"),
        json.replace(":6", ":\"6\""), json.replace(":6", ":9999999999"),
        json.replace(":6", ":6.5"), json.replace(":6", ":6,\"size\":6"),
        json.replace(":6", ":6,\"url\":\"https://example.org\""),
        json + "{}", json + " ".repeat(4096)
    )) check(runCatching { latest(invalid) }.isFailure)
    check(runCatching { latest(json, 302) }.isFailure)
    results.putString("update_manifest", "OK")

    val file = File.createTempFile("ladvo-download-", ".part")
    fun download(body: String, code: Int = 200, range: String? = null, length: Long = -1, encoding: String? = null,
                 active: () -> Boolean = { true }) {
        UpdateDownload.fetch({ url ->
            check(url.toString() == release.url)
            UpdateReply(url, body, code, range, length, encoding)
        }, release, file, active)
    }
    fun fails(action: () -> Unit) = check(runCatching(action).exceptionOrNull() is IOException)
    try {
        fails { download("abcdef") { file.length() < 3 } }
        check(file.readText() == "abc")
        fails { download("abc") }
        fails { download("def", 206, "bytes 3-5/6") { false } }
        fails { download("def", 206, "bytes 1-3/6") }
        fails { download("def", 206, "bytes 3-5/7") }
        fails { download("def", 206, "bytes 3-5/6", 4) }
        fails { download("abcdef", 302) }
        fails { download("abcdef", 200, "bytes 0-5/6") }
        fails { download("abcdef", encoding = "gzip") }
        check(file.readText() == "abc")
        download("def", 206, "bytes 3-5/6", 3)
        check(file.readText() == "abcdef")
        UpdateDownload.fetch({ error("Complete file requested again") }, release, file) { true }
        file.writeText("bad")
        val corrupt = runCatching { download("def", 206, "bytes 3-5/6") }.exceptionOrNull()
        check(corrupt is java.net.ProtocolException)
        check(!file.exists())
        file.writeText("bad")
        download("abcdef") // Server ignored Range and sent the entire APK.
        check(file.readText() == "abcdef")
        file.writeText("abcdeg")
        fails { download("abcdef") }
        check(!file.exists())
        fails { download("abcdefg") }
        check(file.length() <= release.size)
        results.putString("update_resume_and_sha256", "OK")
    } finally {
        file.delete()
    }
}
