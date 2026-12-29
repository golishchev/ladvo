package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.doOnLayout
import androidx.core.view.isNotEmpty

internal enum class PermissionAction(val title: String) {
    MICROPHONE("Разрешить микрофон"),
    APP_INFO("Открыть сведения о Ladvo"),
    ACCESSIBILITY("Открыть специальные возможности"),
    ENABLE_BUTTON("Показывать над клавиатурой")
}

internal enum class ServiceStatus { INACTIVE, WAITING, CONNECTED }

internal fun serviceListed(ours: ComponentName, enabled: String?): Boolean =
    enabled?.splitToSequence(':')?.any { ComponentName.unflattenFromString(it) == ours } == true

internal fun Activity.serviceStatus(): ServiceStatus {
    // Only a live IME connection is ready. The system switch can stay on after a force stop.
    if (BubbleService.connection.value) return ServiceStatus.CONNECTED
    val enabled = try {
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    } catch (_: SecurityException) {
        null
    }
    return if (serviceListed(ComponentName(this, BubbleService::class.java), enabled)) ServiceStatus.WAITING
        else ServiceStatus.INACTIVE
}

internal data class DictationAccess(
    val microphone: Boolean, val service: ServiceStatus, val showButton: Boolean, val microphoneBlocked: Boolean
) {
    val ready get() = microphone && service == ServiceStatus.CONNECTED
    val summary get() = when {
        !microphone && service == ServiceStatus.INACTIVE -> "Настроить микрофон и службу"
        !microphone -> "Разрешить микрофон"
        service == ServiceStatus.WAITING -> "Служба ещё не подключена"
        service == ServiceStatus.INACTIVE -> "Подключить службу Ladvo"
        else -> "Микрофон и служба включены"
    }
}

// Earlier releases initialized "editor" on the first launch. Check before MainActivity migrates it.
internal fun shouldStartSetup(prefs: SharedPreferences, state: DictationAccess) =
    !prefs.contains("editor") && state.showButton && (!state.microphone || state.service == ServiceStatus.INACTIVE)

internal fun servicePath(manufacturer: String, brand: String): String {
    val device = listOf(manufacturer.lowercase(), brand.lowercase())
    return when {
        device.any { it == "xiaomi" || it == "redmi" || it == "poco" } ->
            "Откройте «Скачанные приложения» → Ladvo. Если видите Ladvo сразу, нажмите на название."
        "samsung" in device -> "Откройте «Установленные приложения» или «Установленные службы» → Ladvo."
        else -> "Выберите Ladvo в списке служб или в разделе «Скачанные приложения»."
    }
}

internal fun Activity.openPermissionSettings(action: PermissionAction) {
    val target = when (action) {
        PermissionAction.APP_INFO -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null))
        PermissionAction.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        else -> return
    }
    // Some OEMs omit individual Settings pages. Keep the manual directions available on return.
    fun open(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
    if (!open(target) && !open(Intent(Settings.ACTION_SETTINGS))) {
        Toast.makeText(this, "Откройте настройки телефона вручную", Toast.LENGTH_LONG).show()
    }
}

