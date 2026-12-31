package com.mwalczak.dreams.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mwalczak.dreams.DreamsApp
import com.mwalczak.dreams.MainActivity
import com.mwalczak.dreams.R
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Tells about a newer version also when the app is closed: once about each, and without a sound, as someone may be asleep. */
class UpdateNotice(private val context: Context, private val updater: Updater) {
    private val store = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val system = NotificationManagerCompat.from(context)

    /** Android lets it show them. */
    val allowed get() = system.areNotificationsEnabled()

    /** The system's question is put to the user only once; later the settings lead to it. */
    fun mayAsk() = !allowed && !store.getBoolean(ASKED, false)
    fun asked() = store.edit { putBoolean(ASKED, true) }

    /** From now on, a few times a day. Local builds never update. */
    fun start() {
        val build = updater.state.value.currentBuild
        if (build == 0) return
        if (store.getInt(TOLD, 0) <= build) system.cancel(ID)
        val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "update", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<UpdateWorker>(4, TimeUnit.HOURS).setConstraints(online).build(),
        )
    }

    suspend fun check() {
        val new = try {
            updater.look() ?: return
        } catch (_: IOException) {
            return
        }
        // One that couldn't be shown is told when Android allows it.
        if (!allowed || store.getInt(TOLD, 0) >= new.build) return
        system.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName("Nowe wersje aplikacji").build())
        // The same as touching the icon, so what is being written stays open.
        val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val notice = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notice).setContentTitle("Nowa wersja aplikacji: 1.${new.build}").setContentText("Dotknij, aby ją zainstalować.")
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_STATUS).build()
        try {
            system.notify(ID, notice)
            store.edit { putInt(TOLD, new.build) }
        } catch (_: SecurityException) {
            // Forbidden a moment ago.
        }
    }

    private companion object {
        const val CHANNEL = "updates"
        const val ID = 1
        const val TOLD = "told"
        const val ASKED = "asked"
    }
}

class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as DreamsApp).updateNotice.check()
        return Result.success()
    }
}
