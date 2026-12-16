package app.fold.voice

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.doOnLayout

/** Keep the editor and keyboard interactive. Short windows scroll alongside the button. */
internal fun styleMenuBounds(area: Rect, bubble: Rect, width: Int, height: Int, gap: Int): Rect {
    val above = bubble.top - gap - area.top
    val below = area.bottom - bubble.bottom - gap
    val left = bubble.left - gap - area.left
    val right = area.right - bubble.right - gap
    val w = minOf(area.width(), width)
    val h = minOf(area.height(), height)
    // Choose the roomiest rectangle even when the full menu fits on neither axis.
    val sideWidth = minOf(w, maxOf(left, right))
    val panelHeight = minOf(h, maxOf(above, below))
    if (sideWidth > 0 && sideWidth * h > panelHeight * w) {
        val x = if (left >= right) bubble.left - gap - sideWidth else bubble.right + gap
        val y = (bubble.centerY() - h / 2).coerceIn(area.top, area.bottom - h)
        return Rect(x, y, x + sideWidth, y + h)
    }
    if (panelHeight <= 0) return Rect()
    val x = (bubble.centerX() - w / 2).coerceIn(area.left, area.right - w)
    val y = if (above >= h || above >= below) bubble.top - gap - panelHeight else bubble.bottom + gap
    return Rect(x, y, x + w, y + panelHeight)
}

internal fun bubbleStyleMenu(
    context: Context, prefs: SharedPreferences, canPick: () -> Boolean, picked: (Style) -> Unit, close: () -> Unit
): ScrollView {
    val current = StyleSelection.read(prefs)
    val menu = object : ScrollView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return super.dispatchTouchEvent(event)
            close()
            return true
        }
    }
    return menu.apply {
        isScrollbarFadingEnabled = false
        with(SettingsDesign(context)) {
            menu.background = shape(surface, 18).apply { setStroke(maxOf(1, dp(1)), divider) }
            clipToOutline = true
            val list = column().apply { setPadding(dp(6), dp(2), dp(6), dp(6)) }
            val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            header.addView(label("Стиль диктовки", 15, muted).apply {
                isAccessibilityHeading = true
                typeface = medium
                setPadding(dp(12), dp(8), 0, dp(8))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            header.addView(label("×", 24, muted).apply {
                gravity = Gravity.CENTER
                contentDescription = "Закрыть"
                foreground = ripple(16)
                setOnClickListener { close() }
            }, dp(48), dp(48))
            list.addView(header, MATCH_PARENT, WRAP_CONTENT)
            for (style in STYLE_ORDER) {
                if (style == Style.CUSTOM && current.custom.isBlank()) continue
                list.addView(label(style.title).apply {
                    minHeight = dp(48)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    isSelected = style == current.style
                    if (isSelected) {
                        background = shape(soft, 12)
                        typeface = medium
                        compoundDrawablePadding = dp(6)
                        setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.checkmark, 0)
                        menu.doOnLayout {
                            if (bottom > menu.height) menu.scrollTo(0, top - dp(6))
                        }
                    }
                    foreground = ripple(12)
                    setOnClickListener {
                        close()
                        if (canPick() && StyleSelection.select(prefs, style)) picked(style)
                    }
                }, MATCH_PARENT, WRAP_CONTENT)
            }
            addView(list, MATCH_PARENT, WRAP_CONTENT)
        }
    }
}
