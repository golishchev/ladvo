package app.fold.voice

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal fun validOpenAiModel(value: String) = !value.contains("sk-", ignoreCase = true) &&
    value.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._:-]{0,99}"))

/** A manual OpenAI choice from 0.4.0 never authorizes automatic transmission. */
internal object OpenAiAccess {
    private const val APPROVED = "openAiApprovedModelV1"

    fun model(prefs: SharedPreferences) = prefs.getString("model", null)
        ?.takeIf(OpenAiModels::supported)

    fun editor(prefs: SharedPreferences): Editor = when (prefs.getString("editor", null)) {
        Editor.ORIGINAL.name -> Editor.ORIGINAL
        Editor.OPENAI.name -> {
            val selected = model(prefs)
            if (selected != null && prefs.getString(APPROVED, null) == selected) Editor.OPENAI else Editor.QWEN
        }
        else -> Editor.QWEN
    }

    fun chooseLocal(prefs: SharedPreferences, editor: Editor) {
        require(editor != Editor.OPENAI)
        prefs.edit().remove(APPROVED).putString("editor", editor.name).apply()
    }

    fun disable(prefs: SharedPreferences) {
        val local = if (editor(prefs) == Editor.ORIGINAL) Editor.ORIGINAL else Editor.QWEN
        // Called on IO before a credential is replaced. Persist revocation first.
        check(prefs.edit().remove(APPROVED).putString("editor", local.name).commit())
    }

    fun configure(prefs: SharedPreferences, model: String) {
        require(OpenAiModels.supported(model))
        disable(prefs)
        prefs.edit().putString("model", model).apply()
    }

    fun approve(prefs: SharedPreferences, model: String) {
        require(OpenAiModels.supported(model) && model == model(prefs))
        prefs.edit().putString(APPROVED, model).putString("editor", Editor.OPENAI.name).apply()
    }
}

internal class CloudFailure(val notice: String) : IOException(notice)

internal fun responsePayload(model: String, rules: String, phrase: String) = JSONObject()
    .put("model", model).put("instructions", rules).put("input", phrase).put("store", false)

internal fun readResponse(response: JSONObject): String {
    if (response.optString("status") != "completed") throw CloudFailure("OpenAI не завершил обработку.")
    val output = response.getJSONArray("output")
    return buildString {
        for (i in 0 until output.length()) {
            val item = output.getJSONObject(i)
            if (item.optString("type") != "message" || item.optString("role") != "assistant") continue
            val parts = item.optJSONArray("content") ?: continue
            for (j in 0 until parts.length()) {
                val part = parts.getJSONObject(j)
                if (part.optString("type") == "output_text") append(part.getString("text"))
            }
        }
    }.trim().ifEmpty { throw CloudFailure("OpenAI не вернул текст.") }
}

internal class CloudEditor(
    private val prefs: SharedPreferences,
    private val key: OpenAiKey,
    private val send: suspend (String, JSONObject) -> String = ::sendResponse
) {
    suspend fun edit(rules: String, text: String): String = withContext(Dispatchers.IO) {
        if (OpenAiAccess.editor(prefs) != Editor.OPENAI) throw CloudFailure("Отправка в OpenAI выключена.")
        val model = OpenAiAccess.model(prefs) ?: throw CloudFailure("Выберите модель OpenAI.")
        val token = try { key.read() } catch (_: Exception) { null }
            ?: throw CloudFailure("Введите ключ OpenAI заново.")
        currentCoroutineContext().ensureActive()
        if (OpenAiAccess.editor(prefs) != Editor.OPENAI || model != OpenAiAccess.model(prefs)) {
            throw CloudFailure("Настройки OpenAI изменились.")
        }
        send(token, responsePayload(model, rules, text))
    }
}

private suspend fun sendResponse(key: String, body: JSONObject): String {
    val c = URL("https://api.openai.com/v1/responses").openConnection() as HttpsURLConnection
    try {
        c.instanceFollowRedirects = false
        c.connectTimeout = 5000
        c.readTimeout = 15000
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer $key")
        c.doOutput = true
        val bytes = body.toString().toByteArray()
        c.setFixedLengthStreamingMode(bytes.size)
        currentCoroutineContext().ensureActive()
        c.outputStream.use {
            currentCoroutineContext().ensureActive()
            it.write(bytes)
        }
        val code = c.responseCode
        if (code !in 200..299) throw CloudFailure(when (code) {
            401 -> "Проверьте ключ OpenAI."
            400, 403, 404 -> "Проверьте модель и доступ к OpenAI."
            429 -> "Достигнут лимит OpenAI."
            else -> "OpenAI недоступен."
        })
        val response = c.inputStream.bufferedReader().use { it.readText() }
        return readResponse(JSONObject(response))
    } finally { c.disconnect() }
}