/** The guide stays open across system dialogs. Only the two steps change on return. */
internal class PermissionGuide(
    private val host: Activity,
    private val firstRun: Boolean = false,
    accessibilityOpened: Boolean = false,
    private val retryModels: () -> Unit = {},
    private val request: (PermissionAction) -> Unit
) {
    var accessibilityOpened = accessibilityOpened
        private set
    val dialog = Dialog(host, R.style.LadvoTheme)
    private val ui = SettingsDesign(dialog.context)
    private val scroll = ScrollView(dialog.context)
    private val body = ui.column()
    private val progress = ui.heading("")
    private val steps = ui.group()
    private val helpHeading = ui.heading("Помощь")
    private val help = ui.group()
    private val modelProgress by lazy {
        ModelProgressView(dialog.context).also {
            it.onRetry(retryModels)
            body.addView(it, body.indexOfChild(helpHeading))
        }
    }
    private var previous: DictationAccess? = null
    private var closeAnswer: (() -> Unit)? = null

    fun show(state: DictationAccess): Dialog = with(ui) {
        val root = column()
        val title = if (firstRun) "Настройка Ladvo" else "Разрешения"
        root.addView(host.settingsHeader(title, dialog::dismiss))
        body.setPadding(0, dp(6), 0, dp(20))
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        steps.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        body.addView(progress)
        body.addView(steps)
        if (firstRun) {
            body.addView(command("Позже").apply {
                gravity = Gravity.CENTER
                background = ripple(12)
                isFocusable = true
                setOnClickListener { dialog.dismiss() }
            })
            body.addView(paragraph("Продолжить можно в разделе «Разрешения».").apply {
                gravity = Gravity.CENTER
            })
        }
        body.addView(helpHeading)
        body.addView(help)
        fun question(title: String, answer: String, action: PermissionAction? = null) {
            if (help.isNotEmpty()) addDivider(help)
            val arrow = ImageView(dialog.context).apply {
                setImageResource(R.drawable.next)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val details = column().apply {
                visibility = View.GONE
                addView(paragraph(answer))
                if (action == null) setPadding(0, 0, 0, dp(12))
                else addView(command(action.title).apply {
                    background = ripple(0)
                    isFocusable = true
                    setOnClickListener { perform(action) }
                })
            }
            help.addView(LinearLayout(dialog.context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(16), dp(12), dp(12), dp(12))
                addView(label(title).apply { typeface = medium },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
                addView(arrow, dp(20), dp(20))
                background = ripple(0)
                isFocusable = true
                stateDescription = "Свёрнуто"
                setOnClickListener {
                    val expand = details.visibility != View.VISIBLE
                    closeAnswer?.invoke()
                    if (!expand) return@setOnClickListener
                    details.visibility = View.VISIBLE
                    arrow.rotation = 90f
                    stateDescription = "Развёрнуто"
                    details.doOnLayout { scroll.smoothScrollTo(0, help.top + top) }
                    closeAnswer = {
                        details.visibility = View.GONE
                        arrow.rotation = 0f
                        stateDescription = "Свёрнуто"
                        closeAnswer = null
                    }
                }
            })
            help.addView(details)
        }
        question("Как убрать вторую кнопку?",
            "Кнопка без клавиатуры может быть системным ярлыком. Она включает и выключает всю службу.\n\n" +
                "В специальных возможностях откройте Ladvo. Оставьте верхний переключатель включённым. " +
                "Выключите только «Быстрый запуск» или «Ярлык» для Ladvo.",
            PermissionAction.ACCESSIBILITY)
        question("Где найти Ladvo в HyperOS?",
            "В настройках Xiaomi, Redmi или POCO найдите «Специальные возможности» через поиск. " +
                "В разных версиях HyperOS этот пункт может быть на главном экране, в разделе «Расширенные настройки» " +
                "или «Дополнительные настройки».\n\n" +
                "Если есть вкладки, выберите «Общие». Откройте «Скачанные приложения» → Ladvo " +
                "или выберите Ladvo в списке служб.",
            PermissionAction.ACCESSIBILITY)
        question("Почему Android просит полный доступ?",
            "Android предупреждает о возможностях службы. Ladvo использует её для кнопки и вставки текста. " +
                "Чтобы расставить пробелы, приложение запрашивает по одному символу с каждой стороны курсора " +
                "или выделения. " +
                "В режиме «Сразу в поле» Ladvo также сверяет текст своей вставки перед заменой. " +
                "Доступ к дереву элементов экрана отключён. " +
                "На маленьком экране прокрутите предупреждение, чтобы увидеть варианты ответа.")
        update(state)
        page(dialog, root)
        dialog
    }

    fun showModelProgress(progress: List<ModelProgress>) = modelProgress.update(progress)

    private fun perform(action: PermissionAction) {
        val enabling = action == PermissionAction.ACCESSIBILITY && previous?.service == ServiceStatus.INACTIVE
        if (enabling) {
            accessibilityOpened = true
            // Rebuild on return even if Android left both permissions unchanged.
            previous = null
        }
        if (enabling || action == PermissionAction.APP_INFO) {
            closeAnswer?.invoke()
            scroll.scrollTo(0, 0)
        }
        request(action)
    }

    private fun paragraph(copy: String) = with(ui) {
        label(copy, 15, muted).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(16), 0, dp(16), dp(4))
        }
    }

    private fun command(title: String) = with(ui) {
        label(title, 15, accent).apply {
            typeface = medium
            minHeight = dp(48)
            setPadding(dp(16), dp(6), dp(16), dp(8))
        }
    }

    fun update(state: DictationAccess) = with(ui) {
        if (state == previous) return@with
        if (firstRun && state.ready) {
            dialog.dismiss()
            return@with
        }
        if (previous?.microphone != state.microphone || state.ready && previous?.ready == false) {
            closeAnswer?.invoke()
            scroll.scrollTo(0, 0)
        }
        previous = state
        progress.visibility = if (state.ready) View.GONE else View.VISIBLE
        progress.text = if (state.microphone) "Шаг 2 из 2" else "Шаг 1 из 2"
        helpHeading.visibility = if (state.microphone) View.VISIBLE else View.GONE
        help.visibility = helpHeading.visibility
        steps.removeAllViews()
        fun step(title: String, copy: String, action: PermissionAction? = null,
                 button: String? = null, primary: Boolean = false) {
            if (steps.isNotEmpty()) addDivider(steps)
            steps.addView(column().apply {
                addView(label(title, 17, ink, true).apply {
                    isAccessibilityHeading = true
                    setPadding(dp(16), dp(16), dp(16), dp(6))
                    if (action == null) {
                        setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.checkmark, 0)
                        stateDescription = "Готово"
                    }
                })
                addView(paragraph(copy))
                if (action == null) setPadding(0, 0, 0, dp(12))
                else {
                    val control = command(button ?: action.title).apply {
                        background = ripple(0)
                        isFocusable = true
                        setOnClickListener { perform(action) }
                    }
                    val params = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    if (primary) {
                        control.gravity = Gravity.CENTER
                        control.setTextColor(onFill)
                        control.background = shape(fill, 12)
                        control.foreground = ripple(12)
                        params.setMargins(dp(16), dp(8), dp(16), dp(16))
                    }
                    addView(control, params)
                }
            })
        }
        if (!state.microphone) {
            if (state.microphoneBlocked) step("Микрофон",
                "Откройте «Разрешения» → «Микрофон» и разрешите доступ при использовании приложения.",
                PermissionAction.APP_INFO, primary = true)
            else step("Микрофон",
                "Выберите «При использовании приложения». Запись начнётся только по нажатию на кнопку диктовки.",
                PermissionAction.MICROPHONE, primary = true)
            return@with
        }
        if (state.ready) step("Микрофон", "Запись начинается по нажатию на кнопку над клавиатурой.")
        val purpose = "Служба показывает кнопку над клавиатурой и вставляет текст в активное поле."
        when (state.service) {
            ServiceStatus.CONNECTED -> step("Служба Ladvo", purpose)
            ServiceStatus.WAITING -> step("Служба Ladvo",
                "Служба включена, но ещё не подключилась. Подождите несколько секунд. " +
                    "Если ничего не изменилось, выключите и снова включите основной переключатель Ladvo.",
                PermissionAction.ACCESSIBILITY, primary = true)
            ServiceStatus.INACTIVE -> step("Служба Ladvo",
                purpose + "\n\n" + servicePath(Build.MANUFACTURER, Build.BRAND) +
                    " Включите основной переключатель. «Быстрый запуск» не нужен.",
                PermissionAction.ACCESSIBILITY, "Включить диктовку", primary = true)
        }
        if (state.service == ServiceStatus.INACTIVE && (!firstRun || accessibilityOpened)) {
            step("Ladvo выделена серым?",
                "Нажмите на серую строку и закройте предупреждение. Только если доверяете разработчику " +
                    "и источнику APK, в сведениях о Ladvo выберите ⋮ → «Разрешить доступ к настройкам». " +
                    "Вернитесь сюда и снова нажмите «Включить диктовку».",
                PermissionAction.APP_INFO)
        }
        if (state.ready) {
            if (!state.showButton) {
                step("Кнопка выключена", "Разрешения выданы. Осталось включить кнопку в Ladvo.",
                    PermissionAction.ENABLE_BUTTON)
            } else {
                addDivider(steps)
                steps.addView(paragraph("Откройте чат или заметку и коснитесь поля ввода. " +
                    "Нажмите на волну над клавиатурой и говорите.").apply {
                    setPadding(dp(16), dp(14), dp(16), dp(16))
                    setTextColor(ink)
                })
            }
        }
    }
}
