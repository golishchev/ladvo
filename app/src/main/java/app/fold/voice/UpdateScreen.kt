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
import android.widget.Toast

internal fun Activity.showUpdates(updates: Updates): Dialog {
    val host = this
    val dialog = Dialog(this, R.style.LadvoTheme)
    with(SettingsDesign(dialog.context)) {
        val root = column()
        root.addView(settingsHeader("Обновления", dialog::dismiss))
        val body = column().apply { setPadding(0, dp(6), 0, dp(18)) }
        root.addView(ScrollView(dialog.context).apply { addView(body) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addUpdateControls(host, dialog, body, updates)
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
        page(dialog, root)
    }
    return dialog
}
