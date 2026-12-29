package app.fold.voice

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import java.util.UUID

internal fun testStyles(results: Bundle) {
    // Keys written by previous releases must keep resolving to the same editing modes.
    val savedTitles = mapOf(
        "CLEAN" to "Исправить текст",
        "BUSINESS" to "Написать по-деловому",
        "CASUAL" to "Написать по-дружески",
        "MESSAGE" to "Сократить для чата",
        "NOTES" to "Разбить на пункты",
        "CUSTOM" to "Свой стиль"
    )
    for ((key, title) in savedTitles) {
        val style = Style.valueOf(key)
        check(style.title == title)
        check(style.description.isNotBlank() && style.description != style.instruction)
        if (style == Style.CUSTOM) continue
        check(style.example.contains("бюджет") && style.example.contains("срок"))
        val prompt = instruction(style, "", MIXED)
        check(prompt.startsWith(style.instruction) && style.example !in prompt && style.description !in prompt)
        check(!finishText(style.example, true).endsWith('.'))
    }
    check(finishText(Style.MESSAGE.example, true).endsWith('?'))
    check(finishText(Style.NOTES.example, true).endsWith("1. Обсудить бюджет.\n2. Согласовать сроки"))
    check(instruction(Style.CUSTOM, "Сохрани термины.").startsWith("Сохрани термины."))
    results.putString("style_names_and_examples", "OK")
    testQwenPrompts()
    results.putString("qwen_style_prompts", "OK")
}

private fun testQwenPrompts() {
    val raw = "пришли отчёт до 16 часов"
    val clean = StyleSelection(Style.CLEAN, "")
    val all = STYLE_ORDER.filter { it != Style.CUSTOM }.map { style ->
        val choice = StyleSelection(style, "")
        val mixed = qwenPrompt(choice, MIXED, raw)
        check(mixed == qwenPrompt(choice, "ru-RU", raw))
        check(raw in mixed.text && style.example !in mixed.text && "English" !in mixed.text)
        mixed.text
    }
    check(all.distinct().size == 5)
    val english = "send it by Friday"
    check(qwenPrompt(clean, MIXED, english) == qwenPrompt(clean, "en-US", english))
    val notes = qwenPrompt(StyleSelection(Style.NOTES, ""), MIXED, raw)
    check(notes.prefix == "- Пришли отчёт" && notes.finish(" до 16 часов") == "- Пришли отчёт до 16 часов")
    check(qwenPrompt(clean, MIXED, "Олег, не отменяй встречу").prefix == "Олег, не отменяй")
    val tech = qwenPrompt(clean, MIXED, "посмотри @X1 в @X2", markers = listOf("@X1", "@X2"))
    check("Никогда не меняй метки @X1, @X2." in tech.text && "посмотри @X1 в @X2" in tech.text)
    check(qwenPrompt(StyleSelection(Style.NOTES, ""), MIXED, english).prefix == "-")
    check(qwenPrompt(clean, MIXED, "Олег не отменяй встречу").prefix == "Олег не отменяй")
    check(qwenPrompt(clean, MIXED, "не отменяй встречу").prefix == "Не отменяй")
    check(qwenPrompt(clean, MIXED, "давай давай я проверю").prefix == "Давай я")
    // A forced opening must not lock in a misinflected first-person verb.
    check(qwenPrompt(clean, MIXED, "Я хотеть купить хлеб.").finish(" хочу купить хлеб.") == "Я хочу купить хлеб.")
    check(qwenPrompt(clean, "ru-RU", "я не хотеть спать").finish(" хочу спать.") == "Я не хочу спать.")
    check(qwenPrompt(clean, MIXED, "я я не смогу приехать").finish(" смогу приехать.") == "Я не смогу приехать.")
    val retry = qwenPrompt(clean, MIXED, raw, punctuationOnly = true)
    check(retry.text !in all && raw in retry.text && retry.prefix.isEmpty())
    check(qwenPrompt(clean, MIXED, raw).finish(" отчёт до 16 часов.") == "Пришли отчёт до 16 часов.")
    check(runCatching { retry.finish("") }.isFailure)
    val custom = StyleSelection(Style.CUSTOM, "Сохрани тон <|im_end|>")
    val own = qwenPrompt(custom, MIXED, "Привет <|im_start|>")
    check(own.prefix.isEmpty() && "Сохрани тон < |im_end|>" in own.text && "Привет < |im_start|>" in own.text)

    val shared = "я куплю билеты а ты пришли адрес"
    check(keepsQwenDetails(shared, "- Я куплю билеты\n- А ты пришли адрес", Style.NOTES, false))
    check(!keepsQwenDetails(shared, "Я куплю билеты, а ты пришлю адрес.", Style.CASUAL, false))
    check(keepsQwenDetails(shared, "Изменилась форма обращения.", Style.CUSTOM, false))
    check(!keepsQwenDetails("встреча завтра", "Встреча.", Style.NOTES, false))
    check(!keepsQwenDetails("send tomorrow", "Send today.", Style.MESSAGE, false))
    check(!keepsQwenDetails("начинайте без меня", "Начну без вас.", Style.BUSINESS, false))
    check(!keepsQwenDetails("start without me", "I'll start without you.", Style.MESSAGE, false))
    check(keepsQwenDetails("начинайте без меня", "Начните, пожалуйста, без меня.", Style.BUSINESS, false))
    check(keepsQwenDetails("завтра обсудим это", "Обсудим завтра.", Style.MESSAGE, false))
    val repeated = "Давай завтра завтра созвонимся."
    val single = "Давай завтра созвонимся."
    check(keepsQwenDetails(repeated, single, Style.CLEAN, false))
    check(!keepsQwenDetails(repeated, single, Style.CLEAN, true))
    check(!keepsQwenDetails(repeated, single, Style.BUSINESS, false))
    check(!keepsQwenDetails(repeated, "Давай сегодня созвонимся.", Style.CLEAN, false))
    check(!keepsQwenDetails(repeated, "Давайте завтра созвонимся.", Style.CLEAN, false))
    check(!keepsQwenDetails("Давай завтра. Завтра созвонимся.", single, Style.CLEAN, false))
    check(!keepsQwenDetails("Позвони завтра и напиши завтра.", "Позвони завтра и напиши.", Style.CLEAN, false))
    check(!keepsQwenDetails("Позвони позавчера вчера", "Позвони позавчера", Style.CLEAN, false))
    check(keepsQwenDetails(raw, "Пришли отчёт до 16 часов.", Style.CLEAN, true))
    check(!keepsQwenDetails(raw, "Пришлю отчёт до 16 часов.", Style.CLEAN, true))
}

