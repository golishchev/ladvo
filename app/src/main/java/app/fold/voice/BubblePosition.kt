package app.fold.voice

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Point
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt

/** Offset from the keyboard edge, stored independently for each Fold screen/orientation. */
internal class BubblePosition(context: Context, private val prefs: SharedPreferences) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density get() = wm.currentWindowMetrics.density
    private fun px(dp: Int) = (dp * density).roundToInt()
    private val slot: String get() {
        val size = wm.currentWindowMetrics.bounds
        val screen = if (minOf(size.width(), size.height()) < px(600)) "cover" else "inner"
        return "anchor.$screen." + if (size.height() > size.width()) "portrait" else "landscape"
    }

    fun place(width: Int, height: Int, keyboard: Int, moveX: Float = 0f, moveY: Float = 0f): Point {
        val metrics = wm.currentWindowMetrics
        val safe = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val key = slot
        val left = safe.left + px(8)
        val right = (metrics.bounds.width() - safe.right - px(8) - width).coerceAtLeast(left)
        val top = safe.top + px(8)
        val base = (metrics.bounds.height() - maxOf(keyboard, safe.bottom) - height - px(8)).coerceAtLeast(top)
        val initial = if (prefs.getBoolean("left", false)) 0f else 1f
        val x = (left + (right - left) * prefs.getFloat("$key.x", initial) + moveX).roundToInt().coerceIn(left,right)
        val y = ((base - prefs.getFloat("$key.lift", 68f) * density).coerceIn(top.toFloat(), base.toFloat()) + moveY)
            .roundToInt().coerceIn(top, base)
        if (moveX != 0f || moveY != 0f) {
            prefs.edit().putFloat("$key.x", (x-left).toFloat() / maxOf(1, right-left))
                .putFloat("$key.lift", (base-y) / density).apply()
        }
        return Point(x, y)
    }
    fun reset() {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("anchor.") }.forEach { edit.remove(it) }
        edit.apply()
    }
}
