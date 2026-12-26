package app.platelog.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.platelog.Diary
import app.platelog.data.DEFAULT_CHANNEL
import app.platelog.data.releaseUrl
import java.net.HttpURLConnection
import java.net.URL
import java.io.File
import java.util.concurrent.TimeUnit

/** Update state and notifications, as in the expense tracker app. */
object Updates {
    enum class Note(val id: Int, val title: String, val text: String) {
        AVAILABLE(13, "App update available", "Tap to install the new version."),
        FAILED(14, "The update was not installed", "Tap to try again."),
    }

    private const val CHANNEL = "updates"
    private const val KEY = "update_info"
    private const val CHANNEL_KEY = "update_channel"

    private fun prefs(context: Context) = Diary.prefs(context)

    /** The newer release the server offered at the last check, or null. */
    fun available(context: Context): UpdateInfo? =
        UpdateInfo.parse(prefs(context).getString(KEY, null))?.takeIf { it.isNewerThan(Installer.installedVersionCode(context)) }

    /** The GitHub repository updates come from. */
    fun channel(context: Context): String = prefs(context).getString(CHANNEL_KEY, null) ?: DEFAULT_CHANNEL

    fun setChannel(context: Context, channel: String) {
        prefs(context).edit().putString(CHANNEL_KEY, channel).remove(KEY).apply() // an offer from the old channel no longer counts
        refresh(context)
    }

    /** Public release files, so no sign-in is involved. Redirects stay on HTTPS. */
    fun client(context: Context) = UpdateClient { path ->
        val file = if (path == "app/latest") "latest.json" else "kalculator.apk"
        (URL(releaseUrl(channel(context), file)).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
        }
    }

    /** Checks the channel (blocking), remembers the answer and shows or removes the notification. */
    fun check(context: Context): UpdateCheck {
        val app = context.applicationContext
        val result = client(app).check(Installer.installedVersionCode(app))
        when (result) {
            is UpdateCheck.Available -> prefs(app).edit().putString(KEY, result.info.toJson()).apply()
            UpdateCheck.UpToDate -> prefs(app).edit().remove(KEY).apply()
            else -> {} // offline or signed out: keep what we knew
        }
        refresh(app)
        return result
    }

    fun refresh(context: Context) {
        if (available(context) != null) post(context, Note.AVAILABLE)
        else context.getSystemService(NotificationManager::class.java).cancel(Note.AVAILABLE.id)
    }

    fun post(context: Context, note: Note) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return // the app asks for this permission when it opens
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val name = available(context)?.versionName
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (note == Note.AVAILABLE && name != null) "${note.title}: $name" else note.title)
            .setContentText(available(context)?.notes?.ifBlank { null } ?: note.text)
            .setContentIntent(installIntent(context, note.id))
            .setOnlyAlertOnce(true) // reposting the same note stays quiet
            .build()
        manager.notify(note.id, notification)
    }

    fun installIntent(context: Context, requestCode: Int = 0): PendingIntent = PendingIntent.getActivity(
        context, requestCode, Intent(context, UpdateActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Updates.check(applicationContext)
        return Result.success()
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Every six hours, so a phone where the app is never opened still learns about updates. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS).setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("update-check", ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun enqueueNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<UpdateWorker>().setConstraints(online).build()
            WorkManager.getInstance(context).enqueueUniqueWork("update-check-now", ExistingWorkPolicy.REPLACE, request)
        }
    }
}

/** Downloads the offered update and hands it to Android, which asks the user to confirm. */
class InstallWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val info = Updates.available(app) ?: return Result.success()
        val file = File(app.cacheDir, "update.apk")
        when (val result = Updates.client(app).download(info, file)) {
            is DownloadResult.Ok -> try {
                Installer.install(app, result.file)
            } catch (e: Exception) {
                Updates.post(app, Updates.Note.FAILED)
            } finally {
                file.delete() // Android keeps its own copy once the install session is committed
            }
            is DownloadResult.Failed -> Updates.post(app, Updates.Note.FAILED)
        }
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<InstallWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("install-update", ExistingWorkPolicy.KEEP, request)
        }
    }
}
