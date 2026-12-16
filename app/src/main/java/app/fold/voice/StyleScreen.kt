package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.isVisible

internal fun Activity.showStyleScreen(onChanged: () -> Unit) =
    showStyleScreen(getSharedPreferences("options", Context.MODE_PRIVATE), onChanged)

internal fun Activity.showStyleScreen(prefs: SharedPreferences, onChanged: () -> Unit): Dialog {
    val dialog = Dialog(this, R.style.LadvoTheme)
    val host = this
    val design = SettingsDesign(dialog.context)
    with(design) {
        val root = column()
        val picker = ScrollView(dialog.context)
        var input: EditText? = null
        lateinit var refreshStyles: () -> Unit
        fun back() {
            val field = input ?: return dialog.dismiss()
            field.windowInsetsController?.hide(WindowInsets.Type.ime())
            root.removeView(field)
            input = null
            picker.visibility = View.VISIBLE
            refreshStyles()
        }
        val header = settingsHeader("Стиль диктовки", ::back)
        root.addView(header)
        root.addView(picker, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        fun editCustom() {
            val initial = StyleSelection.read(prefs)
            var prior = initial.style.takeUnless { it == Style.CUSTOM } ?: Style.CLEAN
            // Write both values atomically. An empty instruction can never reach the editor.
            fun update(value: String) {
                val current = StyleSelection.read(prefs)
                if (current.style != Style.CUSTOM) prior = current.style
                val style = if (value.isEmpty()) prior else Style.CUSTOM
                if (current.custom == value && current.style == style) return
                StyleSelection.select(prefs, style, value)
                onChanged()
            }
            picker.visibility = View.GONE
            if (initial.custom.isNotBlank()) update(initial.custom.trim())
            header.titleLabel.text = Style.CUSTOM.title
            val field = EditText(dialog.context).apply {
                hint = "Например, пиши коротко, обращайся на «вы» и сохраняй технические термины."
                setHintTextColor(muted)
                setTextColor(ink)
                textSize = 18f
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                setLineSpacing(dp(4).toFloat(), 1f)
                setText(initial.custom)
                setSelection(length())
                background = shape(surface, 18)
                setPadding(dp(18), dp(16), dp(18), dp(16))
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) = update(s.toString().trim())
                })
            }
            input = field
            root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(6)
                bottomMargin = dp(12)
            })
            field.requestFocus()
            field.post { if (field.hasFocus()) field.windowInsetsController?.show(WindowInsets.Type.ime()) }
        }

        refreshStyles = {
            header.titleLabel.text = "Стиль диктовки"
            val offset = picker.scrollY
            picker.removeAllViews()
            val list = column().apply { setPadding(0, dp(6), 0, dp(20)) }
            picker.addView(list)
            val options = SpeechOptions.read(prefs)
            if (options.editor == Editor.ORIGINAL) {
                list.addView(label("Стиль применится, когда вы включите Qwen или OpenAI. Настройка точки работает сразу.", 14, muted).apply {
                    setPadding(dp(6), 0, dp(6), dp(12))
                })
            }
            val noPeriod = Switch(dialog.context).apply {
                styleSwitch(this)
                text = "Не ставить в конце точку"
                textSize = 16f
                setTextColor(ink)
                typeface = medium
                minHeight = dp(60)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                isChecked = options.noPeriod
            }
            list.addView(group().apply { addView(noPeriod) })
            list.addView(heading("Пример диктовки"))
            list.addView(label("«Ну давай, короче, завтра обсудим бюджет и согласуем сроки».", 15).apply {
                setPadding(dp(8), 0, dp(8), dp(14))
                setLineSpacing(dp(2).toFloat(), 1f)
            })
            val styles = group()
            list.addView(styles)
            val previews = mutableMapOf<Style, TextView>()
            for (style in STYLE_ORDER) {
                if (styles.childCount > 0) addDivider(styles)
                val active = options.style == style
                val row = column().apply {
                    setPadding(dp(16), dp(15), dp(16), dp(15))
                    background = ripple(0)
                }
                row.addView(LinearLayout(host).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label(style.title, 17, if (active) accent else ink, true),
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(checkmark(active), dp(22), dp(22))
                })
                row.addView(label(style.description, 14, muted).apply {
                    setPadding(0, dp(5), 0, 0)
                    setLineSpacing(dp(2).toFloat(), 1f)
                })
                val example = if (style == Style.CUSTOM) options.custom else style.example
                if (example.isNotBlank()) {
                    val quote = LinearLayout(host)
                    quote.addView(View(host).apply { setBackgroundColor(if (active) accent else divider) },
                        dp(3), MATCH_PARENT)
                    val preview = label(example, 15).apply {
                        setPadding(dp(10), 0, 0, 0)
                        if (style == Style.CUSTOM) {
                            maxLines = 3
                            ellipsize = TextUtils.TruncateAt.END
                        }
                    }
                    if (style != Style.CUSTOM) previews[style] = preview
                    quote.addView(preview)
                    row.addView(quote, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
                }
                row.isFocusable = true
                row.isSelected = active
                row.setOnClickListener {
                    if (style == Style.CUSTOM) editCustom()
                    else {
                        StyleSelection.select(prefs, style)
                        onChanged()
                        dialog.dismiss()
                    }
                }
                styles.addView(row, MATCH_PARENT, WRAP_CONTENT)
            }
            fun updateExamples(enabled: Boolean) {
                previews.forEach { (style, preview) -> preview.text = finishText(style.example, enabled) }
            }
            updateExamples(noPeriod.isChecked)
            noPeriod.setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean("noPeriod", enabled).apply()
                updateExamples(enabled)
                onChanged()
            }
            picker.post { picker.scrollTo(0, offset) }
        }
        refreshStyles()
        picker.observeStyle(prefs) {
            if (picker.isVisible) refreshStyles()
        }
        page(dialog, root)
        dialog.onBackInvokedDispatcher.registerOnBackInvokedCallback(0, ::back)
    }
    return dialog
}
