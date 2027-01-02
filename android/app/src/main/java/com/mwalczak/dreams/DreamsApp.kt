package com.mwalczak.dreams

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.mwalczak.dreams.data.Api
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.KeystoreSeal
import com.mwalczak.dreams.data.Seal
import com.mwalczak.dreams.data.Secrets
import com.mwalczak.dreams.data.Settings
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.data.openEncrypted
import com.mwalczak.dreams.data.sampleJournal
import com.mwalczak.dreams.inbox.InboxNotice
import com.mwalczak.dreams.update.News
import com.mwalczak.dreams.update.Releases
import com.mwalczak.dreams.update.UpdateNotice
import com.mwalczak.dreams.update.Updater
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface Opened {
    data object NotYet : Opened
    class Ready(val store: JournalStore, val sync: Sync) : Opened
    /** The encrypted file is there and can't be read. */
    data object Failed : Opened
}

/** Holds what lives as long as the app. */
open class DreamsApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var settings: Settings private set
    lateinit var news: News private set
    lateinit var updater: Updater private set
    lateinit var updateNotice: UpdateNotice private set
    lateinit var inboxNotice: InboxNotice private set
    private val _opened = MutableStateFlow<Opened>(Opened.NotYet)
    val opened: StateFlow<Opened> = _opened

    // Tests on a computer have neither a secure key store nor the library that encrypts.
    protected open val apiUrl: String get() = BuildConfig.API_URL
    protected open val build: Int get() = BuildConfig.BUILD
    protected open val latestReleaseUrl: String get() = Releases.LATEST
    protected open fun newsUrl(build: Int): String = Releases.newsOf(build)
    protected open val seal: Seal get() = KeystoreSeal
    protected open fun open(secrets: Secrets): JournalDatabase = openEncrypted(this, secrets)

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        news = News(this, build)
        updater = Updater(this, scope, build, news, latestReleaseUrl, ::newsUrl)
        updateNotice = UpdateNotice(this, updater)
        scope.launch { updateNotice.start() }
        inboxNotice = InboxNotice(this)
        scope.launch { inboxNotice.start() }
        scope.launch(Dispatchers.IO) {
            _opened.value = try {
                val secrets = Secrets(this@DreamsApp, seal)
                val db = open(secrets)
                val store = JournalStore(db.journal(), db.changes(), scope)
                Opened.Ready(store, Sync(db, store, Api(apiUrl), secrets, scope).also { it.start(db.changes()); whenOnline(it::now) })
            } catch (e: Exception) {
                fail(e)
            } catch (e: LinkageError) {
                fail(e)
            }
        }
    }

    /** Fills an empty journal with invented dreams and opens it without signing in. */
    fun tryOut(store: JournalStore) {
        if (!BuildConfig.DEBUG) return
        scope.launch {
            store.startWith(sampleJournal(LocalDate.now()))
            settings.tryOut(true)
        }
    }

    /** Looks for new proposals while the app is closed. */
    suspend fun checkInbox() {
        val ready = opened.first { it != Opened.NotYet } as? Opened.Ready ?: return
        ready.sync.run()
        val state = ready.sync.state.value
        if (state.account != null) inboxNotice.tell(ready.store.read(), state.proposed)
    }

    private fun fail(e: Throwable): Opened {
        // Only what kind of problem it is: a message of the database could quote its content.
        Log.e("Dreams", "The journal could not be opened: ${e.javaClass.name}")
        return Opened.Failed
    }

    private fun whenOnline(action: () -> Unit) {
        getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = action()
        })
    }
}
