package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal fun Activity.showUpdates(updates: Updates): Dialog {
    val host = this
    val dialog = Dialog(this, R.style.LadvoTheme)
    val scope = MainScope()
    with(SettingsDesign(dialog.context)) {
        val root = column()
        root.addView(settingsHeader("Обновления", dialog::dismiss))
        val body = column().apply { setPadding(0, dp(6), 0, dp(18)) }
        root.addView(ScrollView(dialog.context).apply { addView(body) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val controls = group()
        body.addView(controls)
        val automatic = Switch(dialog.context).apply {
            styleSwitch(this)
            isChecked = updates.enabled
            text = "Автообновление"
            textSize = 16f
            typeface = medium
            setTextColor(ink)
            minHeight = dp(60)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            isSaveEnabled = false
            setOnClickListener {
                if (isChecked) updates.request(host, automatic = true) else updates.disable()
                isChecked = updates.enabled
            }
        }
        controls.addView(automatic)
        addDivider(controls)
        val check = label("", 16, accent).apply {
            typeface = medium
            minHeight = dp(58)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = ripple(0)
            isFocusable = true
            setOnClickListener { updates.request(host, automatic = false) }
        }
        controls.addView(check)
        val status = label("", 15, muted).apply {
            setPadding(dp(8), dp(14), dp(8), dp(6))
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(status)
        body.addView(heading("Как это работает"))
        body.addView(label("Если включить автообновление, Ladvo будет проверять версию на ladvo.ru примерно раз в сутки. " +
            "Для проверки и загрузки нужна безлимитная сеть. Размер APK около 840 МиБ. " +
            "Во время диктовки установка откладывается.\n\n" +
            "При первом включении разрешите установку приложений из Ladvo в настройках Android. " +
            "Ladvo проверит версию, контрольную сумму и подпись. Если Android запросит подтверждение, вернитесь на эту страницу.",
            15, ink).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(dp(8), 0, dp(8), dp(12))
            })
        for ((title, url) in listOf(
            "Конфиденциальность" to "https://ladvo.ru/privacy/",
            "Лицензии компонентов" to "https://github.com/golishchev/ladvo/blob/main/THIRD_PARTY.md"
        )) {
            body.addView(label(title, 15, accent).apply {
                minHeight = dp(48)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, dp(8), 0)
                isFocusable = true
                background = ripple(0)
                setOnClickListener {
                    try {
                        host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(host, "Не удалось открыть браузер", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        }
        scope.launch {
            updates.changes.collect {
                automatic.isChecked = updates.enabled
                check.text = updates.actionLabel
                val note = updates.message?.let { "\n$it" }.orEmpty()
                status.text = host.getString(R.string.update_version, updates.installed.versionName, note)
            }
        }
        dialog.setOnDismissListener { scope.cancel() }
        page(dialog, root)
    }
    return dialog
}
