package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the secure dialog with an isolated keystore alias and an offline catalog. */
internal fun Instrumentation.testOpenAiSettings(screen: Activity, results: Bundle) {
    val id = UUID.randomUUID()
    val name = "settings-test-$id"
    val prefs = screen.getSharedPreferences(name, Context.MODE_PRIVATE)
    val storage = OpenAiKey(screen, id)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val fake = "sk-" + "test-only-".repeat(4)
    val alternative = fake + "new"
    val models = listOf("gpt-6-luna", "gpt-5.4-mini")
    val fetches = AtomicInteger()
    val changes = AtomicInteger()
    val confirmations = AtomicInteger()
    var active: Dialog? = null
    fun <T> ui(block: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
    fun awaitUi(message: String, test: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 6000
        while (!ui(test)) {
            check(SystemClock.uptimeMillis() < until) { message }
            SystemClock.sleep(30)
        }
    }
    fun descendants(view: View): List<View> = if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else listOf(view)
    fun controls() = descendants(checkNotNull(active).window!!.decorView)
    fun texts() = controls().filterIsInstance<TextView>()
    fun get(label: String) = texts().single { it.text.toString() == label }
    fun options() = texts().filter { it.text.toString() in models }.map { it.parent as View }
    fun row(model: String) = get(model).parent as View
    fun field() = controls().filterIsInstance<EditText>().single()
    fun open(activate: Boolean = false, fetch: suspend (String) -> List<String>) = ui {
        active = screen.showOpenAiSettings(scope, prefs, storage, activate,
            { changes.incrementAndGet() }, { confirmations.incrementAndGet() }, fetch)
        check(active.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        check(field().text.isEmpty() && !field().isSaveEnabled)
        check(texts().none { it.text == "Сохранить" || it.text == "Далее" })
    }
    try {
        open { token ->
            check(token == fake)
            fetches.incrementAndGet()
            models
        }
        ui {
            check(options().isEmpty() && texts().any { "Добавьте ключ" in it.text })
            checkPageWidth(screen, checkNotNull(active), field().parent as View)
            field().setText("sk-short")
            check(fetches.get() == 0 && !storage.isSaved())
            // Simulate a paste, without reading or replacing the system clipboard.
            field().setText(fake)
        }
        awaitUi("No automatic key validation") { options().size == models.size }
        check(fetches.get() == 1 && changes.get() == 1 && storage.read() == fake)
        check(OpenAiAccess.model(prefs) == null && OpenAiAccess.editor(prefs) == Editor.QWEN)
        ui {
            check(field().text.isEmpty() && options().none { it.isSelected })
            controls().single { it.contentDescription == "Назад" }.performClick()
            check(!active!!.isShowing)
        }

        prefs.edit().putString("model", "gpt-5-mini").putString("editor", "QWEN").apply()
        open { token ->
            check(token == fake)
            fetches.incrementAndGet()
            models
        }
        awaitUi("No automatic list for a saved key") { options().size == models.size }
        ui {
            check(fetches.get() == 2 && options().none { it.isSelected })
            check(texts().any { "недоступна" in it.text })
            row(models.first()).performClick()
        }
        awaitUi("Model was not saved on tap") { changes.get() == 2 }
        check(OpenAiAccess.model(prefs) == models.first() && storage.read() == fake)
        check(OpenAiAccess.editor(prefs) == Editor.QWEN && confirmations.get() == 0)
        ui {
            check(active!!.isShowing && row(models.first()).isSelected && options().count { it.isSelected } == 1)
            active.dismiss()
        }
        OpenAiAccess.approve(prefs, models.first())
        open { token -> if (token == fake) models else throw OpenAiModels.failure(401) }
        awaitUi("Saved model did not reappear") { options().size == 2 && row(models.first()).isSelected }
        ui {
            field().setText(alternative)
            check(options().isEmpty())
        }
        awaitUi("Missing rejection feedback") { texts().any { "отклонил" in it.text } }
        check(changes.get() == 2 && storage.read() == fake && OpenAiAccess.editor(prefs) == Editor.OPENAI)
        ui {
            field().text.clear()
            field().onEditorAction(EditorInfo.IME_ACTION_DONE)
        }
        awaitUi("No list after discarding invalid input") { options().size == 2 }
        ui { row(models.last()).performClick() }
        awaitUi("Updated model not saved") { changes.get() == 3 }
        check(OpenAiAccess.model(prefs) == models.last() && OpenAiAccess.editor(prefs) == Editor.QWEN)
        ui { active!!.dismiss() }
        results.putString("openai_settings_autosave_and_rejection", "OK")

        OpenAiAccess.approve(prefs, models.last())
        val oldStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val oldFinished = CompletableDeferred<Unit>()
        open { token ->
            if (token == fake) {
                oldStarted.complete(Unit)
                withContext(NonCancellable) { release.await(); oldFinished.complete(Unit) }
                listOf(models.last())
            } else {
                check(token == alternative)
                listOf(models.first())
            }
        }
        awaitUi("No pending request") { oldStarted.isCompleted }
        ui { field().setText(alternative) }
        awaitUi("Replacement key had no list") { options().size == 1 && get(models.first()).isShown }
        release.complete(Unit)
        awaitUi("Original job did not finish") { oldFinished.isCompleted }
        waitForIdleSync()
        check(storage.read() == alternative && OpenAiAccess.editor(prefs) == Editor.QWEN)
        check(changes.get() == 4 && confirmations.get() == 0 && OpenAiAccess.model(prefs) == null)
        ui {
            check(options().single() == row(models.first()) && !row(models.first()).isSelected)
            active!!.dismiss()
        }
        val retries = AtomicInteger()
        open(activate = true) {
            if (retries.incrementAndGet() == 1) throw OpenAiModels.failure(403)
            models
        }
        awaitUi("Missing permission feedback") { texts().any { "Нет доступа" in it.text } }
        ui { get("Обновить").performClick() }
        awaitUi("Manual retry failed") { options().size == models.size }
        check(confirmations.get() == 0)
        ui { row(models.first()).performClick() }
        awaitUi("Missing explicit confirmation") { confirmations.get() == 1 && !active!!.isShowing }
        check(changes.get() == 5 && OpenAiAccess.editor(prefs) == Editor.QWEN)
        check(storage.read() == alternative && OpenAiAccess.model(prefs) == models.first())
        open(activate = true) { models }
        awaitUi("No saved choice") { options().size == 2 && row(models.first()).isSelected }
        ui { row(models.first()).performClick() }
        awaitUi("Already selected model must still trigger consent") {
            confirmations.get() == 2 && !active!!.isShowing
        }
        check(OpenAiAccess.editor(prefs) == Editor.QWEN)
        results.putString("openai_settings_list_retry_and_key_change", "OK")

        // An incomplete replacement must never rewrite the key after the page is closed.
        val pending = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        val validations = AtomicInteger()
        open { token ->
            if (token != alternative) {
                validations.incrementAndGet()
                check(token == fake)
                pending.complete(Unit)
                withContext(NonCancellable) { resume.await(); complete.complete(Unit) }
            }
            models
        }
        awaitUi("No list before editing") { options().size == 2 }
        ui {
            fake.forEach { field().text.append(it) }
            check(options().isEmpty() && validations.get() == 0)
        }
        awaitUi("Typing did not trigger validation") { pending.isCompleted }
        ui { active!!.dismiss() }
        resume.complete(Unit)
        awaitUi("Pending replacement did not return") { complete.isCompleted }
        waitForIdleSync()
        check(validations.get() == 1 && storage.read() == alternative)
        check(OpenAiAccess.model(prefs) == models.first() && confirmations.get() == 2)
        results.putString("openai_settings_typing_and_cancel", "OK")
    } finally {
        ui { active?.dismiss(); scope.cancel() }
        storage.delete()
        screen.deleteSharedPreferences(name)
    }
}
