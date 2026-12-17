package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Switch
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal fun SettingsDesign.addUpdateControls(host: Activity, dialog: Dialog, body: LinearLayout, updates: Updates) {
    val scope = MainScope()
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
    scope.launch {
        updates.changes.collect {
            automatic.isChecked = updates.enabled
            check.text = updates.actionLabel
            val note = updates.message?.let { "\n$it" }.orEmpty()
            status.text = host.getString(R.string.update_version, updates.installed.versionName, note)
        }
    }
    dialog.setOnDismissListener { scope.cancel() }
}