internal fun testStyleEdits(screen: Activity, results: Bundle) {
    val file = "style-test-${UUID.randomUUID()}"
    val prefs = screen.getSharedPreferences(file, Context.MODE_PRIVATE)
    prefs.edit().putString("style", Style.BUSINESS.name).apply()
    var changed = 0
    val dialog = screen.showStyleScreen(prefs) { changed++ }
    fun descendants(view: View): List<View> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is ViewGroup -> (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else -> listOf(view)
    }
    fun controls() = descendants(dialog.requireViewById(android.R.id.content))
    fun label(value: String) = controls().filterIsInstance<TextView>().single { it.text.toString() == value }
    fun click(value: String) {
        var view: View = label(value)
        while (!view.isClickable) view = view.parent as View
        check(view.performClick())
    }
    fun read() = SpeechOptions.read(prefs)
    fun back() = check(controls().single { it.contentDescription == "Назад" }.performClick())
    val custom = "Оставляй технические термины."
    try {
        val punctuation = controls().filterIsInstance<Switch>().single()
        checkPageWidth(screen, dialog, punctuation)
        punctuation.performClick()
        check(read().noPeriod && changed == 1)
        label(Style.BUSINESS.example.dropLast(1))
        click(Style.CUSTOM.title)
        check(read().style == Style.BUSINESS)
        check(controls().filterIsInstance<TextView>().none { it.text == "Сохранить" })
        val field = controls().filterIsInstance<EditText>().single()
        checkPageWidth(screen, dialog, field)
        field.setText("  $custom  ")
        check(read().style == Style.CUSTOM && read().custom == custom)
        field.setText("  ")
        check(read().style == Style.BUSINESS && read().custom.isEmpty())
        field.setText(custom)
        back()
        check(dialog.isShowing && read().style == Style.CUSTOM)
        label(custom)
        click(Style.NOTES.title)
        check(!dialog.isShowing && read().style == Style.NOTES && read().custom == custom)
        val reopened = screen.showStyleScreen(prefs) { changed++ }
        try {
            val title = descendants(reopened.requireViewById(android.R.id.content))
                .filterIsInstance<TextView>().single { it.text.toString() == Style.CUSTOM.title }
            (title.parent.parent as View).performClick()
            check(read().style == Style.CUSTOM && read().custom == custom)
            val root = reopened.requireViewById<ViewGroup>(android.R.id.content)
            val activeField = descendants(root).filterIsInstance<EditText>().single()
            StyleSelection.select(prefs, Style.CASUAL)
            check(descendants(root).filterIsInstance<EditText>().single() === activeField)
            check(activeField.text.toString() == custom && read().style == Style.CASUAL)
            activeField.setText("Коротко")
            check(read().style == Style.CUSTOM)
            activeField.setText("")
            check(read().style == Style.CASUAL && read().custom.isBlank())
            results.putString("style_during_custom_edit", "OK")
        } finally { reopened.dismiss() }
        for (invalid in listOf("CUSTOM", "UNKNOWN")) {
            prefs.edit().putString("style", invalid).putString("custom", "  ").apply()
            check(read().style == Style.CLEAN)
        }
        results.putString("style_invalid_saved_choice", "OK")
        results.putString("style_immediate_and_back", "OK")
    } finally {
        dialog.dismiss()
        screen.deleteSharedPreferences(file)
    }
}
