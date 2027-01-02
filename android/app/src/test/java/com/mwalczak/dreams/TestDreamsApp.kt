package com.mwalczak.dreams

import android.content.Context
import androidx.room.Room
import androidx.work.Configuration
import com.mwalczak.dreams.data.Account
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.Everything
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.Seal
import com.mwalczak.dreams.data.Secrets
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.data.SyncState
import com.mwalczak.dreams.data.conflictOf
import com.mwalczak.dreams.data.toWire
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer

/** Closes nothing: a computer has no Android Keystore. The real one is tested on an emulator (EncryptedTest). */
object NoSeal : Seal {
    override fun close(plain: ByteArray) = plain
    override fun open(closed: ByteArray) = closed
}

open class TestDreamsApp : DreamsApp(), Configuration.Provider {
    // Robolectric starts the app before what sets this up on a phone.
    override val workManagerConfiguration get() = Configuration.Builder().build()
    /** In place of the real server. */
    val web by lazy { MockWebServer().apply { start() } }
    override val apiUrl get() = web.url("/").toString().trimEnd('/')
    private lateinit var db: JournalDatabase
    override val seal get() = NoSeal
    override fun open(secrets: Secrets) = Room.inMemoryDatabaseBuilder(this, JournalDatabase::class.java).build().also { db = it }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun signedIn(sync: Sync, expired: Boolean) {
            val state = Sync::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(sync) as MutableStateFlow<SyncState>
            state.value = SyncState(Account("ola", "ola@example.com").takeIf { !expired }, expired)
        }
        private fun dao(context: Context) = (context.applicationContext as TestDreamsApp).db.journal()
        fun insert(context: Context, records: Everything) = runBlocking { dao(context).save(records) }
        fun conflict(context: Context, other: Dream) = runBlocking { dao(context).saveConflict(conflictOf(other.toWire())) }
    }
}
