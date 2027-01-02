package com.mwalczak.dreams.inbox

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
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.ui.proposals
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Tells about new proposals when the app is closed, if the user wants that. It says only how many wait, and on a locked screen not
 * even that: nothing from the journal is ever in it.
 */
class InboxNotice(private val context: Context) {
    private val store = context.getSharedPreferences("inbox", Context.MODE_PRIVATE)
    private val system = NotificationManagerCompat.from(context)
    private val _on = MutableStateFlow(store.getBoolean(ON, false))
    val on: StateFlow<Boolean> = _on

    /** Android lets it show them. */
    val allowed get() = system.areNotificationsEnabled()

    fun start() = schedule()

    fun turn(on: Boolean) {
        store.edit { putBoolean(ON, on) }
        _on.value = on
        schedule()
        if (!on) system.cancel(ID)
    }

    private fun schedule() {
        val work = if (_on.value || store.getBoolean(SCHEDULED, false)) WorkManager.getInstance(context) else return
        if (_on.value) {
            val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<InboxWorker>(30, TimeUnit.MINUTES).setConstraints(online).build())
        } else work.cancelUniqueWork(WORK)
        store.edit { putBoolean(SCHEDULED, _on.value) }
    }

    /** The user has the app open, so there is nothing to tell them about these. */
    fun seen(journal: Journal, dreams: Int) {
        remember(journal.offers.mapTo(HashSet()) { it.id }, dreams)
        system.cancel(ID)
    }

    /** [dreams] is how many whole ones wait on the server. */
    fun tell(journal: Journal, dreams: Int) {
        if (!_on.value || !allowed) return
        val offers = journal.offers.mapTo(HashSet()) { it.id }
        val new = (offers - store.getStringSet(SEEN, null).orEmpty()).isNotEmpty() || dreams > store.getInt(DREAMS, 0)
        if (new) {
            system.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName("Propozycje do akceptacji").build())
            fun notice(text: String) = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notice).setContentTitle("Nowe propozycje").setContentText(text)
            val open = Intent(context, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            try {
                system.notify(ID, notice("Do akceptacji: ${proposals(offers.size + dreams)}.")
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(notice("Dotknij, aby otworzyć aplikację.").build())
                    .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                    .setAutoCancel(true).build())
            } catch (_: SecurityException) {
                // Forbidden a moment ago.
                return
            }
        }
        remember(offers, dreams)
    }

    private fun remember(offers: Set<String>, dreams: Int) {
        if (offers != store.getStringSet(SEEN, null).orEmpty() || dreams != store.getInt(DREAMS, 0)) store.edit { putStringSet(SEEN, offers); putInt(DREAMS, dreams) }
    }

    companion object {
        const val OPEN = "com.mwalczak.dreams.OPEN_INBOX"
        private const val WORK = "inbox"
        private const val CHANNEL = "inbox"
        private const val ID = 2
        private const val ON = "on"
        private const val SCHEDULED = "scheduled"
        private const val SEEN = "seen"
        private const val DREAMS = "dreams"
    }
}

class InboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as DreamsApp).checkInbox()
        return Result.success()
    }
}
