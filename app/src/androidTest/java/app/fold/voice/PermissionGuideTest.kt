package app.fold.voice

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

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
    check("Установленные приложения" in servicePath("samsung", "samsung"))
    check("Ladvo" in servicePath("other", "android"))

    // No microphone prompt, network request or system setting change during instrumentation.
    val actions = mutableListOf<PermissionAction>()
    val guide = PermissionGuide(screen) { actions.add(it) }
    val initial = DictationAccess(false, ServiceStatus.INACTIVE, showButton = true, microphoneBlocked = false)
    val dialog = guide.show(initial)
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
        val card = label("Микрофон").parent.parent as View
        checkPageWidth(screen, dialog, card)
        check(!initial.ready && actions.isEmpty())
        check(texts().any { "Быстрый запуск" in it.text })
        click("Микрофон")
        click("Служба Ladvo")
        check(actions == listOf(PermissionAction.MICROPHONE, PermissionAction.ACCESSIBILITY))
        guide.update(initial.copy(microphoneBlocked = true))
        click("Микрофон")
        check(actions.last() == PermissionAction.APP_INFO)
        guide.update(initial.copy(microphone = true))
        check(texts().none { it.text == "Разрешить микрофон" })
        click("Android блокирует включение?")
        check(texts().any { "Разрешить доступ к настройкам" in it.text && "серая" in it.text })
        click("Открыть сведения о Ladvo")
        check(actions.last() == PermissionAction.APP_INFO)
        check(texts().none { "Разрешить доступ к настройкам" in it.text })
        click("Где найти Ladvo в HyperOS?")
        check(texts().any { "Дополнительные настройки" in it.text && "Расширенные настройки" in it.text })
        click("Где найти Ladvo в HyperOS?")
        results.putString("permission_routes", "OK")

        val pending = initial.copy(microphone = true, service = ServiceStatus.WAITING)
        guide.update(pending)
        check(!pending.ready && texts().any { "выключите и снова включите" in it.text })
        click("Android блокирует включение?")
        val ready = pending.copy(service = ServiceStatus.CONNECTED)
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
