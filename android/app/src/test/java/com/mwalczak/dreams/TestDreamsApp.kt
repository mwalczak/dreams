package com.mwalczak.dreams

import android.content.Context
import androidx.room.Room
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.Everything
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.Seal
import com.mwalczak.dreams.data.Secrets
import com.mwalczak.dreams.data.conflictOf
import com.mwalczak.dreams.data.toWire
import kotlinx.coroutines.runBlocking

/** Closes nothing: a computer has no Android Keystore. The real one is tested on an emulator (EncryptedTest). */
object NoSeal : Seal {
    override fun close(plain: ByteArray) = plain
    override fun open(closed: ByteArray) = closed
}

class TestDreamsApp : DreamsApp() {
    private lateinit var db: JournalDatabase
    override val seal get() = NoSeal
    override fun open(secrets: Secrets) = Room.inMemoryDatabaseBuilder(this, JournalDatabase::class.java).build().also { db = it }

    companion object {
        private fun dao(context: Context) = (context.applicationContext as TestDreamsApp).db.journal()
        fun insert(context: Context, records: Everything) = runBlocking { dao(context).save(records) }
        fun conflict(context: Context, other: Dream) = runBlocking { dao(context).saveConflict(conflictOf(other.toWire())) }
    }
}
