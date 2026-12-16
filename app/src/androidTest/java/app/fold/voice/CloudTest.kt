package app.fold.voice

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.util.UUID

/** Isolated credentials and a fake transport; no network or microphone. */
internal fun testCloud(context: Context, results: Bundle) = runBlocking {
    val id = UUID.randomUUID()
    val name = "openai-test-$id"
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val storage = OpenAiKey(context, id)
    val fake = "sk-" + "not-a-real-key".repeat(3)
    val model = "gpt-6-luna"
    val rules = instruction(Style.CASUAL, "", MIXED)
    var expectedRules = rules
    val phrase = "проверить GitHub завтра"
    val response = JSONObject("""{"status":"completed","output":[
        {"type":"reasoning"},{"type":"message","role":"assistant","content":[
            {"type":"output_text","text":"Проверить GitHub завтра."}]}]}""")
    var sent = 0
    val cloud = CloudEditor(prefs, storage) { bearer, body ->
        sent++
        check(bearer == fake && !body.toString().contains(fake))
        check(body.length() == 4 && body.getString("model") == model)
        check(body.getString("instructions") == expectedRules && body.getString("input") == phrase)
        check(!body.getBoolean("store"))
        readResponse(response)
    }
    suspend fun blocked() {
        check(runCatching { cloud.edit(rules, phrase) }.exceptionOrNull() is CloudFailure)
    }
    try {
        // An old or missing model must never authorize another model by default.
        prefs.edit().putString("editor", "OPENAI").apply()
        check(OpenAiAccess.model(prefs) == null && OpenAiAccess.editor(prefs) == Editor.QWEN)
        prefs.edit().putString("model", "gpt-5-mini").putString("openAiApprovedModelV1", "gpt-5-mini").apply()
        check(OpenAiAccess.model(prefs) == null && OpenAiAccess.editor(prefs) == Editor.QWEN)
        check(runCatching { OpenAiAccess.approve(prefs, "gpt-5-mini") }.isFailure)
        for (legacy in listOf("PREVIEW", "FULL", "FAST", "OPENAI", "unknown")) {
            prefs.edit().putString("editor", legacy).apply()
            check(SpeechOptions.read(prefs).editor == Editor.QWEN)
            blocked()
        }
        check(!validOpenAiModel(fake) && !validOpenAiModel("../invalid"))
        check(!validOpenAiModel("gpt-5\n") && validOpenAiModel(model))
        storage.save(fake)
        blocked()
        OpenAiAccess.configure(prefs, model)
        blocked()
        check(sent == 0 && prefs.all.values.none { it == fake })
        check(runCatching { OpenAiAccess.approve(prefs, "wrong") }.isFailure)
        OpenAiAccess.approve(prefs, model)
        check(SpeechOptions.read(prefs).editor == Editor.OPENAI)
        val options = SpeechOptions(Voice.GIGA, MIXED, Editor.OPENAI, Style.CASUAL, "", true, 1000)
        val prepared = Terms(Terms.examples).prepare("проверить гитхаб завтра", MIXED)
        check(prepared.text == phrase)
        PhraseWorker(context, options, lazyOf(cloud)).use { worker ->
            StyleSelection.select(prefs, Style.CUSTOM, "Сохрани названия.")
            val queued = StyleSelection.read(prefs)
            StyleSelection.select(prefs, Style.CUSTOM, "Пиши короче.")
            val changed = StyleSelection.read(prefs)
            StyleSelection.select(prefs, Style.BUSINESS)
            for (snapshot in listOf(queued, changed, StyleSelection.read(prefs), StyleSelection.read(prefs))) {
                expectedRules = instruction(snapshot.style, snapshot.custom, MIXED)
                check(worker.edit(prepared, snapshot) == "Проверить GitHub завтра.")
            }
            check(queued.custom == "Сохрани названия." && changed.custom == "Пиши короче.")
            check(OpenAiAccess.editor(prefs) == Editor.OPENAI && SpeechOptions.read(prefs).style == Style.BUSINESS)
            results.putString("style_snapshot_per_phrase", "OK")
        }
        PhraseWorker(context, options.copy(editor = Editor.ORIGINAL), lazyOf(cloud)).use { worker ->
            check(worker.edit(prepared) == phrase)
        }
        var attempts = 0
        val fault = CloudEditor(prefs, storage) { _, _ ->
            attempts++
            if (attempts == 1) throw CloudFailure("Сбой")
            "Проверить GitHub вчера в 15:00."
        }
        PhraseWorker(context, options, lazyOf(fault)).use { worker ->
            check(worker.edit(prepared) == null && worker.fallbackNotice == "Сбой")
            check(attempts == 1)
            check(worker.edit(prepared) == null && attempts == 2)
        }
        check(sent == 4)
        results.putString("cloud_style_terms_and_fallback", "OK")
        OpenAiAccess.chooseLocal(prefs, Editor.ORIGINAL)
        check(SpeechOptions.read(prefs).editor == Editor.ORIGINAL)
        blocked()
        OpenAiAccess.approve(prefs, model)
        OpenAiAccess.configure(prefs, "gpt-5.4-mini")
        check(SpeechOptions.read(prefs).editor == Editor.QWEN)
        blocked()
        OpenAiAccess.approve(prefs, "gpt-5.4-mini")
        OpenAiAccess.disable(prefs)
        storage.save(fake)
        blocked()
        OpenAiAccess.approve(prefs, "gpt-5.4-mini")
        storage.delete()
        blocked()
        check(sent == 4)
        check(runCatching { readResponse(response.put("status", "incomplete")) }.isFailure)
        check(runCatching { readResponse(JSONObject("""{"status":"completed","output":[]}""")) }.isFailure)
        results.putString("cloud_consent_and_payload", "OK")
    } finally {
        storage.delete()
        context.deleteSharedPreferences(name)
    }
}
