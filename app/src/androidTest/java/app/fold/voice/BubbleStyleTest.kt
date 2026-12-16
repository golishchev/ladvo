package app.fold.voice

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import java.util.UUID

internal fun testBubbleStyles(screen: Activity, results: Bundle) {
    val button = BubbleView(screen, Appearance(Appearance.tones.first(), BubbleShape.CIRCLE, false, false))
    var taps = 0
    var holds = 0
    var drags = 0
    button.setOnClickListener { taps++ }
    button.setOnLongClickListener { holds++; true }
    button.drag = { _, _ -> drags++ }
    val timeout = ViewConfiguration.getLongPressTimeout().toLong()
    fun touch(action: Int, elapsed: Long, x: Float = 10f) {
        val event = MotionEvent.obtain(5, 5 + elapsed, action, x, 10f, 0)
        try { button.onTouchEvent(event) } finally { event.recycle() }
    }
    touch(MotionEvent.ACTION_DOWN, 0)
    touch(MotionEvent.ACTION_UP, 40)
    touch(MotionEvent.ACTION_DOWN, 0)
    touch(MotionEvent.ACTION_MOVE, 50, 500f)
    touch(MotionEvent.ACTION_UP, timeout + 50, 500f)
    touch(MotionEvent.ACTION_DOWN, 0)
    touch(MotionEvent.ACTION_CANCEL, 60)
    touch(MotionEvent.ACTION_UP, timeout + 15)
    touch(MotionEvent.ACTION_DOWN, 0)
    touch(MotionEvent.ACTION_POINTER_DOWN, 20)
    touch(MotionEvent.ACTION_UP, 40)
    touch(MotionEvent.ACTION_DOWN, 0)
    touch(MotionEvent.ACTION_UP, timeout + 30)
    check(taps == 1 && holds == 1 && drags == 1 && !button.recording)
    results.putString("bubble_gestures", "OK")

    val file = "bubble-style-${UUID.randomUUID()}"
    val prefs = screen.getSharedPreferences(file, Context.MODE_PRIVATE)
    var closed = 0
    val picks = mutableListOf<Style>()
    fun menu(active: Boolean = true) = bubbleStyleMenu(screen, prefs,
        canPick = { active }, picked = { picks.add(it) }, close = { closed++ })
    fun labels(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        else -> emptyList()
    }
    val compact = try {
        val plain = menu()
        val items = labels(plain).filter { v -> Style.entries.any { it.title == v.text } }
        check(labels(plain).any { it.text == "Стиль диктовки" })
        check(items.size == 5 && items.none { it.text == Style.CUSTOM.title })
        check(items.single { it.isSelected }.text == Style.CLEAN.title)
        val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_OUTSIDE, 0f, 0f, 0)
        try { plain.dispatchTouchEvent(outside) } finally { outside.recycle() }
        check(labels(menu()).single { it.contentDescription == "Закрыть" }.performClick())
        check(closed == 2 && picks.isEmpty() && !prefs.contains("style"))

        fun choose(style: Style, view: View = menu()) =
            check(labels(view).single { it.text == style.title }.performClick())
        fun selected() = labels(menu()).single { it.isSelected }.text
        choose(Style.BUSINESS)
        check(!button.recording && taps == 1 && selected() == Style.BUSINESS.title)
        check(prefs.getString("style", null) == Style.BUSINESS.name && closed == 3)
        val dialog = screen.showStyleScreen(prefs) {}
        try {
            fun row(style: Style) = labels(dialog.requireViewById(android.R.id.content))
                .single { it.text == style.title }.parent.parent as View
            check(row(Style.BUSINESS).isSelected)
            button.recording = true
            choose(Style.CASUAL)
            check(button.recording && row(Style.CASUAL).isSelected && !row(Style.BUSINESS).isSelected)
            check(row(Style.NOTES).performClick() && selected() == Style.NOTES.title)
            results.putString("style_bubble_and_settings", "OK")
        } finally { dialog.dismiss() }
        choose(Style.CLEAN, menu(active = false))
        check(selected() == Style.NOTES.title && picks == listOf(Style.BUSINESS, Style.CASUAL))
        prefs.edit().putString("custom", "Кратко").apply()
        val stale = menu()
        prefs.edit().remove("custom").apply()
        choose(Style.CUSTOM, stale)
        check(selected() == Style.NOTES.title)
        OpenAiAccess.chooseLocal(prefs, Editor.ORIGINAL)
        prefs.edit().putString("custom", "Кратко").apply()
        choose(Style.CUSTOM)
        val saved = SpeechOptions.read(prefs)
        check(saved.style == Style.CUSTOM && saved.custom == "Кратко" && saved.editor == Editor.ORIGINAL)
        check(selected() == Style.CUSTOM.title && button.recording && taps == 1)
        results.putString("style_preserves_recording_and_editor", "OK")
        menu()
    } finally { screen.deleteSharedPreferences(file) }
    for (area in listOf(Rect(8, 28, 352, 423), Rect(56, 36, 795, 162), Rect(82, 65, 750, 556))) {
        for (buttonX in listOf(area.left, area.centerX(), area.right - 96)) {
            for (buttonY in listOf(area.top, area.centerY() - 24, area.bottom - 48)) {
                val at = Rect(buttonX, buttonY, buttonX + 96, buttonY + 48)
                val bounds = styleMenuBounds(area, at, 280, 340, 8)
                check(area.contains(bounds) && !bounds.isEmpty)
                check(!Rect.intersects(at, bounds))
            }
        }
    }
    // On a 655 x 320 dp landscape display neither side fits the full requested width.
    val short = Rect(113, 84, 1573, 335)
    val centered = Rect(798, 157, 924, 283)
    val panel = styleMenuBounds(short, centered, 745, 251, 21)
    check(short.contains(panel) && !Rect.intersects(centered, panel))
    check(panel.height() == short.height() && panel.width() >= 630) { "Clipped menu: $panel" }
    fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(
        (screen.resources.displayMetrics.density * dp).toInt(), View.MeasureSpec.EXACTLY)
    compact.measure(exact(250), exact(96))
    compact.layout(0, 0, compact.measuredWidth, compact.measuredHeight)
    val active = labels(compact).single { it.isSelected }
    check(active.top >= compact.scrollY && active.bottom <= compact.scrollY + compact.height) {
        "Selected style outside the menu"
    }
    results.putString("bubble_style_menu", "OK")
}
