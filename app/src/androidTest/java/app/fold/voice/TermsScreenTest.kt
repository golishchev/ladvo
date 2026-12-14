package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import java.util.UUID

/** Exercise the actual dictionary screen with synthetic data in isolated preferences. */
internal fun Instrumentation.testTermsScreen(screen: Activity, results: Bundle) {
    val name = "terms-test-${UUID.randomUUID()}"
    val prefs = screen.getSharedPreferences(name, Context.MODE_PRIVATE)
    val original = listOf("гитхаб" to "GitHub", "ъ".repeat(96) to "W".repeat(96))
    Terms(original).save(prefs)
    var changes = 0
    var dialog: Dialog? = null
    fun ui(action: () -> Unit) {
        var failure: Throwable? = null
        runOnMainSync { failure = runCatching(action).exceptionOrNull() }
        failure?.let { throw it }
    }
    fun leaves(view: View): List<View> = if (view is ViewGroup)
        (0 until view.childCount).flatMap { leaves(view.getChildAt(it)) } else listOf(view)
    fun root() = checkNotNull(dialog).requireViewById<ViewGroup>(android.R.id.content)
    fun labels() = leaves(root()).filterIsInstance<TextView>()
    fun label(text: String) = labels().single { it.text.toString() == text }
    fun click(text: String) {
        var view: View = label(text)
        while (!view.isClickable) view = view.parent as View
        check(view.performClick())
    }
    fun back() = check(leaves(root()).single { it.contentDescription == "Назад" }.performClick())
    fun entries() = Terms.read(prefs).entries
    fun confirm(id: Int) {
        val action = WindowInspector.getGlobalWindowViews().mapNotNull { it.findViewById<TextView>(id) }
            .single { it.text.toString() in listOf("Удалить", "Отмена") }
        check(action.performClick())
    }
    try {
        ui {
            dialog = screen.showTerms(prefs) { changes++ }
        }
        // Exercise the first frame separately. One UI used to crash before Dialog.show().
        waitForIdleSync()
        ui {
            check(checkNotNull(dialog).isShowing && root().isAttachedToWindow)
            check(labels().none { it is EditText } && changes == 0)
            check(labels().none { it.text == "Сохранить" })
            val density = screen.resources.displayMetrics.density
            val explore = screen.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
            val row = label("гитхаб").parent as View
            val table = row.parent as ViewGroup
            checkPageWidth(screen, checkNotNull(dialog), table) {
                check(row.width == table.width)
                if (explore) check(row.height >= (48 * density).toInt())
                else if (screen.resources.configuration.fontScale <= 1.1f) {
                    check(row.height / density in 40f..44f) { "Row at ${table.width}px is ${row.height / density}dp tall" }
                }
                val long = label(original.last().second)
                check(long.lineCount > 1 && long.layout?.getLineEnd(long.lineCount - 1) == 96)
                check(label("GitHub").left == label("Замена").left)
            }
            click("+")
            val (heard, wanted) = labels().filterIsInstance<EditText>()
            checkPageWidth(screen, checkNotNull(dialog), heard.parent as View)
            heard.setText("ГИТХАБ")
            wanted.setText("тест")
            check(entries() == original && changes == 0)
            check(labels().any { "уже есть" in it.text })
            wanted.setText("")
            heard.setText(" кьюэн ")
            check(entries() == original)
            for (value in listOf("Q", "Qwe", "Qwen")) {
                wanted.setText(value)
                check(entries() == listOf("кьюэн" to value) + original)
            }
            check(changes == 3)
            back()
            click("кьюэн")
            val (source, target) = labels().filterIsInstance<EditText>()
            source.setText("")
            target.setText("Qwen 3")
            source.setText("гитхаб")
            check(entries().first() == ("кьюэн" to "Qwen"))
            source.setText("кью эн")
            check(entries() == listOf("кью эн" to "Qwen 3") + original)
            back()
            click("кью эн")
            click("Удалить термин")
            confirm(android.R.id.button2)
        }
        waitForIdleSync()
        ui {
            check(entries().size == 3)
            click("Удалить термин")
            confirm(android.R.id.button1)
        }
        waitForIdleSync()
        ui {
            check(entries() == original && changes == 5)
            back()
            check(!checkNotNull(dialog).isShowing)
            Terms(emptyList()).save(prefs)
            dialog = screen.showTerms(prefs) { changes++ }
        }
        waitForIdleSync()
        ui {
            check(root().isAttachedToWindow && labels().none { it is EditText })
            click("+")
            check(labels().filterIsInstance<EditText>().size == 2)
            back()
            check(labels().none { it is EditText } && entries().isEmpty() && changes == 5)
            back()
            check(!checkNotNull(dialog).isShowing)
        }
        results.putString("terms_first_frame_and_reopen", "OK")
        results.putString("terms_compact_autosave", "OK")
    } finally {
        ui { dialog?.dismiss() }
        screen.deleteSharedPreferences(name)
    }
}
