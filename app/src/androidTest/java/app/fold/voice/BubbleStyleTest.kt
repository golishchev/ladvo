package app.fold.voice

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView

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

    var closed = 0
    fun menu(custom: Boolean, current: Style = Style.CLEAN) = bubbleStyleMenu(screen, current, custom,
        pick = { button.nextStyle = it }, close = { closed++ })
    fun labels(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        else -> emptyList()
    }
    val plain = menu(false)
    val items = labels(plain).filter { v -> Style.entries.any { it.title == v.text } }
    check(items.size == 5 && items.none { it.text == Style.CUSTOM.title })
    check(items.single { it.isSelected }.text == Style.CLEAN.title)
    check(items.single { it.text == Style.BUSINESS.title }.performClick())
    check(button.nextStyle == Style.BUSINESS && !button.recording && taps == 1)
    check(button.takeStyle() == Style.BUSINESS && button.takeStyle() == null)
    button.recording = true
    check(labels(menu(true)).single { it.text == Style.CUSTOM.title }.performClick())
    check(button.recording && button.takeStyle() == Style.CUSTOM && button.takeStyle() == null)
    val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_OUTSIDE, 0f, 0f, 0)
    try { plain.dispatchTouchEvent(outside) } finally { outside.recycle() }
    check(closed == 1)
    check(labels(plain).single { it.contentDescription == "Закрыть" }.performClick())
    check(closed == 2 && button.recording && button.nextStyle == null)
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
    val compact = menu(true, Style.CUSTOM)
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
