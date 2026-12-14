package app.fold.voice

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView

internal fun testUpdates(screen: Activity, results: Bundle) {
    val updates = Updates(screen)
    val schedule = updates.scheduleInfo(periodic = true)
    check(schedule.isPeriodic && schedule.isPersisted && schedule.isRequireStorageNotLow)
    check(schedule.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true)
    check(!updates.scheduleInfo(periodic = false).isPeriodic)

    val pm = screen.packageManager
    val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    val owner = pm.getPackageInfo(screen.packageName, flags)
    // Read the actual archive. PackageManager may return the same cached object for two lookups.
    val candidate = checkNotNull(pm.getPackageArchiveInfo(screen.applicationInfo.sourceDir, flags))
    check(candidate !== owner && candidate.signingInfo != null)
    val meta = AppRelease(owner.longVersionCode + 1, "1.2.3", 10, "f".repeat(64))
    check(!validUpdate(owner, candidate, meta))
    candidate.longVersionCode = meta.versionCode
    candidate.versionName = meta.versionName
    check(validUpdate(owner, candidate, meta))
    check(!validUpdate(owner, candidate, meta.copy(versionName = "1.2.4")))
    candidate.packageName = "wrong.package"
    check(!validUpdate(owner, candidate, meta))
    candidate.packageName = screen.packageName
    candidate.signingInfo = null
    check(!validUpdate(owner, candidate, meta))
    results.putString("update_policy_and_identity", "OK")

    // Exercise stale callbacks only on a fresh instrumentation install.
    val state = screen.getSharedPreferences("updates", Context.MODE_PRIVATE)
    if (state.all.isEmpty()) {
        try {
            state.edit().putInt("session", Int.MAX_VALUE).putBoolean("confirm", true).apply()
            updates.resume()
            check(!updates.confirming && !state.contains("session"))
            val callback = Intent("app.fold.voice.INSTALL_RESULT")
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, 41)
            state.edit().putInt("session", 42).apply()
            updates.result(callback)
            check(state.getInt("session", -1) == 42 && !updates.confirming)
            updates.result(callback.putExtra(PackageInstaller.EXTRA_SESSION_ID, 42))
            check(!updates.confirming && !state.contains("session"))
            results.putString("update_session_recovery", "OK")
        } finally {
            state.edit().clear().apply()
        }
    }

    val panel = screen.showUpdates(updates)
    try {
        fun children(v: View): List<View> = if (v is ViewGroup)
            (0 until v.childCount).flatMap { children(v.getChildAt(it)) } else listOf(v)
        val widgets = children(panel.requireViewById(android.R.id.content))
        val toggle = widgets.filterIsInstance<Switch>().single()
        check(widgets.filterIsInstance<TextView>().map { it.text.toString() }
            .containsAll(listOf("Конфиденциальность", "Лицензии компонентов")))
        check(toggle.isChecked == updates.enabled)
        checkPageWidth(screen, panel, toggle)
        check(widgets.single { it.contentDescription == "Назад" }.performClick() && !panel.isShowing)
        results.putString("update_settings", "OK")
    } finally {
        panel.dismiss()
    }
}
