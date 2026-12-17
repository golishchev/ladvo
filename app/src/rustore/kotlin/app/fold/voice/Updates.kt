package app.fold.voice

import android.app.Activity
import android.app.Dialog
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.LinearLayout
import kotlinx.coroutines.flow.emptyFlow

/** RuStore handles app updates. Only the two speech models are downloaded by Ladvo. */
internal class Updates(context: Context) {
    private val app = context.applicationContext
    val version = app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0)).versionName
    val changes = emptyFlow<Unit>()

    fun summary() = "$version · RuStore"

    fun resume() {
        // A user switching from the website build may have scheduled a manual or periodic check.
        val jobs = app.getSystemService(JobScheduler::class.java)
        for (id in 3001..3002) if (jobs.getPendingJob(id) != null) jobs.cancel(id)
    }
}

internal fun SettingsDesign.addUpdateControls(host: Activity, dialog: Dialog, body: LinearLayout, updates: Updates) {
    body.addView(heading(host.getString(R.string.update_version, updates.version, "")))
    body.addView(label("Обновления приложения доступны в RuStore. Обе модели для диктовки Ladvo загружает отдельно при первом запуске.", 16, ink).apply {
        setLineSpacing(dp(3).toFloat(), 1f)
        setPadding(dp(8), 0, dp(8), dp(12))
    })
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Updates(context).resume()
            ModelDownloads(context).ensure()
        }
    }
}
