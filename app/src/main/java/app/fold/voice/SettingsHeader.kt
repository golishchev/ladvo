package app.fold.voice

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/** Consistent navigation on the full-screen settings pages. */
internal class SettingsHeader(context: Context) : LinearLayout(context) {
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    val backButton = ImageButton(context).apply {
        contentDescription = context.getString(R.string.navigate_back)
        setImageResource(R.drawable.nav_back)
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
    }
    val titleLabel = TextView(context).apply {
        textSize = 22f
        setTextColor(context.getColor(R.color.ink))
        typeface = Typeface.DEFAULT_BOLD
        isAccessibilityHeading = true
        setPadding(dp(4), dp(8), dp(8), dp(8))
    }
    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        addView(backButton, LayoutParams(dp(48), dp(48)))
        addView(titleLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
}

internal fun Activity.settingsHeader(title: String, onBack: () -> Unit, action: View? = null) =
    SettingsHeader(this).apply {
        titleLabel.text = title
        backButton.setOnClickListener { onBack() }
        if (action != null) addView(action, LinearLayout.LayoutParams(-2, -2))
    }
