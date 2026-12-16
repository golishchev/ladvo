package app.fold.voice

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.UUID

internal fun testPermissionGuide(screen: Activity, results: Bundle) {
    val component = ComponentName(screen, BubbleService::class.java)
    val service = screen.packageManager.getServiceInfo(component, 0)
    check(service.loadLabel(screen.packageManager) == "Ladvo")
    check(service.permission == android.Manifest.permission.BIND_ACCESSIBILITY_SERVICE)
    check(serviceListed(component, "other/.SomeService:" + component.flattenToShortString()))
    check(serviceListed(component, component.flattenToString()))
    check(!serviceListed(component, "other/.BubbleService:bad:" + component.flattenToString() + "Test"))
    check(!serviceListed(component, null))
    results.putString("service_label", "OK")

    val xiaomi = servicePath("Xiaomi", "Xiaomi")
    check("Скачанные приложения" in xiaomi)
    check(servicePath("other", "POCO") == xiaomi && servicePath("REDMI", "") == xiaomi)
    val samsung = servicePath("Samsung", "samsung")
    check("Установленные приложения" in samsung && "Установленные службы" in samsung)
    check(servicePath("other", "SAMSUNG") == samsung)
    check("Ladvo" in servicePath("other", "android"))

    // No microphone prompt, network request or system setting change during instrumentation.
    val actions = mutableListOf<PermissionAction>()
    val initial = DictationAccess(false, ServiceStatus.INACTIVE, showButton = true, microphoneBlocked = false)
    val mic = initial.copy(microphone = true)
    val pending = mic.copy(service = ServiceStatus.WAITING)
    val ready = mic.copy(service = ServiceStatus.CONNECTED)
    val file = "setup-test-${UUID.randomUUID()}"
    val prefs = screen.getSharedPreferences(file, Context.MODE_PRIVATE)
    try {
        check(shouldStartSetup(prefs, initial) && shouldStartSetup(prefs, mic))
        check(!shouldStartSetup(prefs, ready) && !shouldStartSetup(prefs, pending))
        check(!shouldStartSetup(prefs, initial.copy(showButton = false)))
        OpenAiAccess.chooseLocal(prefs, Editor.QWEN)
        check(!shouldStartSetup(prefs, initial))
    } finally {
        screen.deleteSharedPreferences(file)
    }
    var guide = PermissionGuide(screen, firstRun = true) { actions.add(it) }
    var dialog = guide.show(initial)
    try {
        fun texts(view: View = dialog.window!!.decorView): List<TextView> = when {
            view.visibility != View.VISIBLE -> emptyList()
            view is TextView -> listOf(view)
            view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }
        fun label(text: String) = texts().single { it.text == text }
        fun click(text: String) {
            val row = generateSequence<View>(label(text)) { it.parent as? View }.first { it.isClickable }
            check(row.performClick())
        }
        fun checkButton(title: String) {
            val button = label(title)
            val size = 48 * screen.resources.displayMetrics.density
            check(button.isClickable && button.width >= size && button.height >= size) { title }
        }
        val card = label("Микрофон").parent.parent as View
        checkPageWidth(screen, dialog, card) {
            checkButton("Разрешить микрофон")
            checkButton("Позже")
        }
        check(!initial.ready && actions.isEmpty())
        check(texts().any { it.text == "Шаг 1 из 2" })
        check(texts().none { it.text == "Включить диктовку" || it.text == "Служба Ladvo" })
        click("Разрешить микрофон")
        check(actions == listOf(PermissionAction.MICROPHONE))
        guide.update(initial.copy(microphoneBlocked = true))
        click("Открыть сведения о Ladvo")
        check(actions.last() == PermissionAction.APP_INFO)
        guide.update(mic)
        check(texts().any { it.text == "Шаг 2 из 2" })
        check(texts().none { it.text == "Разрешить микрофон" })
        check(texts().none { it.text == "Ladvo выделена серым?" })
        check(texts().any { "Быстрый запуск" in it.text })
        click("Включить диктовку")
        check(actions.last() == PermissionAction.ACCESSIBILITY)
        guide.update(mic)
        label("Ladvo выделена серым?")
        check(texts().any { "⋮" in it.text && "Разрешить доступ к настройкам" in it.text &&
            "доверяете" in it.text && "APK" in it.text })
        checkPageWidth(screen, dialog, card) {
            checkButton("Включить диктовку")
            checkButton("Открыть сведения о Ladvo")
        }
        if (screen.resources.configuration.fontScale <= 1.1f) {
            val root = dialog.requireViewById<ViewGroup>(android.R.id.content)
            root.atWindow(360, 800)
            for (title in listOf("Ladvo выделена серым?", "Открыть сведения о Ladvo")) {
                val view = label(title)
                val bounds = Rect()
                view.getDrawingRect(bounds)
                root.offsetDescendantRectToMyCoords(view, bounds)
                check(bounds.top >= 0 && bounds.bottom <= root.height) { "$title: $bounds" }
            }
        }
        check(guide.accessibilityOpened)
        // Recreate while Android Settings covers the activity. No new request on restore.
        dialog.dismiss()
        guide = PermissionGuide(screen, firstRun = true, accessibilityOpened = guide.accessibilityOpened) {
            actions.add(it)
        }
        dialog = guide.show(mic)
        check(actions.size == 3)
        label("Ladvo выделена серым?")
        click("Открыть сведения о Ladvo")
        check(actions.last() == PermissionAction.APP_INFO)
        guide.update(mic)
        click("Включить диктовку")
        check(actions.last() == PermissionAction.ACCESSIBILITY)
        click("Где найти Ladvo в HyperOS?")
        check(texts().any { "Дополнительные настройки" in it.text && "Расширенные настройки" in it.text })
        click("Где найти Ladvo в HyperOS?")
        results.putString("permission_routes", "OK")

        guide.update(pending)
        check(dialog.isShowing && !pending.ready && texts().any { "выключите и снова включите" in it.text })
        check(texts().none { it.text == "Ladvo выделена серым?" })
        guide.update(ready.copy(showButton = false))
        check(!dialog.isShowing && actions.size == 5 && PermissionAction.ENABLE_BUTTON !in actions)
        guide = PermissionGuide(screen, firstRun = true) { actions.add(it) }
        dialog = guide.show(initial)
        click("Позже")
        check(!dialog.isShowing && actions.size == 5)
        results.putString("permission_first_run", "OK")

        guide = PermissionGuide(screen) { actions.add(it) }
        dialog = guide.show(mic)
        check(texts().none { it.text == "Позже" })
        label("Ladvo выделена серым?")
        guide.update(ready)
        check(ready.ready && texts().any { "Откройте чат" in it.text })
        check(texts().none { "Разрешить доступ к настройкам" in it.text })
        click("Как убрать вторую кнопку?")
        check(texts().any { "Быстрый запуск" in it.text && "Ярлык" in it.text })
        click("Открыть специальные возможности")
        check(actions.last() == PermissionAction.ACCESSIBILITY)
        guide.update(ready.copy(showButton = false))
        click("Показывать над клавиатурой")
        check(actions.last() == PermissionAction.ENABLE_BUTTON)
        guide.update(ready.copy(service = ServiceStatus.INACTIVE))
        check(texts().none { "Откройте чат" in it.text })
        check(texts().any { "системным ярлыком" in it.text })
        click("Как убрать вторую кнопку?")
        check(texts().none { "системным ярлыком" in it.text })
        results.putString("permission_return_and_shortcut", "OK")
    } finally {
        dialog.dismiss()
    }
}
