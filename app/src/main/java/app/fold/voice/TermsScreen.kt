package app.fold.voice

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

internal fun Activity.showTerms(onChanged: () -> Unit) =
    showTerms(getSharedPreferences("options", Context.MODE_PRIVATE), onChanged)

internal fun Activity.showTerms(prefs: SharedPreferences, onChanged: () -> Unit): Dialog {
    val dialog = Dialog(this, R.style.LadvoTheme)
    val entries = Terms.read(prefs).entries.toMutableList()
    with(SettingsDesign(dialog.context)) {
        val root = column()
        val scroll = ScrollView(dialog.context)
        val content = column().apply { setPadding(0, dp(6), 0, dp(20)) }
        scroll.addView(content)
        var editing = false
        var offset = 0
        lateinit var showList: () -> Unit
        fun back() {
            if (editing) showList() else dialog.dismiss()
        }
        val add = FrameLayout(dialog.context).apply {
            contentDescription = "Добавить термин"
            isFocusable = true
            minimumHeight = dp(48)
            minimumWidth = dp(48)
            foreground = ripple(24)
            addView(label("+", 26, onFill).apply {
                background = shape(fill, 18)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 26f)
                includeFontPadding = false
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
        }
        val header = settingsHeader("Словарь", ::back, add)
        root.addView(header)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        fun persist() {
            Terms(entries).save(prefs)
            onChanged()
        }

        fun edit(index: Int) {
            editing = true
            offset = if (index < 0) 0 else scroll.scrollY
            var position = index
            val initial = entries.getOrNull(index)
            header.titleLabel.text = if (initial == null) "Новый термин" else "Изменить термин"
            add.visibility = View.GONE
            content.removeAllViews()
            scroll.scrollTo(0, 0)
            val fields = group()
            content.addView(fields)

            fun field(caption: String, value: String, example: String, action: Int): EditText {
                val title = label(caption, 13, muted).apply {
                    typeface = medium
                    setPadding(dp(16), dp(14), dp(16), 0)
                }
                fields.addView(title)
                return EditText(dialog.context).apply {
                    setSingleLine()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    imeOptions = action or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    filters = arrayOf(InputFilter.LengthFilter(96))
                    background = null
                    setTextColor(ink)
                    setHintTextColor(muted)
                    setPadding(dp(16), 0, dp(16), dp(5))
                    minHeight = dp(48)
                    textSize = 18f
                    hint = example
                    contentDescription = caption
                    setOnFocusChangeListener { _, focused -> title.setTextColor(if (focused) accent else muted) }
                    setText(value)
                    setSelection(length())
                    fields.addView(this)
                }
            }
            val heard = field("Как распознаётся", initial?.first.orEmpty(), "гитхаб", EditorInfo.IME_ACTION_NEXT)
            addDivider(fields)
            val wanted = field("Как писать", initial?.second.orEmpty(), "GitHub", EditorInfo.IME_ACTION_DONE)
            val status = label("", 14, muted).apply {
                setPadding(dp(6), dp(12), dp(6), dp(8))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            content.addView(status)
            val remove = label("Удалить термин", 16, danger).apply {
                gravity = Gravity.CENTER
                isFocusable = true
                minHeight = dp(48)
                background = ripple(16)
                setOnClickListener {
                    AlertDialog.Builder(dialog.context).setTitle("Удалить «${entries[position].first}»?")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Удалить") { _, _ ->
                            entries.removeAt(position)
                            persist()
                            showList()
                        }.show().also { (this@showTerms as? MainActivity)?.track(it) }
                }
            }
            content.addView(remove)

            fun update() {
                val key = heard.text.toString().trim()
                val value = wanted.text.toString().trim()
                val duplicate = entries.indices.any { it != position && entries[it].first.equals(key, true) }
                val previous = entries.getOrNull(position)
                val message = when {
                    duplicate -> "Для этой фразы уже есть замена."
                    key.isEmpty() || value.isEmpty() -> "Заполните оба поля."
                    else -> null
                }
                if (message == null) {
                    val pair = key to value
                    // Reuse the inserted row while the user continues typing.
                    if (pair != previous) {
                        if (position < 0) {
                            position = 0
                            entries.add(position, pair)
                        } else entries[position] = pair
                        persist()
                    }
                }
                status.setTextColor(if (duplicate || (message != null && previous != null)) danger else muted)
                val feedback = when {
                    message == null -> "Изменения сохраняются автоматически."
                    previous == null -> message
                    else -> "$message В словаре остаётся «${previous.first} → ${previous.second}»."
                }
                if (status.text != feedback) status.text = feedback
                remove.visibility = if (position < 0) View.GONE else View.VISIBLE
            }
            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = update()
            }
            heard.addTextChangedListener(watcher)
            wanted.addTextChangedListener(watcher)
            update()
            heard.requestFocus()
            heard.post {
                if (heard.isAttachedToWindow && heard.hasFocus())
                    heard.windowInsetsController?.show(WindowInsets.Type.ime())
            }
        }

        val explore = getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        fun row(first: String, second: String, heading: Boolean) = LinearLayout(dialog.context).apply {
            minimumHeight = dp(if (heading) 38 else if (explore) 48 else 41)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            gravity = Gravity.CENTER_VERTICAL
            isAccessibilityHeading = heading
            fun cell(text: String, color: Int) =
                if (heading) label(text, 13, muted).apply { typeface = medium } else label(text, 15, color)
            addView(cell(first, ink), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(cell(second, accent), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            })
        }
        add.setOnClickListener { edit(-1) }
        showList = {
            // The initial list is built before Dialog.show(). Only an attached editor has an IME to hide.
            if (editing && root.isAttachedToWindow) {
                root.windowInsetsController?.hide(WindowInsets.Type.ime())
            }
            editing = false
            header.titleLabel.text = "Словарь"
            add.visibility = View.VISIBLE
            content.removeAllViews()
            val table = group()
            content.addView(table)
            if (entries.isEmpty()) {
                table.addView(label("Нажмите +, чтобы добавить первый термин.", 15, muted).apply {
                    setPadding(dp(16), dp(20), dp(16), dp(20))
                })
            } else {
                table.addView(row("Распознано", "Замена", true))
                entries.forEachIndexed { index, pair ->
                    addDivider(table)
                    table.addView(row(pair.first, pair.second, false).apply {
                        background = ripple(0)
                        isFocusable = true
                        contentDescription = "Заменять «${pair.first}» на «${pair.second}»"
                        setOnClickListener { edit(index) }
                    })
                }
            }
            content.addView(label("В режиме «Русский и английский» заменяются только целые слова и фразы без учёта регистра.", 14, muted).apply {
                setPadding(dp(6), dp(12), dp(6), 0)
            })
            scroll.post { if (!editing) scroll.scrollTo(0, offset) }
        }
        showList()
        page(dialog, root)
        dialog.onBackInvokedDispatcher.registerOnBackInvokedCallback(0, ::back)
    }
    return dialog
}
