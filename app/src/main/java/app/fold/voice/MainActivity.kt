package app.fold.voice

import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.edit
import android.widget.Toast
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.*

/** Settings only. Dictation always belongs to the keyboard overlay. */
class MainActivity : Activity() {
    private enum class Page { SETUP, PERMISSIONS, BUBBLE, STYLES, TERMS, CLOUD, ACTIVATE_CLOUD, UPDATES }
    private var panel: Pair<Page, Dialog>? = null
    private var guide: PermissionGuide? = null
    private val windows = mutableSetOf<Dialog>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences("options", MODE_PRIVATE) }
    private val ui by lazy { SettingsUi(this, prefs) }
    private val updates by lazy { Updates(this) }
    private val downloads by lazy { ModelDownloads(this) }
    private val modelProgress by lazy { ModelProgressView(this).apply { onRetry(downloads::retry) } }
    private lateinit var version: TextView
    private val key by lazy { OpenAiKey(this) }
    private val preview by lazy { FrameLayout(this) }
    private lateinit var workspace: Workspace
    private var observation: Job? = null
    private lateinit var permissions: TextView
    private lateinit var bubble: TextView
    private lateinit var language: TextView
    private lateinit var style: TextView
    private lateinit var terms: TextView
    private lateinit var voiceRow: View
    private lateinit var streamRow: View
    private lateinit var streamLabel: TextView
    private val insertionModes = listOf("После паузы", "Сразу в поле")
    private lateinit var recognition: TextView
    private lateinit var editor: TextView
    private lateinit var credentials: TextView
    private val languages = linkedMapOf(MIXED to "Русский и английский", "ru-RU" to "Русский", "en-US" to "Английский")

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val theme = AppTheme.read(newBase.getSharedPreferences("options", MODE_PRIVATE))
        if (theme != AppTheme.SYSTEM) {
            // Override only the night flags. Density, language and fold bounds still come from Android.
            applyOverrideConfiguration(Configuration().apply { uiMode = theme.mode })
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val firstRun = state == null && shouldStartSetup(prefs, access())
        val options = SpeechOptions.read(prefs)
        // Old manual editors were never available on the floating keyboard button.
        if (prefs.getString("editor", null) != options.editor.name) {
            OpenAiAccess.chooseLocal(prefs, options.editor)
        }
        val first = ui.pane()
        first.addView(modelProgress)
        val dictation = ui.section(first, "Диктовка")
        permissions = ui.choice(dictation, "Разрешения", action = ::openPermissions)
        bubble = ui.choice(dictation, "Плавающая кнопка", preview) { openPage(Page.BUBBLE) }
        ui.pause(dictation, options.pauseMs)
        val capture = ui.section(first, "Во время записи")
        val signals = CaptureOptions.read(prefs)
        ui.toggle(capture, "Не выключать экран", "Пока включён микрофон",
            CaptureOptions.KEEP_SCREEN_ON, signals.keepScreenOn)
        ui.toggle(capture, "Короткая вибрация", "В начале и конце записи",
            CaptureOptions.VIBRATE, signals.vibrate)
        ui.theme(first)

        val second = ui.pane()
        val text = ui.section(second, "Язык и текст")
        language = ui.choice(text, "Язык диктовки") { chooseLanguage() }
        voiceRow = ui.optional(text) {
            recognition = ui.choice(it, "Распознавание речи") { chooseVoice() }
        }
        streamRow = ui.optional(text) {
            streamLabel = ui.choice(it, "Вставка текста") { chooseInsertion() }
        }
        style = ui.choice(text, "Стиль и пунктуация") { openPage(Page.STYLES) }
        style.observeStyle(prefs) { refreshStyle(SpeechOptions.read(prefs)) }
        terms = ui.choice(text, "Словарь") { openPage(Page.TERMS) }
        val models = ui.section(second, "Модели")
        editor = ui.choice(models, "Обработка текста") { chooseEditor() }
        credentials = ui.choice(models, "OpenAI · ключ и модель") { openPage(Page.CLOUD) }
        val modelsReady = with(SettingsDesign(this)) {
            label("Модели загружены", 14, muted).apply {
                visibility = View.GONE
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.checkmark, 0, 0, 0)
                compoundDrawablePadding = dp(6)
                setPadding(dp(8), dp(10), dp(8), 0)
            }
        }
        second.addView(modelsReady)
        version = ui.choice(ui.section(second, "Приложение"), "Обновления") { openPage(Page.UPDATES) }
        workspace = Workspace(this, ui.title, first, second).apply {
            setBackgroundColor(getColor(R.color.canvas))
        }
        setContentView(workspace)
        scope.launch { BubbleService.connection.collect { refreshBubble() } }
        scope.launch { updates.changes.collect { version.text = updates.summary() } }
        scope.launch {
            downloads.progress.collect { progress ->
                modelProgress.update(progress)
                modelsReady.visibility = if (modelProgress.ready) View.VISIBLE else View.GONE
                guide?.showModelProgress(progress)
            }
        }
        refresh()
        val previous = state?.getString("settingsPage")
        val page = if (firstRun) Page.SETUP else Page.entries.firstOrNull { it.name == previous }
        if (page != null) openPage(page, state?.getBoolean("accessibilityOpened") == true)
    }

    private fun openPermissions() = openPage(Page.PERMISSIONS)

    private fun openPage(page: Page, accessibilityOpened: Boolean = false) {
        val dialog = when (page) {
            Page.SETUP, Page.PERMISSIONS -> {
                val state = access()
                val firstRun = page == Page.SETUP
                if (firstRun && (state.ready || !state.showButton)) return
                val pageGuide = PermissionGuide(this, firstRun, accessibilityOpened, downloads::retry, ::requestAccess)
                guide = pageGuide
                pageGuide.show(state).also { pageGuide.showModelProgress(modelProgress.current) }
            }
            Page.UPDATES -> showUpdates(updates)
            Page.BUBBLE -> showBubbleSettings(prefs, if (access().ready) null else ::openPermissions, ::refresh)
            Page.STYLES -> showStyleScreen { refreshStyle(SpeechOptions.read(prefs)) }
            Page.TERMS -> showTerms { refreshTerms(SpeechOptions.read(prefs)) }
            Page.CLOUD, Page.ACTIVATE_CLOUD -> showOpenAiSettings(scope, prefs, key,
                activate = page == Page.ACTIVATE_CLOUD, onChanged = ::refresh, onActivate = {
                    if (OpenAiAccess.editor(prefs) != Editor.OPENAI) confirmCloud()
                })
        }
        panel = page to dialog
        track(dialog)
    }

    internal fun track(dialog: Dialog) {
        windows += dialog
        dialog.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                windows -= dialog
                if (guide?.dialog === dialog) guide = null
                if (panel?.second === dialog) panel = null
                view.removeOnAttachStateChangeListener(this)
            }
        })
    }

    private fun access() = DictationAccess(
        microphone = checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED,
        service = serviceStatus(),
        showButton = prefs.getBoolean("bubbleEnabled", true),
        microphoneBlocked = prefs.getBoolean("microphoneBlocked", false) &&
            !shouldShowRequestPermissionRationale(RECORD_AUDIO)
    )

    private fun requestAccess(action: PermissionAction) {
        when (action) {
            PermissionAction.MICROPHONE -> requestPermissions(arrayOf(RECORD_AUDIO), 43)
            PermissionAction.ENABLE_BUTTON -> {
                prefs.edit { putBoolean("bubbleEnabled", true) }
                refreshBubble()
            }
            PermissionAction.APP_INFO, PermissionAction.ACCESSIBILITY -> openPermissionSettings(action)
        }
    }

    private fun refreshBubble() {
        val state = access()
        permissions.text = state.summary
        bubble.text = when {
            !state.ready -> "Вид и положение"
            state.showButton -> "Включена · Настроить вид"
            else -> "Выключена"
        }
        guide?.update(state)
    }

    private fun refreshStyle(o: SpeechOptions) {
        val styleName = if (o.editor == Editor.ORIGINAL) "${o.style.title} · без обработки" else o.style.title
        style.text = if (o.noPeriod) "$styleName · без точки" else styleName
    }

    private fun refreshTerms(o: SpeechOptions) {
        val count = Terms.read(prefs).entries.size
        terms.text = when {
            o.language != MIXED -> "Только для двух языков"
            count == 0 -> "Добавить термин"
            count % 100 in 11..14 -> "$count замен"
            count % 10 == 1 -> "$count замена"
            count % 10 in 2..4 -> "$count замены"
            else -> "$count замен"
        }
    }

    private fun refresh() {
        version.text = updates.summary()
        val o = SpeechOptions.read(prefs)
        ui.showAppearance(preview)
        refreshBubble()
        val mixed = o.language == MIXED
        language.text = ui.languageLabel(languages.getValue(o.language), mixed)
        voiceRow.visibility = if (mixed) View.GONE else View.VISIBLE
        refreshStyle(o)
        refreshTerms(o)
        recognition.text = o.voice.title
        streamRow.visibility = if (o.voice == Voice.GIGA) View.VISIBLE else View.GONE
        streamLabel.text = insertionModes[if (o.streaming) 1 else 0]
        val model = OpenAiAccess.model(prefs)
        editor.text = if (o.editor == Editor.OPENAI) "OpenAI · $model" else o.editor.title
        credentials.text = when {
            !key.isSaved() -> "Добавить ключ и выбрать модель"
            model == null -> "Ключ сохранён · выберите модель"
            else -> "Ключ сохранён · $model"
        }
    }

    private fun chooseLanguage() {
        val current = SpeechOptions.read(prefs).language
        val hints = languages.keys.map { if (it == MIXED) ui.localRecognition else null }
        track(ui.picker("Язык диктовки", languages.values.toList(), languages.keys.indexOf(current), hints) { i ->
            prefs.edit().putString("lang", languages.keys.elementAt(i)).apply()
            refresh()
        })
    }

    private fun chooseInsertion() {
        val hints = listOf("В поле появляется только готовая фраза.",
            "Слова появляются в поле во время диктовки. После паузы Ladvo исправит фразу, если вы не меняли текст и не двигали курсор.")
        track(ui.picker("Вставка текста", insertionModes, if (SpeechOptions.read(prefs).streaming) 1 else 0, hints) { i ->
            prefs.edit { putBoolean(SpeechOptions.STREAMING, i == 1) }
            refresh()
        })
    }

    private fun chooseEditor() {
        val options = listOf(Editor.QWEN, Editor.ORIGINAL, Editor.OPENAI)
        val hints = listOf("На телефоне", "Вставлять распознанный текст", "В облаке · с вашего разрешения")
        track(ui.picker("Обработка текста", listOf("Qwen 3.5", "Без обработки", "OpenAI"),
            options.indexOf(OpenAiAccess.editor(prefs)), hints) { i ->
            when (val selected = options[i]) {
                Editor.OPENAI -> openPage(Page.ACTIVATE_CLOUD)
                else -> {
                    OpenAiAccess.chooseLocal(prefs, selected)
                    refresh()
                }
            }
        })
    }

    private fun confirmCloud() {
        val model = OpenAiAccess.model(prefs) ?: return notice("Выберите модель OpenAI")
        AlertDialog.Builder(this).setTitle("Разрешить отправку фраз в OpenAI?")
            .setMessage("После каждой паузы «Ladvo» будет отправлять в $model расшифровку со словарными заменами и инструкцию стиля. Аудио остаётся на телефоне.\n\nAPI оплачивается отдельно. Разрешение действует до смены редактора, ключа или модели.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Разрешить и включить") { _, _ ->
                if (key.isSaved() && OpenAiAccess.model(prefs) == model) {
                    OpenAiAccess.approve(prefs, model)
                    refresh()
                } else notice("Проверьте ключ и модель OpenAI")
            }.show().also(::track)
    }

    private fun chooseVoice() {
        val options = SpeechOptions.read(prefs)
        if (options.language == MIXED) return
        val google = options.googleSpeechBeta
        val voices = if (google) listOf(Voice.GIGA, Voice.BASIC, Voice.ADVANCED) else listOf(Voice.GIGA)
        val statuses = mutableMapOf(Voice.GIGA to FeatureStatus.AVAILABLE)
        val hints = voices.map { if (it == Voice.GIGA) "На телефоне" else "Проверяем…" }.toMutableList()
        val action = if (google) "Отключить модели Google" else "Модели Google · 18+"
        hints.add(if (google) "Для всех языков" else "Basic и Advanced · эксперимент")
        val dialog = ui.picker("Распознавание речи", voices.map { it.title } + action,
            voices.indexOf(options.voice), hints) { i ->
            if (i == voices.size) {
                if (google) {
                    prefs.edit { remove(SpeechOptions.GOOGLE_SPEECH).remove("voiceEn").remove("voiceRu") }
                    refresh()
                } else confirmSpeechBeta()
                return@picker
            }
            val kind = voices[i]
            when (statuses[kind]) {
                FeatureStatus.AVAILABLE -> setVoice(kind, options.language)
                FeatureStatus.DOWNLOADABLE -> download(kind, options.language)
                else -> notice(statuses[kind]?.let(::statusName) ?: "Проверяем доступность модели")
            }
        }.also(::track)
        val jobs = voices.withIndex().drop(1).map { (i, kind) ->
            scope.launch {
                val status = try { inspect(kind, options.language) }
                catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    FeatureStatus.UNAVAILABLE
                }
                statuses[kind] = status
                hints[i] = statusName(status)
                dialog.listView.invalidateViews()
            }
        }
        dialog.setOnDismissListener { jobs.forEach { it.cancel() } }
    }

    private fun confirmSpeechBeta() {
        AlertDialog.Builder(this).setTitle("Тестирование моделей Google")
            .setMessage("Basic и Advanced доступны для тестирования с 18 лет. " +
                "Они распознают звук на телефоне. Google получает технические метрики работы ML Kit.\n\n" +
                "Если язык фразы не совпадёт с выбранным, Ladvo сможет повторить распознавание через Basic. " +
                "Отключить модели можно здесь же.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Мне есть 18, включить") { _, _ ->
                prefs.edit { putBoolean(SpeechOptions.GOOGLE_SPEECH, true) }
                refresh()
                chooseVoice()
            }.show().also(::track)
    }

    private fun setVoice(kind: Voice, locale: String) {
        prefs.edit().putString(voicePreference(locale), kind.name).apply()
        refresh()
    }

    private fun download(kind: Voice, locale: String) {
        AlertDialog.Builder(this).setTitle("Скачать ${kind.title}?")
            .setMessage("Android загрузит модель на устройство. Рекомендуется Wi-Fi.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Скачать") { _, _ ->
                scope.launch {
                    try {
                        recognition.text = "Загрузка…"
                        downloadModel(kind, locale) { recognition.text = "Загружено ${it / 1048576} МБ" }
                        if (inspect(kind, locale) == FeatureStatus.AVAILABLE) setVoice(kind, locale)
                        else notice("Модель ещё не готова")
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        notice("Не удалось загрузить модель")
                    } finally { refresh() }
                }
            }.show().also(::track)
    }

    private fun notice(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    @Deprecated("Android permission callback")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 43 || permissions.firstOrNull() != RECORD_AUDIO || results.isEmpty()) return
        prefs.edit {
            putBoolean("microphoneBlocked",
                results.first() != PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(RECORD_AUDIO))
        }
        refreshBubble()
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED && prefs.contains("microphoneBlocked")) {
            prefs.edit { remove("microphoneBlocked") }
        }
        updates.resume()
        downloads.ensure()
        refresh()
    }
    override fun onStart() { super.onStart(); observation = workspace.observe(scope) }
    override fun onStop() { observation?.cancel(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Restore only the page. Valid edits are already stored. Never serialize fields or API keys.
        panel?.takeIf { it.second.isShowing }?.let { outState.putString("settingsPage", it.first.name) }
        if (guide?.accessibilityOpened == true) outState.putBoolean("accessibilityOpened", true)
    }
    override fun onDestroy() {
        scope.cancel()
        windows.toList().asReversed().forEach { it.dismiss() }
        super.onDestroy()
    }
}
