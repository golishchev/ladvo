package app.fold.voice

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset
import javax.net.ssl.HttpsURLConnection

/** /models is scoped to the key, but doesn't identify the endpoints each ID supports. */
internal object OpenAiModels {
    private val snapshot = Regex("""-\d{4}-\d{2}-\d{2}$""")
    private val text = Regex("""gpt-(?:4o(?:-mini)?|4\.1(?:-mini)?|(?:[5-9]|[1-9]\d+)(?:\.\d+)?(?:-(?:mini|nano|pro|luna|terra|sol|astra))?)""")
    // Some list responses omit shutdown_date. Keep old aliases out of new selections.
    private val retired = setOf("gpt-5", "gpt-5-nano", "gpt-5-mini", "gpt-5-pro")

    fun supported(id: String): Boolean {
        if (!validOpenAiModel(id)) return false
        val family = id.replace(snapshot, "")
        return family == "chat-latest" || (text.matches(family) && family !in retired)
    }

    fun parse(response: JSONObject, today: LocalDate = LocalDate.now(ZoneOffset.UTC)): List<String> {
        val data = response.optJSONArray("data") ?: throw CloudFailure("Не удалось прочитать список моделей.")
        val result = mutableSetOf<String>()
        for (i in 0 until data.length()) {
            val entry = data.optJSONObject(i) ?: continue
            val id = entry.optString("id")
            if (!supported(id)) continue
            if (!entry.isNull("shutdown_date")) {
                val date = runCatching { LocalDate.parse(entry.getString("shutdown_date")) }.getOrNull()
                if (date == null || !date.isAfter(today)) continue
            }
            result.add(id)
        }
        // Keep moving aliases together. Fixed snapshots follow, still available by exact ID.
        return result.sortedWith(compareBy<String> { snapshot.containsMatchIn(it) }.thenByDescending { it })
    }

    fun failure(code: Int) = CloudFailure(when (code) {
        401 -> "OpenAI отклонил ключ. Проверьте его или замените."
        403 -> "Нет доступа к списку моделей. Проверьте права ключа и доступ к OpenAI."
        429 -> "OpenAI ограничил частоту запросов. Попробуйте позже."
        else -> "OpenAI не вернул список моделей. Попробуйте ещё раз."
    })

    /** Called on IO. No dictation, style or user-entered URL is involved in discovery. */
    suspend fun fetch(key: String): List<String> {
        require(validOpenAiKey(key))
        val connection = URL("https://api.openai.com/v1/models").openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = 10000
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Accept", "application/json")
            currentCoroutineContext().ensureActive()
            val code = connection.responseCode
            if (code !in 200..299) throw failure(code)
            val json = connection.inputStream.bufferedReader().use { it.readText() }
            currentCoroutineContext().ensureActive()
            return parse(JSONObject(json))
        } finally {
            connection.disconnect()
        }
    }
}
