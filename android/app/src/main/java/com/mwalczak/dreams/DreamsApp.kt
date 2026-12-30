package com.mwalczak.dreams

import android.app.Application
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Settings
import com.mwalczak.dreams.data.sampleJournal
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Holds what lives as long as the app. */
class DreamsApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var store: JournalStore private set
    lateinit var settings: Settings private set

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        val db = JournalDatabase.open(this)
        val tables = arrayOf("dreams", "notes", "feelings", "check_ins", "elements", "occurrences", "links")
        store = JournalStore(db.journal(), db.invalidationTracker.createFlow(*tables), scope)
        // The prototype starts with invented dreams; this line goes when real ones may be written.
        scope.launch { store.startWith(sampleJournal(LocalDate.now())) }
    }
}
