package app.fold.voice

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*

internal enum class AppTheme(val title: String, val icon: Int, val mode: Int) {
    SYSTEM("Система", R.drawable.theme_system, Configuration.UI_MODE_NIGHT_UNDEFINED),
    LIGHT("Светлая", R.drawable.theme_light, Configuration.UI_MODE_NIGHT_NO),
    DARK("Тёмная", R.drawable.theme_dark, Configuration.UI_MODE_NIGHT_YES);

    companion object {
        const val KEY = "appTheme"
        fun read(prefs: SharedPreferences): AppTheme {
            val value = prefs.getString(KEY, null)
            return entries.firstOrNull { it.name == value } ?: SYSTEM
        }
    }
}

internal class SettingsUi(private val host: Activity, private val prefs: SharedPreferences) {
    private val design = SettingsDesign(host)

    val title = with(design) {
        LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(20), dp(12), dp(6))
            addView(ImageView(host).apply { setImageResource(R.drawable.voice_logo) }, dp(32), dp(32))
            addView(label(host.getString(R.string.app_name), 30).apply {
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = -0.035f
                isAccessibilityHeading = true
                setPadding(dp(11), 0, 0, dp(2))
            })
        }
    }

    fun pane() = design.pane(bottom = 10)

    fun section(parent: LinearLayout, name: String) = with(design) {
        parent.addView(heading(name))
        group().also { parent.addView(it) }
    }

    // Keep the separator inside the optional row, so it disappears together with the row.
    fun optional(parent: LinearLayout, populate: (LinearLayout) -> Unit) = with(design) {
        column().apply {
            addDivider(this)
            addView(column().also(populate))
            parent.addView(this)
        }
    }

    private fun row(group: LinearLayout) = with(design) {
        if (group.childCount > 0) addDivider(group)
        LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(16), dp(10), dp(14), dp(10))
            background = ripple(0)
            group.addView(this)
        }
    }

    private fun captions(line: LinearLayout, name: String, tint: Int) = with(design) {
        val copy = column()
        copy.addView(label(name).apply { typeface = medium })
        val detail = label("", 14, tint)
        copy.addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        line.addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })
        detail
    }

    fun choice(group: LinearLayout, name: String, extra: View? = null, action: () -> Unit) = with(design) {
        val line = row(group)
        val detail = captions(line, name, accent)
        if (extra != null) line.addView(extra, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            .apply { marginEnd = dp(8) })
        line.addView(ImageView(host).apply {
            setImageResource(R.drawable.next)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, dp(20), dp(20))
        line.isFocusable = true
        line.setOnClickListener { action() }
        detail
    }

    fun languageLabel(value: String, mixed: Boolean): CharSequence {
        if (!mixed) return value
        return SpannableString("$value\n$localRecognition").apply {
            setSpan(ForegroundColorSpan(design.muted), value.length + 1, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(.94f), value.length + 1, length, SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    val localRecognition = "${Voice.GIGA.title} · на телефоне"

    /** Small single-choice lists use the same typography and selected mark as the settings pages. */
    fun picker(
        title: String, labels: List<String>, selected: Int,
        hints: List<String?>, select: (Int) -> Unit
    ): AlertDialog = with(design) {
        val adapter = object : BaseAdapter() {
            override fun getCount() = labels.size
            override fun getItem(position: Int) = labels[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: android.view.ViewGroup): View {
                val active = position == selected
                val copy = column()
                copy.addView(label(labels[position], 16, if (active) accent else ink, active))
                hints[position]?.let { note ->
                    copy.addView(label(note, 14, muted).apply { setPadding(0, dp(4), 0, 0) })
                }
                return LinearLayout(host).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56)
                    setPadding(dp(24), dp(10), dp(24), dp(10))
                    addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
                    addView(checkmark(active), dp(22), dp(22))
                    if (active) stateDescription = "Выбрано"
                }
            }
        }
        AlertDialog.Builder(host).setTitle(title)
            .setAdapter(adapter) { _, i -> select(i) }
            .show().also { alert ->
                alert.listView.setPadding(0, dp(6), 0, dp(10))
                alert.listView.clipToPadding = false
            }
    }

    fun toggle(group: LinearLayout, name: String, hint: String, key: String, initial: Boolean) = with(design) {
        val line = row(group)
        val switch = Switch(host).apply {
            styleSwitch(this)
            isChecked = initial
            isSaveEnabled = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        captions(line, name, muted).text = hint
        line.addView(switch)
        line.isFocusable = true
        line.contentDescription = "$name. $hint"
        line.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Switch::class.java.name
                info.isCheckable = true
                if (android.os.Build.VERSION.SDK_INT >= 36) {
                    info.setChecked(if (switch.isChecked) AccessibilityNodeInfo.CHECKED_STATE_TRUE
                        else AccessibilityNodeInfo.CHECKED_STATE_FALSE)
                } else {
                    @Suppress("DEPRECATION")
                    info.isChecked = switch.isChecked
                }
            }
        }
        line.setOnClickListener {
            switch.toggle()
            prefs.edit().putBoolean(key, switch.isChecked).apply()
        }
    }

    fun pause(group: LinearLayout, current: Int) = with(design) {
        val section = row(group).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = null
        }
        section.addView(label("Длина паузы").apply { typeface = medium; setPadding(dp(2), 0, 0, dp(10)) })
        val names = PAUSES.map { (ms, name) ->
            val seconds = if (ms == 500) "0,5 с" else "${ms / 1000} с"
            SpannableString("$seconds\n$name").apply {
                setSpan(RelativeSizeSpan(.77f), seconds.length + 1, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val choices = segments(names, PAUSES.keys.indexOf(current), 16) { index ->
            prefs.edit().putInt("pauseMs", PAUSES.keys.elementAt(index)).apply()
        }
        section.addView(choices, MATCH_PARENT, WRAP_CONTENT)
    }

    fun theme(parent: LinearLayout) = with(design) {
        val theme = section(parent, "Тема приложения")
        val choices = segments(AppTheme.entries.map { it.title }, AppTheme.read(prefs).ordinal, 14,
            paint = { index, tint ->
                val icon = requireNotNull(host.getDrawable(AppTheme.entries[index].icon)).mutate()
                icon.setTint(tint)
                if (stackSegments) setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
                else setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null)
            }) { index ->
            val next = AppTheme.entries[index]
            if (next != AppTheme.read(prefs)) {
                prefs.edit().putString(AppTheme.KEY, next.name).apply()
                host.recreate()
            }
        }
        theme.setPadding(dp(12), dp(12), dp(12), dp(12))
        theme.addView(choices, MATCH_PARENT, WRAP_CONTENT)
    }

    fun showAppearance(container: FrameLayout) = with(design) {
        val look = Appearance.read(prefs)
        val height = if (look.large) 44 else 36
        val width = if (look.shape == BubbleShape.CAPSULE) height + 16 else height
        container.removeAllViews()
        container.addView(BubbleView(host, look).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, dp(width), dp(height))
    }
}
