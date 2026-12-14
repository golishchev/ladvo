package app.fold.voice

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.SharedPreferences
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import kotlinx.coroutines.*

internal fun Activity.showOpenAiSettings(
    scope: CoroutineScope,
    prefs: SharedPreferences,
    store: OpenAiKey,
    activate: Boolean,
    onChanged: () -> Unit,
    onActivate: () -> Unit,
    fetch: suspend (String) -> List<String> = OpenAiModels::fetch
): Dialog {
    val dialog = Dialog(this, R.style.LadvoTheme)
    val window = requireNotNull(dialog.window)
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    val ui = SettingsDesign(dialog.context)
    fun action(name: String, color: Int = ui.accent) = ui.label(name, 15, color, true).apply {
        minHeight = ui.dp(48)
        minWidth = ui.dp(48)
        setPadding(ui.dp(8), 0, ui.dp(8), 0)
        gravity = Gravity.CENTER
        background = ui.ripple(12)
        isFocusable = true
    }
    fun heading(title: String, button: View) = LinearLayout(dialog.context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(16), ui.dp(4), ui.dp(8), 0)
        addView(ui.label(title, 17, ui.ink, true).apply {
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(button)
    }

    val root = ui.column().apply {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        isFocusableInTouchMode = true
    }
    val header = settingsHeader("OpenAI", dialog::dismiss)
    root.addView(header)
    val page = ui.column().apply { setPadding(0, 0, 0, ui.dp(20)) }
    val scroll = ScrollView(dialog.context).apply { addView(page) }
    root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    val notice = ui.label("", 15, ui.muted).apply {
        setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(16))
    }
    page.addView(notice)
    val credentials = ui.group()
    page.addView(credentials)
    val key = EditText(dialog.context).apply {
        id = View.generateViewId()
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_DONE
        minHeight = ui.dp(48)
        textSize = 16f
        background = ui.shape(ui.soft, 12)
        setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
        setTextColor(ui.ink)
        setHintTextColor(ui.muted)
    }
    val paste = action("Вставить")
    val keyHeader = heading("Ключ API", paste)
    keyHeader.getChildAt(0).labelFor = key.id
    credentials.addView(keyHeader)
    credentials.addView(key, LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(ui.dp(14), ui.dp(2), ui.dp(14), ui.dp(4))
    })
    val keyStatus = ui.label("", 14, ui.muted).apply {
        setPadding(0, ui.dp(8), ui.dp(6), ui.dp(8))
    }
    val delete = action("Удалить ключ", ui.danger)
    credentials.addView(LinearLayout(dialog.context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(16), 0, ui.dp(8), ui.dp(4))
        addView(keyStatus, LinearLayout.LayoutParams(0, -2, 1f))
        addView(delete)
    })
    val catalog = ui.group()
    page.addView(catalog, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(16) })
    val reload = action("Обновить")
    catalog.addView(heading("Модель", reload))
    val status = ui.label("", 14, ui.muted).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val progress = ProgressBar(dialog.context).apply { visibility = View.GONE }
    catalog.addView(LinearLayout(dialog.context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(14))
        addView(progress, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginEnd = ui.dp(10) })
        addView(status, LinearLayout.LayoutParams(0, -2, 1f))
    })
    val choices = ui.column()
    catalog.addView(choices)

    var request: Job? = null
    var writing = false
    fun updateKey() {
        val saved = store.isSaved()
        val replacing = saved && key.text.isNotBlank()
        notice.text = when {
            OpenAiAccess.editor(prefs) == Editor.OPENAI ->
                "OpenAI включён. При смене ключа или модели отправка фраз отключится."
            activate -> "Выберите модель. Разрешение на отправку фраз запросим отдельно."
            else -> "Отправка фраз выключена. Включить её можно в разделе «Обработка текста»."
        }
        key.hint = if (saved) "Новый ключ для замены" else "Введите или вставьте ключ"
        keyStatus.text = when {
            replacing -> "До успешной проверки действует прежний ключ."
            saved -> "Ключ зашифрован на телефоне"
            else -> "Проверим ключ в OpenAI и сохраним его на телефоне в зашифрованном виде."
        }
        // A delete confirmation must never refer to a credential replaced while it was open.
        delete.visibility = if (saved && !replacing) View.VISIBLE else View.GONE
    }
    fun invalidateList() {
        request?.cancel()
        request = null
        updateKey()
        choices.removeAllViews()
        progress.visibility = View.GONE
        status.setTextColor(ui.muted)
        val hasInput = key.text.isNotBlank()
        reload.visibility = if (hasInput || store.isSaved()) View.VISIBLE else View.GONE
        reload.isEnabled = true
        status.text = when {
            hasInput -> "Проверим ключ, когда вы закончите ввод."
            store.isSaved() -> "Для загрузки моделей используется только ключ API."
            else -> "Добавьте ключ API, чтобы загрузить доступные модели."
        }
    }
    fun busy(active: Boolean) {
        writing = active
        dialog.setCancelable(!active)
        listOf(header.backButton, key, paste, reload, delete).forEach { it.isEnabled = !active }
        for (i in 0 until choices.childCount) choices.getChildAt(i).isEnabled = !active
    }
    // Block competing mutations only during the local write, never while waiting for OpenAI.
    suspend fun change(failure: String, write: () -> Unit): Boolean {
        if (writing || !dialog.isShowing) return false
        busy(true)
        val success = try {
            withContext(Dispatchers.IO) { write() }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!dialog.isShowing) return false
        if (success) key.text.clear()
        busy(false)
        updateKey()
        onChanged() // A failed keystore write may still have revoked the earlier consent.
        if (!success) {
            status.setTextColor(ui.danger)
            status.text = failure
            scroll.smoothScrollTo(0, 0)
        }
        return success
    }
    fun render(models: List<String>) {
        choices.removeAllViews()
        val selected = OpenAiAccess.model(prefs)?.takeIf { it in models }
        status.setTextColor(ui.muted)
        status.text = when {
            models.isEmpty() -> "У этого ключа нет доступных моделей для правки текста."
            selected == null && prefs.contains("model") -> "Прежняя модель недоступна. Выберите другую."
            selected != null -> "Выбрана $selected"
            else -> "Выберите модель для правки текста."
        }
        for (model in models) {
            ui.addDivider(choices)
            val chosen = model == selected
            val row = LinearLayout(dialog.context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ui.dp(50)
                setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
                background = ui.ripple(0)
                isSelected = chosen
                isFocusable = true
                contentDescription = model
                addView(ui.label(model, 16, if (chosen) ui.accent else ui.ink, chosen),
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(8) })
                addView(ui.checkmark(chosen))
                setOnClickListener {
                    if (!isEnabled || writing) return@setOnClickListener
                    scope.launch(Dispatchers.Main.immediate) {
                        if (!chosen) {
                            val ok = change("Не удалось выбрать модель. Попробуйте ещё раз.") {
                                OpenAiAccess.configure(prefs, model)
                            }
                            if (!ok) return@launch
                        }
                        if (activate) {
                            dialog.dismiss()
                            onActivate()
                        } else if (!chosen) render(models)
                    }
                }
            }
            choices.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }
    fun loadModels(afterTyping: Boolean = false) {
        invalidateList()
        val input = key.text.toString().trim()
        if (input.isEmpty() && !store.isSaved()) {
            key.error = "Введите ключ API"
            return
        }
        if (input.isNotEmpty() && !validOpenAiKey(input)) {
            key.error = "Проверьте формат ключа"
            return
        }
        request = scope.launch(Dispatchers.Main.immediate) {
            if (afterTyping) delay(900)
            progress.visibility = View.VISIBLE
            status.setText(R.string.loading_openai_models)
            reload.isEnabled = false
            try {
                val models = withContext(Dispatchers.IO) {
                    val token = input.ifEmpty {
                        runCatching { store.read() }.getOrNull()
                            ?: throw CloudFailure("Не удалось прочитать ключ. Введите его заново.")
                    }
                    ensureActive()
                    fetch(token)
                }
                ensureActive()
                if (!dialog.isShowing) return@launch
                if (input.isNotEmpty()) {
                    val ok = change("Не удалось сохранить ключ. Попробуйте ещё раз.") {
                        OpenAiAccess.disable(prefs)
                        store.save(input)
                        if (OpenAiAccess.model(prefs) !in models) prefs.edit().remove("model").apply()
                    }
                    if (!ok) return@launch
                    window.insetsController?.hide(WindowInsets.Type.ime())
                    key.clearFocus()
                }
                render(models)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                status.setTextColor(ui.danger)
                status.text = (e as? CloudFailure)?.notice
                    ?: "Не удалось загрузить модели. Проверьте подключение к интернету и повторите попытку."
            } finally {
                if (isActive && dialog.isShowing) {
                    progress.visibility = View.GONE
                    reload.isEnabled = true
                }
            }
        }
    }
    key.addTextChangedListener(object : TextWatcher {
        private var pasted = false
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            // Some IMEs replace their entire composing span when one more letter is typed.
            pasted = start == 0 && after - count > 1
        }
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            if (!dialog.isShowing || writing) return
            key.error = null
            val input = s.toString().trim()
            if (validOpenAiKey(input) || (input.isEmpty() && store.isSaved())) {
                // Paste validates immediately. A stream of keystrokes produces just one request.
                loadModels(afterTyping = !pasted)
            } else invalidateList()
        }
    })
    key.setOnEditorActionListener { _, id, _ ->
        if (id != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
        if (reload.isEnabled && !writing) loadModels()
        window.insetsController?.hide(WindowInsets.Type.ime())
        true
    }
    paste.setOnClickListener {
        key.requestFocus()
        key.selectAll()
        if (!key.onTextContextMenuItem(android.R.id.pasteAsPlainText) || key.text.isBlank())
            key.error = "Скопируйте ключ и повторите вставку"
        else if (!validOpenAiKey(key.text.toString().trim())) key.error = "Проверьте формат ключа"
    }
    reload.setOnClickListener { loadModels() }
    delete.setOnClickListener {
        AlertDialog.Builder(dialog.context)
            .setTitle("Удалить ключ OpenAI?")
            .setMessage("Обработка через OpenAI отключится. Сам ключ останется действительным в вашем аккаунте OpenAI.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ ->
                invalidateList()
                scope.launch(Dispatchers.Main.immediate) {
                    val ok = change("Не удалось удалить ключ. Попробуйте ещё раз.") {
                        OpenAiAccess.disable(prefs)
                        store.delete()
                        prefs.edit().remove("model").apply()
                    }
                    if (ok) invalidateList()
                }
            }.show().also { (this@showOpenAiSettings as? MainActivity)?.track(it) }
    }
    dialog.setOnDismissListener {
        request?.cancel()
        key.text.clear()
    }
    ui.page(dialog, root)
    if (store.isSaved()) loadModels() else invalidateList()
    return dialog
}
