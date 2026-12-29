package app.fold.voice

import android.content.Context
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import android.widget.EditText

/** The test owns this field. No keyboard, microphone or user text is accessed. */
internal fun testInlineDraft(context: Context, results: Bundle) {
    val field = EditText(context)
    val ime = checkNotNull(field.onCreateInputConnection(EditorInfo()))
    var refuse = false
    var offsetKnown = true
    var disrupt = false
    val issues = mutableListOf<InlineDraft.Issue>()
    var failAfterSelect = false
    var unreadable = false
    var ignoreWrite = false
    fun editor() = InlineDraft(
        read = { before ->
            if (unreadable) {
                unreadable = false
                null
            } else ime.getSurroundingText(before, 1, 0)?.let {
                if (offsetKnown) it else SurroundingText(it.text, it.selectionStart, it.selectionEnd, -1)
            }
        },
        select = { start, end ->
            if (!refuse) ime.setSelection(start, end)
            if (start != end && failAfterSelect) unreadable = true
            if (disrupt) ime.commitText("вручную", 1)
        },
        write = { if (!ignoreWrite) ime.commitText(it, 1) },
        onIssue = { issues.add(it) }
    )
    var live = editor()
    fun reset(text: String, cursor: Int = text.length) {
        field.setText(text)
        field.setSelection(cursor)
    }
    fun expect(text: String) {
        check(field.text.toString() == text) { "Expected '$text', actual '${field.text}'" }
    }
    check(insertion(null, '.', "Уже есть.") == "Уже есть")
    check(insertion(null, ',', "Подожди...") == "Подожди...")
    check(insertion(null, null, "Готово.") == "Готово.")
    reset("🙂 До, после", 5)
    live.update("встре")
    expect("🙂 До встре, после")
    live.update("встречи завтра")
    expect("🙂 До встречи завтра, после")
    check(live.finish("встречи в пятницу."))
    expect("🙂 До встречи в пятницу, после")
    check(field.selectionStart == "🙂 До встречи в пятницу".length)
    field.setSelection(field.length())
    live.update("потом")
    check(live.finish("вечером"))
    expect("🙂 До встречи в пятницу, после вечером")
    reset("СлеваСправа", 5)
    live.update("текст")
    expect("Слева текст Справа")
    live.discard()
    expect("СлеваСправа")

    reset("Исходный")
    live.update("план")
    ime.commitText("!", 1)
    live.update("план на завтра")
    check(live.finish("Другой план."))
    expect("Исходный план!")
    check(issues.removeLast() == InlineDraft.Issue.INCOMPLETE)
    reset("Ввод")
    live.update("план готов", complete = true)
    ime.commitText("!", 1)
    check(live.finish("План готов."))
    expect("Ввод план готов!")
    check(issues.isEmpty())
    reset("")
    live.update("первый")
    field.setSelection(0)
    check(live.finish("Второй."))
    expect("первый")
    check(field.selectionStart == 0)
    reset("")
    live.update("утром")
    field.text.replace(0, 5, "ночью")
    field.setSelection(5)
    check(live.finish("Утром."))
    expect("ночью")
    reset("Хвост", 0)
    live.update("день")
    disrupt = true
    check(live.finish("Неделя"))
    expect("вручнуюХвост")
    disrupt = false
    check(issues.removeLast() == InlineDraft.Issue.UNCONFIRMED)
    live = editor()

    reset("Запись")
    offsetKnown = false
    live.update("ещё")
    expect("Запись")
    check(!live.finish("Ещё."))
    offsetKnown = true
    field.selectAll()
    live.update("выбор")
    expect("Запись")
    check(!live.finish("Выбор."))
    val selected = ime.getSurroundingText(1, 1, 0)
    check(finalInsertion(selected, "Выбор.", streaming = true) == null)
    check(finalInsertion(null, "Выбор.", streaming = true) == null)
    check(finalInsertion(selected, "Выбор.", streaming = false) == "Выбор.")
    field.setSelection(field.length())
    check(finalInsertion(ime.getSurroundingText(1, 1, 0), "Выбор.", streaming = true) == " Выбор.")
    results.putString("stream_respects_selection", "OK")
    reset("")
    live.update("фраза")
    refuse = true
    check(live.finish("Фраза."))
    expect("фраза")
    check(issues.removeLast() == InlineDraft.Issue.UNCONFIRMED)
    refuse = false
    live = editor()
    reset("До")
    live.update("пятница")
    failAfterSelect = true
    check(live.finish("Пятница."))
    check(issues.removeLast() == InlineDraft.Issue.UNCONFIRMED)
    check(field.selectionStart == field.length() && field.selectionEnd == field.length())
    live.update("новая фраза")
    check(live.finish("Новая фраза."))
    expect("До пятница")
    failAfterSelect = false
    live = editor()
    reset("До")
    ignoreWrite = true
    live.update("текст")
    check(live.finish("текст"))
    check(issues.removeLast() == InlineDraft.Issue.UNCONFIRMED)
    expect("До")
    live = editor()
    ignoreWrite = false
    field.filters = arrayOf(android.text.InputFilter.LengthFilter(5))
    live.update("длинная фраза")
    check(issues.removeLast() == InlineDraft.Issue.UNCONFIRMED)
    check(live.finish("длинная фраза"))
    expect("До дл")
    results.putString("stream_refused_input", "OK")
    results.putString("stream_inline_editor", "OK")
}
