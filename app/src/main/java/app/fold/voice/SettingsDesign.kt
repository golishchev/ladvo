package app.fold.voice

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/** The activity's configuration also supplies the palette to its subpages and alerts. */
internal class SettingsDesign(private val context: Context) {
    val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    val background = context.getColor(R.color.canvas)
    val surface = context.getColor(R.color.surface)
    val ink = context.getColor(R.color.ink)
    val muted = context.getColor(R.color.muted)
    val accent = context.getColor(R.color.accent)
    val soft = context.getColor(R.color.soft)
    val divider = context.getColor(R.color.divider)
    val danger = context.getColor(R.color.danger)
    val fill = context.getColor(R.color.fill)
    val onFill = Color.WHITE
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(n: Int) = (context.resources.displayMetrics.density * n).roundToInt()

    fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    fun ripple(radius: Int) = RippleDrawable(
        ColorStateList.valueOf((accent and 0x00ffffff) or 0x22000000), null, shape(Color.WHITE, radius)
    )

    fun label(text: String, size: Int = 16, color: Int = ink, bold: Boolean = false) =
        TextView(context).also {
            it.text = text
            it.textSize = size.toFloat()
            it.setTextColor(color)
            it.gravity = Gravity.CENTER_VERTICAL
            it.includeFontPadding = false
            if (bold) it.typeface = Typeface.DEFAULT_BOLD
        }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    val pagePadding get() = dp(16)
    fun pane(bottom: Int) = column().apply { setPadding(pagePadding, 0, pagePadding, dp(bottom)) }

    fun group() = column().apply {
        background = shape(surface, 18)
        clipToOutline = true
    }

    fun heading(text: String) = label(text, 14, muted).apply {
        isAccessibilityHeading = true
        typeface = medium
        setPadding(dp(8), dp(18), dp(4), dp(8))
    }

    fun addDivider(parent: LinearLayout, inset: Int = 16) {
        parent.addView(View(context).apply { setBackgroundColor(divider) },
            LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, dp(1) / 2)).apply {
                marginStart = dp(inset)
            })
    }

    fun checkmark(active: Boolean) = ImageView(context).apply {
        setImageResource(R.drawable.checkmark)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = if (active) View.VISIBLE else View.INVISIBLE
    }

    fun styleSwitch(toggle: Switch) = with(toggle) {
        minHeight = dp(48)
        switchMinWidth = dp(46)
        switchPadding = dp(12)
        showText = false
        splitTrack = false
        val white = shape(onFill, 10).apply { setSize(dp(20), dp(20)) }
        thumbDrawable = LayerDrawable(arrayOf(white)).apply {
            setLayerGravity(0, Gravity.CENTER)
            setLayerSize(0, dp(20), dp(20))
        }
        thumbTintList = ColorStateList.valueOf(onFill)
        trackDrawable = shape(fill, 13).apply {
            setSize(dp(46), dp(26))
            setPadding(dp(3), 0, dp(3), 0)
        }
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(fill, context.getColor(R.color.switch_off))
        )
    }

    val stackSegments = context.resources.configuration.fontScale > 1.35f

    fun segments(
        names: List<CharSequence>, selected: Int, size: Int = 15,
        paint: RadioButton.(index: Int, tint: Int) -> Unit = { _, _ -> },
        select: (Int) -> Unit
    ): RadioGroup {
        val buttons = RadioGroup(context).apply {
            orientation = if (stackSegments) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            isBaselineAligned = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = shape(soft, 15)
        }
        names.forEachIndexed { index, name ->
            val radio = RadioButton(context).apply {
                id = View.generateViewId()
                isSaveEnabled = false
                buttonDrawable = null
                text = name
                textSize = size.toFloat()
                typeface = medium
                includeFontPadding = false
                minHeight = dp(48)
                gravity = Gravity.CENTER
                compoundDrawablePadding = dp(8)
                val side = dp(if (stackSegments) 14 else 3)
                setPadding(side, dp(10), side, dp(10))
                foreground = ripple(12)
                fun update(active: Boolean) {
                    val tint = if (active) onFill else muted
                    setTextColor(tint)
                    background = if (active) shape(fill, 12) else null
                    paint(index, tint)
                }
                isChecked = index == selected
                update(isChecked)
                setOnCheckedChangeListener { _, active -> update(active) }
            }
            buttons.addView(radio, if (stackSegments) RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                else RadioGroup.LayoutParams(0, MATCH_PARENT, 1f))
        }
        buttons.setOnCheckedChangeListener { _, id ->
            select(buttons.indexOfChild(buttons.findViewById(id)))
        }
        return buttons
    }

    fun page(dialog: Dialog, content: LinearLayout) {
        val window = requireNotNull(dialog.window)
        val frame = object : FrameLayout(context) {
            private var safe = Insets.NONE

            override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
                val next = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                if (next != safe) {
                    safe = next
                    requestLayout()
                }
                return insets
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val edges = settingsInsets(MeasureSpec.getSize(widthMeasureSpec),
                    MeasureSpec.getSize(heightMeasureSpec), resources.displayMetrics.density, safe)
                setPadding(edges.left + pagePadding, edges.top, edges.right + pagePadding, edges.bottom)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        frame.setBackgroundColor(background)
        frame.addView(content)
        dialog.setContentView(frame)
        dialog.show()
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
    }
}
