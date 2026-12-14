package app.fold.voice

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

internal fun testAppearance(screen: Activity, results: Bundle) {
    fun contrast(first: Int, second: Int): Float {
        val a = Color.luminance(first) + .05f
        val b = Color.luminance(second) + .05f
        return maxOf(a, b) / minOf(a, b)
    }

    for (mode in listOf(AppTheme.DARK, AppTheme.LIGHT)) {
        val config = Configuration().apply { uiMode = mode.mode }
        val ui = SettingsDesign(screen.createConfigurationContext(config))
        check(ui.dark == (mode == AppTheme.DARK))
        check((Color.luminance(ui.background) < .15f) == ui.dark)
        for (surface in listOf(ui.background, ui.surface, ui.soft)) {
            for (text in listOf(ui.ink, ui.muted, ui.accent, ui.danger)) {
                check(contrast(text, surface) >= 4.5f) { "Low text contrast in $mode" }
            }
        }
        check(contrast(ui.onFill, ui.fill) >= 4.5f)
    }
    results.putString("theme_contrast", "OK")

    val prefs = screen.getSharedPreferences("options", android.content.Context.MODE_PRIVATE)
    val ui = SettingsUi(screen, prefs)
    var choice = -1
    val languages = listOf("Русский и английский", "Русский", "Английский")
    val picker = ui.picker("Язык диктовки", languages, 0, listOf(ui.localRecognition, null, null)) {
        choice = it
    }
    fun texts(view: View): List<String> = when (view) {
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        is TextView -> listOf(view.text.toString())
        else -> emptyList()
    }
    try {
        val list = picker.listView
        for ((index, title) in languages.withIndex()) {
            val row = list.adapter.getView(index, null, list)
            val expected = if (index == 0) listOf(title, ui.localRecognition) else listOf(title)
            check(texts(row) == expected)
            if (index == 0) {
                check(list.performItemClick(row, index, 0))
                check(choice == 0 && !picker.isShowing)
            }
        }
        results.putString("language_picker_inline", "OK")
    } finally { picker.dismiss() }
}
