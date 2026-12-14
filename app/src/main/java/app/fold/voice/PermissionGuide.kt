package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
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
import androidx.core.view.children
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

internal fun servicePath(manufacturer: String, brand: String): String {
    val device = listOf(manufacturer.lowercase(), brand.lowercase())
    return when {
        device.any { it == "xiaomi" || it == "redmi" || it == "poco" } ->
            "Откройте «Скачанные приложения» → Ladvo. Если видите Ladvo сразу, нажмите на название."
        "samsung" in device -> "Откройте «Установленные приложения» → Ladvo."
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
    private val request: (PermissionAction) -> Unit
) {
    val dialog = Dialog(host, R.style.LadvoTheme)
    private val ui = SettingsDesign(dialog.context)
    private val scroll = ScrollView(dialog.context)
    private val steps = ui.group()
    private var previous: DictationAccess? = null
    private var closeAnswer: (() -> Unit)? = null

    fun show(state: DictationAccess): Dialog = with(ui) {
        val root = column()
        root.addView(host.settingsHeader("Разрешения", dialog::dismiss))
        val body = column().apply { setPadding(0, dp(6), 0, dp(20)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        steps.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        body.addView(steps)
        update(state)
        body.addView(heading("Помощь"))
        val help = group()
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
                    setOnClickListener {
                        if (action == PermissionAction.APP_INFO) {
                            // After clearing a restriction the user must still enable the service.
                            closeAnswer?.invoke()
                            scroll.scrollTo(0, steps.children.firstOrNull { it.isClickable }?.top ?: 0)
                        }
                        request(action)
                    }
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
        question("Android блокирует включение?",
            "Если строка Ladvo серая, нажмите на неё один раз. Закройте предупреждение об ограниченном доступе.\n\n" +
                "Продолжайте, только если доверяете разработчику и источнику APK. В сведениях о Ladvo выберите " +
                "⋮ → «Разрешить доступ к настройкам». Вернитесь сюда и снова нажмите «Служба Ladvo».",
            PermissionAction.APP_INFO)
        question("Почему Android просит полный доступ?",
            "Android предупреждает о возможностях службы. Ladvo использует её для кнопки и вставки текста. " +
                "Чтобы расставить пробелы, приложение запрашивает по одному символу с каждой стороны курсора " +
                "или выделения. Доступ к дереву элементов экрана отключён. " +
                "На маленьком экране прокрутите предупреждение, чтобы увидеть варианты ответа.")
        page(dialog, root)
        dialog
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
        if (state.ready && previous?.ready == false) {
            closeAnswer?.invoke()
            scroll.scrollTo(0, 0)
        }
        previous = state
        steps.removeAllViews()
        fun step(title: String, copy: String, complete: Boolean, action: PermissionAction) {
            if (steps.isNotEmpty()) addDivider(steps)
            steps.addView(column().apply {
                addView(label(title, 17, ink, true).apply {
                    isAccessibilityHeading = true
                    setPadding(dp(16), dp(16), dp(16), dp(6))
                    if (complete) {
                        setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.checkmark, 0)
                        stateDescription = "Готово"
                    }
                })
                addView(paragraph(copy))
                if (complete) setPadding(0, 0, 0, dp(12))
                else {
                    addView(command(action.title))
                    background = ripple(0)
                    isFocusable = true
                    setOnClickListener { request(action) }
                }
            })
        }
        val manual = !state.microphone && state.microphoneBlocked
        val mic = when {
            manual -> "Откройте «Разрешения» → «Микрофон» и разрешите доступ при использовании приложения."
            state.microphone -> "Запись начинается по нажатию на кнопку над клавиатурой."
            else -> "Выберите «При использовании приложения». Запись начнётся только по нажатию на кнопку диктовки."
        }
        step("Микрофон", mic, state.microphone,
            if (manual) PermissionAction.APP_INFO else PermissionAction.MICROPHONE)
        val purpose = "Показывает кнопку над клавиатурой и вставляет текст в активное поле."
        val service = when (state.service) {
            ServiceStatus.CONNECTED -> purpose
            ServiceStatus.WAITING -> "Служба включена, но ещё не подключилась. Подождите несколько секунд. " +
                "Если ничего не изменилось, выключите и снова включите основной переключатель Ladvo."
            ServiceStatus.INACTIVE -> purpose + "\n\n" + servicePath(Build.MANUFACTURER, Build.BRAND) +
                " Включите основной переключатель. «Быстрый запуск» оставьте выключенным."
        }
        step("Служба Ladvo", service, state.service == ServiceStatus.CONNECTED, PermissionAction.ACCESSIBILITY)
        if (state.ready) {
            if (!state.showButton) {
                step("Кнопка выключена", "Разрешения выданы. Осталось включить кнопку в Ladvo.",
                    false, PermissionAction.ENABLE_BUTTON)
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
