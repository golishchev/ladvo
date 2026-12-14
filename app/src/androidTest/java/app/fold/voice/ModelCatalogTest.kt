package app.fold.voice

import android.os.Bundle
import org.json.JSONObject
import java.time.LocalDate

internal fun testModelCatalog(results: Bundle) {
    val response = JSONObject("""{"data":[
        {"id":"gpt-5.4-mini-2026-03-17"}, {"id":"gpt-5.4-mini","shutdown_date":null},
        {"id":"gpt-6.1-terra"}, {"id":"gpt-6-luna"}, {"id":"gpt-6-luna"},
        {"id":"gpt-4o-mini","shutdown_date":"2027-01-14"},
        {"id":"gpt-6.2-sol","shutdown_date":"2026-12-13"},
        {"id":"gpt-6-astra","shutdown_date":"2026-12-01"},
        {"id":"gpt-6.3-astra","shutdown_date":"bad"},
        {"id":"gpt-5-mini"}, {"id":"gpt-5-mini-2025-08-07"},
        {"id":"gpt-4o-mini-tts"}, {"id":"gpt-4o-audio-preview"}, {"id":"gpt-5.3-transcribe"},
        {"id":"gpt-image-2"}, {"id":"gpt-realtime-2"}, {"id":"gpt-4o-transcribe"},
        {"id":"text-embedding-3-small"}, {"id":"whisper-1"}, {"id":"omni-moderation-latest"},
        null,{},{"id":"gpt-6-luna/other"},{"id":"sk-fake-test-key"}
    ]}""")
    val items = OpenAiModels.parse(response, LocalDate.of(2026, 12, 13))
    check(items.toSet() == setOf("gpt-6.1-terra", "gpt-6-luna", "gpt-5.4-mini",
        "gpt-4o-mini", "gpt-5.4-mini-2026-03-17"))
    check(items.size == 5 && items.last() == "gpt-5.4-mini-2026-03-17")
    check(OpenAiModels.parse(JSONObject("""{"data":[]}""")).isEmpty())
    check(runCatching { OpenAiModels.parse(JSONObject()) }.exceptionOrNull() is CloudFailure)
    check(listOf(401, 403, 429, 500).map { OpenAiModels.failure(it).notice }.distinct().size == 4)
    results.putString("model_catalog", "OK")
}
