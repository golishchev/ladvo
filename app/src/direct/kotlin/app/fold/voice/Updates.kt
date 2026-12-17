package app.fold.voice

import android.app.Activity
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.edit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

// Hashing the download checks the transport. Trust only the installed APK's actual signer.
internal fun validUpdate(installed: PackageInfo, apk: PackageInfo, release: AppRelease): Boolean {
    val signer = installed.signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
    return apk.packageName == installed.packageName && apk.longVersionCode > installed.longVersionCode &&
        apk.longVersionCode == release.versionCode && apk.versionName == release.versionName &&
        apk.signingInfo?.apkContentsSigners?.singleOrNull() == signer
}

internal class Updates(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val manager = app.packageManager
    private val installer = manager.packageInstaller
    private val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    val installed: PackageInfo = manager.getPackageInfo(app.packageName, flags)
    val enabled get() = prefs.getBoolean("automatic", false)
    val allowed get() = manager.canRequestPackageInstalls()
    val confirming get() = prefs.getBoolean("confirm", false)
    val actionLabel get() = when {
        !confirming -> "Проверить и обновить"
        approval == null -> "Повторить установку"
        else -> "Подтвердить установку"
    }
    val message get() = prefs.getString("message", null)
    val changes = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun summary(): String {
        val status = when {
            confirming -> actionLabel
            enabled && !allowed -> "Нужно разрешение"
            enabled -> "Автоматически"
            else -> "Вручную"
        }
        return "${installed.versionName} · $status"
    }

    fun status(text: String) {
        prefs.edit { putString("message", text) }
    }

    fun scheduleInfo(periodic: Boolean): JobInfo =
        JobInfo.Builder(if (periodic) DAILY else NOW, ComponentName(app, UpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresStorageNotLow(true)
            .setPersisted(true)
            .apply { if (periodic) setPeriodic(TimeUnit.DAYS.toMillis(1)) }
            .build()

    fun request(host: Activity, automatic: Boolean) {
        if (!allowed) {
            prefs.edit { putBoolean("request", automatic) }
            try {
                host.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", app.packageName, null)))
            } catch (_: RuntimeException) {
                prefs.edit { remove("request") }
                status("Откройте настройки Android и разрешите установку из Ladvo.")
            }
            return
        }
        if (confirming && approval != null && !automatic) {
            try {
                host.startActivity(approval)
                return
            } catch (_: RuntimeException) {
                // A confirmation can expire. Revalidate the saved APK before retrying.
                approval = null
            }
        }
        queue(automatic)
    }

    private fun queue(automatic: Boolean) {
        if (automatic) {
            if (scheduler.schedule(scheduleInfo(true)) != JobScheduler.RESULT_SUCCESS) {
                status("Android не смог включить автообновление.")
                return
            }
            prefs.edit { putBoolean("automatic", true) }
        }
        if (confirming) discardSession()
        status("Ждём безлимитную сеть и свободное место.")
        if (scheduler.schedule(scheduleInfo(false)) != JobScheduler.RESULT_SUCCESS)
            status("Не удалось запланировать проверку. Попробуйте ещё раз.")
    }

    fun disable() {
        prefs.edit { putBoolean("automatic", false).remove("request") }
        scheduler.cancel(DAILY)
        scheduler.cancel(NOW)
        if (confirming) discardSession()
        if (sessionId < 0) clearDownload()
        status("Автообновление выключено.")
    }

    fun resume() {
        recoverApproval()
        if (prefs.contains("request")) {
            val automatic = prefs.getBoolean("request", false)
            prefs.edit { remove("request") }
            if (allowed) queue(automatic) else status("Android не разрешил установку обновлений.")
        } else if (enabled && allowed && scheduler.getPendingJob(DAILY) == null) {
            scheduler.schedule(scheduleInfo(true))
        }
    }

    private val sessionId get() = prefs.getInt("session", -1)
    private fun discardSession() {
        val id = sessionId
        approval = null
        prefs.edit { remove("session").remove("confirm") }
        if (id >= 0) runCatching { installer.abandonSession(id) }
    }

    private val directory get() = File(app.noBackupFilesDir, "updates")

    private fun clearDownload() {
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun recoverApproval() {
        if (!confirming) return
        if (sessionId < 0 || installer.getSessionInfo(sessionId) == null) {
            discardSession()
            status("Время подтверждения истекло. Повторите проверку.")
        } else if (approval == null) {
            // Android's approval Intent is deliberately never serialized to disk.
            status("Для нового запроса Android повторите установку.")
        }
    }

    fun update(network: android.net.Network, active: () -> Boolean) {
        if (!active()) return
        recoverApproval()
        if (confirming) return
        if (!allowed) {
            status("Для установки обновлений нужно разрешение Android.")
            return
        }
        if (sessionId >= 0) {
            if (installer.getSessionInfo(sessionId)?.isCommitted == true) return
            discardSession()
        }
        status("Проверяем версию на ladvo.ru…")
        val release = UpdateDownload.latest(network)
        if (!active()) return
        if (release.versionCode <= installed.longVersionCode) {
            status("Установлена последняя версия.")
            return
        }
        val folder = directory
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Update directory unavailable")
        val apk = File(folder, "${release.sha256}.apk")
        folder.listFiles()?.filter { it != apk }?.forEach { it.delete() }
        if (StatFs(folder.path).availableBytes < release.size * 2 - apk.length().coerceAtMost(release.size)) {
            status("Недостаточно места для загрузки и установки обновления.")
            return
        }
        status("Загружаем Ladvo ${release.versionName}…")
        UpdateDownload.fetch(network, release, apk, active)
        status("Проверяем подпись обновления…")
        val info = manager.getPackageArchiveInfo(apk.absolutePath, flags)
        if (info == null || !validUpdate(installed, info, release)) {
            apk.delete()
            status("Подпись или версия не совпадает. Обновление отклонено.")
            return
        }
        if (active()) install(apk, active)
    }

    private fun install(apk: File, active: () -> Boolean) {
        if (BubbleService.dictating) throw Dictating()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        var submitted = false
        try {
            // Recover the session even if Android kills the job halfway through the copy.
            check(prefs.edit().putInt("session", id).commit())
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    apk.inputStream().use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            if (!active()) return
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                    session.fsync(output)
                }
                if (!active()) return
                if (!allowed) {
                    status("Для установки обновлений нужно разрешение Android.")
                    return
                }
                if (BubbleService.dictating) throw Dictating()
                val intent = Intent(app, InstallResult::class.java).setAction(INSTALL_ACTION)
                // PackageInstaller supplies the status extras on the explicit callback.
                val callback = PendingIntent.getBroadcast(app, id, intent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                status("Устанавливаем обновление…")
                session.commit(callback.intentSender)
                submitted = true
            }
        } finally {
            if (!submitted) {
                runCatching { installer.abandonSession(id) }
                prefs.edit { remove("session") }
            }
        }
    }

    fun result(intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            approval = null
            prefs.edit { remove("session").remove("confirm").remove("message") }
            clearDownload()
            ModelDownloads(app).ensure()
            if (enabled) scheduler.schedule(scheduleInfo(true))
            return
        }
        if (intent.action != INSTALL_ACTION || sessionId < 0 ||
            intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            approval = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            if (approval == null) {
                discardSession()
                status("Android не выдал запрос подтверждения. Повторите установку.")
                return
            }
            prefs.edit {
                putBoolean("confirm", true)
                putString("message", "Android просит подтвердить установку.")
            }
            return
        }
        approval = null
        prefs.edit { remove("session").remove("confirm") }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) clearDownload()
        status(when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Обновление установлено."
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Установка отменена."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Недостаточно места для установки."
            else -> "Android не установил обновление. Повторите попытку."
        })
    }

    class Dictating : Exception()
    companion object {
        const val DAILY = 3001
        const val NOW = 3002
        const val INSTALL_ACTION = "app.fold.voice.INSTALL_RESULT"
        private var approval: Intent? = null
    }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED || intent.action == Updates.INSTALL_ACTION)
            Updates(context).result(intent)
    }
}
