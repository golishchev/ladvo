package app.fold.voice

import android.Manifest.permission.RECORD_AUDIO
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import kotlinx.coroutines.*
import android.content.SharedPreferences
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.text.InputType.*
import android.view.*
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun eligible(info: EditorInfo?): Boolean {
    if (info == null || info.packageName.isNullOrBlank() || info.packageName == "app.fold.voice") return false
    if (info.inputType and TYPE_MASK_CLASS != TYPE_CLASS_TEXT) return false
    if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
    return when (info.inputType and TYPE_MASK_VARIATION) {
        TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
        else -> true
    }
}

internal data class InputTarget(val app: String, val id: Int, val name: String?) {
    constructor(info: EditorInfo) : this(info.packageName, info.fieldId, info.fieldName)

    fun matches(info: EditorInfo?): Boolean = info != null && eligible(info) &&
        app == info.packageName && id == info.fieldId && name == info.fieldName
}

/** Uses Android's accessibility IME connection. No node traversal or clipboard. */
class BubbleService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    companion object {
        private val binding = MutableStateFlow(false)
        internal val connection = binding.asStateFlow()
        @Volatile internal var dictating = false
            private set
    }
    private val prefs by lazy { getSharedPreferences("options", MODE_PRIVATE) }
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var icon: BubbleView? = null
    private var styleMenu: View? = null
    private var monitor: View? = null
    private var target: InputTarget? = null
    private val anchor by lazy { BubblePosition(this, prefs) }
    private var imeHeight = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val standby = StreamStandby(scope)
    private var session: SpeechSession? = null
    private var captureFeedback: CaptureFeedback? = null
    private var job: Job? = null
    private var stopping = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            cancel(signal = false)
            standby.clear()
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun warn(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun overlay(width: Int, height: Int, suffix: String = "", extra: Int = 0) =
        LayoutParams(width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
                LayoutParams.FLAG_ALT_FOCUSABLE_IM or extra, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            title = getString(R.string.app_name) + suffix
            // BubblePosition already excludes the cutout. Don't offset the window origin a second time.
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ModelDownloads(this).ensure()
        binding.value = true
        prefs.registerOnSharedPreferenceChangeListener(this)
        if (inputMethod?.currentInputStarted == true) begin(inputMethod?.currentInputEditorInfo)
    }
    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this@BubbleService) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            // Restoring a draft calls restartInput on the same editor. A fresh input
            // session (even with the same field id) must still cancel the old insert.
            if (restarting && target?.matches(attribute) == true) {
                monitor?.requestApplyInsets()
                return
            }
            begin(attribute)
        }
        override fun onFinishInput() {
            end()
            super.onFinishInput()
        }
    }
    private fun begin(info: EditorInfo?) {
        end()
        if (info == null || !eligible(info) || !prefs.getBoolean("bubbleEnabled", true)) return
        target = InputTarget(info)
        val look = Appearance.read(prefs)
        val params = overlay(dp(look.width), dp(look.height))
        val view = BubbleView(this, look)
        icon = view
        view.visibility = View.INVISIBLE
        view.contentDescription = "Начать диктовку"
        view.stateDescription = StyleSelection.read(prefs).style.title
        view.elevation = dp(3).toFloat()
        view.setOnClickListener { toggle(view) }
        view.setOnLongClickListener { showStyles(view, params); true }
        // Insets on a small overlay describe only its own rectangle. Measure keyboard
        // height in a non-interactive, one-pixel-wide strip spanning the display.
        val sensor = View(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val frame = overlay(1, LayoutParams.MATCH_PARENT, " · Размер клавиатуры", LayoutParams.FLAG_NOT_TOUCHABLE).apply {
            // In landscape the keyboard can stop at a side cutout, short of the display edge.
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
        fun place(dx: Float, dy: Float) {
            val width = if (view.recording) (params.height * 2.1f).toInt() else dp(look.width)
            val at = anchor.place(width, params.height, imeHeight, dx, dy)
            if (view.isAttachedToWindow && (width != params.width || params.x != at.x || params.y != at.y)) {
                params.width = width
                params.x = at.x
                params.y = at.y
                wm.updateViewLayout(view, params)
            }
        }
        view.drag = { dx, dy ->
            if (dx != 0f || dy != 0f) dismissStyles()
            place(dx, dy)
        }
        sensor.setOnApplyWindowInsetsListener { _, insets ->
            if (icon === view) {
                val ime = WindowInsets.Type.ime()
                val height = if (insets.isVisible(ime)) insets.getInsets(ime).bottom else 0
                if (height != imeHeight) dismissStyles()
                imeHeight = height
                if (imeHeight == 0) cancel()
                place(0f, 0f)
                view.visibility = if (imeHeight > 0 && sameField()) View.VISIBLE else View.INVISIBLE
            }
            insets
        }
        try {
            wm.addView(view, params)
            wm.addView(sensor, frame)
            monitor = sensor
        } catch (_: WindowManager.BadTokenException) {
            if (view.isAttachedToWindow) wm.removeViewImmediate(view)
            target = null
            icon = null
        }
    }
    private fun sameField() = !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        target?.matches(inputMethod?.currentInputEditorInfo) == true && inputMethod?.currentInputConnection != null

    private fun dismissStyles() {
        val menu = styleMenu ?: return
        styleMenu = null
        wm.removeView(menu)
    }

    private fun showStyles(view: BubbleView, button: LayoutParams) {
        dismissStyles()
        fun active() = icon === view && !stopping && imeHeight > 0 && sameField()
        if (!active()) return
        val theme = AppTheme.read(prefs)
        val context = ContextThemeWrapper(this, R.style.LadvoTheme)
        if (theme != AppTheme.SYSTEM)
            context.applyOverrideConfiguration(Configuration().apply { uiMode = theme.mode })
        val menu = bubbleStyleMenu(context, prefs, canPick = ::active,
            picked = { style ->
                val message = if (OpenAiAccess.editor(prefs) == Editor.ORIGINAL)
                    "Стиль сохранён. Для правки включите Qwen или OpenAI."
                else style.title
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }, close = ::dismissStyles)
        val area = anchor.available(imeHeight)
        if (area.isEmpty) return
        menu.measure(View.MeasureSpec.makeMeasureSpec(minOf(area.width(), dp(284)), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(area.height(), View.MeasureSpec.AT_MOST))
        val bubble = Rect(button.x, button.y, button.x + button.width, button.y + button.height)
        val at = styleMenuBounds(area, bubble, menu.measuredWidth, menu.measuredHeight, dp(8))
        if (at.isEmpty) return
        // A separate, non-focusable window leaves typing and the IME connection intact.
        val params = overlay(at.width(), at.height(), " · Стиль", LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH).apply {
            x = at.left
            y = at.top
        }
        try {
            wm.addView(menu, params)
            styleMenu = menu
        } catch (_: WindowManager.BadTokenException) {
            // The input field was detached during the long press.
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dismissStyles()
        monitor?.requestApplyInsets()
    }

    private fun animate(view: BubbleView, recording: Boolean) {
        view.contentDescription = if (recording) "Остановить диктовку" else "Начать диктовку"
        view.recording = recording
        view.processing = recording
        view.level = 0
        view.drag?.invoke(0f, 0f)
    }

    private fun toggle(view: BubbleView) {
        dismissStyles()
        if (imeHeight <= 0 || !sameField() || icon !== view) return
        session?.let {
            if (!stopping) {
                stopping = true
                view.processing = true
                view.contentDescription = "Завершаю диктовку"
                it.stop()
            }
            return
        }
        if (checkSelfPermission(RECORD_AUDIO) != PERMISSION_GRANTED) {
            warn("Откройте Ladvo → Разрешения → Микрофон")
            return
        }
        val options = SpeechOptions.read(prefs).forSession(noBackupFilesDir)
        if (options == null) {
            ModelDownloads(this).ensure()
            warn("GigaAM ещё не загружена. Проверьте загрузку в Ladvo.")
            return
        }
        val current = SpeechSession(this, standby = standby) { view.level = it }
        fun connection() = if (session === current && imeHeight > 0 && sameField())
            inputMethod?.currentInputConnection else null
        val draft = if (options.streaming) InlineDraft(
            read = { before -> connection()?.getSurroundingText(before, 1, 0) },
            select = { start, end -> connection()?.setSelection(start, end) },
            write = { text -> connection()?.commitText(text, 1, null) },
            onIssue = { issue ->
                if (session === current) when (issue) {
                    InlineDraft.Issue.INCOMPLETE -> warn("Текст или курсор изменился. Проверьте конец фразы.")
                    InlineDraft.Issue.UNCONFIRMED -> {
                        warn("Поле не подтвердило вставку. Диктовка остановлена. Попробуйте режим «После паузы».")
                        cancel()
                    }
                }
            }
        ) else null
        val feedback = CaptureFeedback(view, CaptureOptions.read(prefs))
        captureFeedback = feedback
        session = current
        dictating = true
        stopping = false
        animate(view, true)
        job = scope.launch {
            var warned = false
            try {
                current.run(options,
                    currentStyle = { StyleSelection.read(prefs) },
                    onReady = {
                        view.processing = stopping
                        if (!stopping && session === current && sameField()) feedback.start()
                    },
                    onCaptureStopped = feedback::stop,
                    onProcessing = { view.processing = stopping || it },
                    onDraft = { text, complete -> draft?.update(text, complete) },
                    onPhrase = { _, phrase ->
                        if (session !== current || connection() == null ||
                            (draft?.finish(phrase) != true && !commit(phrase, options.streaming))) {
                            warn("Поле изменилось. Вставка отменена.")
                            this@BubbleService.cancel()
                        }
                    },
                    onFallback = { reason ->
                        if (!warned) warn("$reason Вставлена расшифровка.")
                        warned = true
                    },
                    onRejected = {
                        draft?.discard()
                        warn(it)
                    })
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                warn("Android не разрешил доступ к микрофону. Проверьте разрешение в «Ladvo».")
            } catch (e: Exception) {
                warn(if (e is IllegalStateException && e.message == "Android отключил микрофон")
                    "Android отключил микрофон" else "Диктовка прервана. Проверьте микрофон и модели в «Ladvo».")
            } finally {
                if (session === current) {
                    feedback.cancel()
                    captureFeedback = null
                    session = null
                    dictating = false
                    stopping = false
                    job = null
                    animate(view, false)
                }
            }
        }
    }

    private fun commit(phrase: String, streaming: Boolean): Boolean {
        if (!sameField() || imeHeight == 0) return false
        val connection = inputMethod?.currentInputConnection ?: return false
        // Resolve the insertion point at delivery time. Do not reconstruct the draft
        // from a snapshot taken before inference or before the user's manual edits.
        val around = connection.getSurroundingText(1, 1, 0)
        val text = finalInsertion(around, phrase, streaming) ?: return false
        if (!sameField()) return false
        connection.commitText(text, 1, null)
        return true
    }

    private fun cancel(signal: Boolean = true) {
        dismissStyles()
        icon?.cancelGesture()
        stopping = false
        if (session == null) return
        // A user hiding the keyboard ends dictation before the overlay detaches.
        if (signal && !getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            captureFeedback?.stop()
        else captureFeedback?.cancel()
        captureFeedback = null
        session = null
        dictating = false
        job?.cancel()
        job = null
        icon?.let { animate(it, false) }
    }

    private fun end() {
        target = null
        imeHeight = 0
        cancel()
        monitor?.let { wm.removeViewImmediate(it) }
        monitor = null
        icon?.let { wm.removeViewImmediate(it) }
        icon = null
    }
    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == StyleSelection.STYLE || key == StyleSelection.CUSTOM) {
            dismissStyles()
            icon?.stateDescription = StyleSelection.read(prefs).style.title
        }
        if (key in listOf("left", "large", "round", Appearance.SHAPE, "bubbleColor", "bubbleEnabled"))
            begin(inputMethod?.currentInputEditorInfo)
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        standby.clear()
    }
    override fun onInterrupt() { end() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onUnbind(intent: Intent): Boolean {
        end()
        standby.clear()
        binding.value = false
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        end()
        scope.cancel()
        unregisterReceiver(screenOff)
        binding.value = false
        super.onDestroy()
    }
}
