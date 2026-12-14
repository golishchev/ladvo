package app.fold.voice

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.TextView
import java.util.UUID

/** Run on the main thread. The preview uses isolated preferences and never starts a speech session. */
internal fun testBubbleSettings(screen: Activity, results: Bundle) {
    val file = "bubble-test-${UUID.randomUUID()}"
    val prefs = screen.getSharedPreferences(file, Context.MODE_PRIVATE)
    fun look() = Appearance.read(prefs)
    try {
        check(look().shape == BubbleShape.CIRCLE && look().width == 48)
        prefs.edit().putBoolean("round", false).putInt("bubbleColor", 1).putBoolean("left", true)
            .putBoolean("large", true).putFloat("anchor.cover.portrait.x", .5f).apply()
        val legacy = look()
        check(legacy.shape == BubbleShape.CAPSULE && legacy.width == 84 && legacy.height == 60)
        check(legacy.left && legacy.tone == Appearance.tones[1])
        prefs.edit().putString(Appearance.SHAPE, "invalid").apply()
        check(look() == legacy)
        prefs.edit().putBoolean("round", true).apply()
        check(look().shape == BubbleShape.CIRCLE)
        prefs.edit().putBoolean("round", false).apply()
        results.putString("bubble_legacy", "OK")

        fun children(v: View): List<View> = if (v is ViewGroup)
            listOf(v) + (0 until v.childCount).flatMap { children(v.getChildAt(it)) }
            else listOf(v)
        var requested = false
        val setup = screen.showBubbleSettings(prefs, permissions = { requested = true }) {}
        try {
            children(setup.window!!.decorView).filterIsInstance<TextView>().single {
                it.text == "Настроить разрешения"
            }.performClick()
            check(requested && !setup.isShowing)
            results.putString("bubble_setup", "OK")
        } finally {
            setup.dismiss()
        }
        var updates = 0
        val panel = screen.showBubbleSettings(prefs, permissions = null) { updates++ }
        try {
            val tree = panel.window!!.decorView
            fun option(name: String) = children(tree).filterIsInstance<RadioButton>().single {
                it.text == name || it.contentDescription == name
            }
            fun preview() = children(tree).filterIsInstance<BubbleView>().single()
            check(option("Капсула").isChecked && option("Графит").isChecked)
            check(children(tree).filterIsInstance<TextView>().none { it.text == "Сохранить" })
            val page = children(tree).filterIsInstance<Workspace>().single()
            val home = screen.findViewById<Workspace>(R.id.settings_scroll)
            val panes = page.getChildAt(0) as ViewGroup
            val density = screen.resources.displayMetrics.density
            for ((w, h) in listOf(320 to 480, 360 to 800, 752 to 835, 835 to 752, 360 to 800)) {
                home.atWindow(w, h)
                page.atWindow(w, h)
                check(page.cardEdges() == home.cardEdges()) { "Bubble edges at ${w}x$h" }
                val first = panes.getChildAt(0)
                val controls = panes.getChildAt(1)
                check(if (w < 600) first.bottom <= controls.top else first.right <= controls.left)
                check(children(tree).filterIsInstance<RadioButton>().all {
                    it.width >= (48 * density).toInt() && it.height >= (48 * density).toInt()
                }) { "Bubble controls at ${w}x$h" }
            }
            results.putString("bubble_windows", "OK")
            option("Квадрат").performClick()
            check(option("Квадрат").isChecked && look().shape == BubbleShape.SQUARE)
            check(look().height == 60 && look().width == 60)
            check(preview().layoutParams.width == preview().layoutParams.height)
            option("Коралл").performClick()
            check(option("Коралл").isChecked && look().tone == Appearance.tones[2])
            option("Обычный").performClick()
            check(look().width == 48 && look().height == 48 && prefs.contains("anchor.cover.portrait.x"))
            option("Справа").performClick()
            check(!look().left && !prefs.contains("anchor.cover.portrait.x") && updates == 4)

            // Rounded corners must differ both from a circle and from a sharp square.
            fun sample(x: Int, y: Int) = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).let { image ->
                val button = preview()
                button.layout(0, 0, image.width, image.height)
                button.draw(Canvas(image))
                Color.alpha(image.getPixel(x, y)).also { image.recycle() }
            }
            check(sample(1, 1) == 0 && sample(10, 10) == 255)
            option("Круг").performClick()
            check(look().shape == BubbleShape.CIRCLE && sample(10, 10) == 0)
            option("Квадрат").performClick()
            val example = generateSequence<View>(preview()) { it.parent as? View }.first { it.isClickable }
            example.performClick()
            check(preview().recording && preview().layoutParams.width > preview().layoutParams.height)
            example.performClick()
            check(!preview().recording && preview().layoutParams.width == preview().layoutParams.height)
            children(tree).single { it.contentDescription == "Назад" }.performClick()
            check(!panel.isShowing && look().shape == BubbleShape.SQUARE)
            results.putString("bubble_shape_and_preview", "OK")
        } finally {
            panel.dismiss()
        }
    } finally {
        screen.deleteSharedPreferences(file)
    }
}
