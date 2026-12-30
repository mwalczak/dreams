package com.mwalczak.dreams

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwalczak.dreams.data.Everything
import com.mwalczak.dreams.data.JOURNAL_FILE
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.KeystoreSeal
import com.mwalczak.dreams.data.PLAIN_FILE
import com.mwalczak.dreams.data.Secrets
import com.mwalczak.dreams.data.openEncrypted
import com.mwalczak.dreams.data.sampleJournal
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The encryption of the journal, with the phone's own key store. In files of its own, apart from those of the app. */
@RunWith(AndroidJUnit4::class)
class EncryptedTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(app.cacheDir, "encrypted").apply { deleteRecursively(); mkdirs() }
    private val context = object : android.content.ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String) = if (name.startsWith("/")) File(name) else File(dir, name)
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("test_$name", mode)
    }
    private val secrets = Secrets(context, KeystoreSeal)
    private val file = File(dir, JOURNAL_FILE)
    private val sample = sampleJournal(LocalDate.of(2026, 12, 30))

    @Before
    fun clean() { context.getSharedPreferences("secrets", 0).edit().clear().commit() }

    private fun read() = openEncrypted(context, secrets).run { runBlocking { journal().everything() }.also { close() } }
    private fun write(all: Everything) = openEncrypted(context, secrets).run { runBlocking { journal().save(all) }; close() }
    private fun holds(text: String) = dir.listFiles()!!.any { String(it.readBytes()).contains(text) }

    @Test
    fun theSealOpensOnlyWhatItClosed() {
        val closed = KeystoreSeal.close("sen".toByteArray())
        assertArrayEquals("sen".toByteArray(), KeystoreSeal.open(closed))
        assertFalse(closed.contentEquals(KeystoreSeal.close("sen".toByteArray())))
        closed[closed.size - 1] = (closed.last() + 1).toByte()
        assertThrows(Exception::class.java) { KeystoreSeal.open(closed) }
    }

    @Test
    fun nothingCanBeReadInTheFiles() {
        write(sample)
        assertEquals(sample.dreams.toSet(), read().dreams.toSet())
        assertFalse(holds(sample.dreams.first { it.original.isNotEmpty() }.original.take(20)))
        assertFalse(holds("SQLite format 3"))
        assertThrows(Exception::class.java) { SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, { }).use { it.rawQuery("SELECT * FROM dreams", null).use { c -> c.count } } }
    }

    @Test
    fun thePlainJournalOfThePrototypeMovesIn() {
        val plain = File(dir, PLAIN_FILE)
        // Room looks for its file with the context of the app, so the whole path is given.
        Room.databaseBuilder(app, JournalDatabase::class.java, plain.path).build().run { runBlocking { journal().save(sample) }; close() }
        assertTrue(holds("SQLite format 3"))
        val moved = read()
        assertEquals(sample.all.toSet(), moved.all.toSet())
        assertFalse(plain.exists())
        assertFalse(holds("SQLite format 3"))
        assertEquals(sample.all.size, read().all.size)
    }

    @Test
    fun withoutTheKeyTheFileStaysAsItIs() {
        write(sample)
        val before = file.readBytes()
        val key = secrets["journal"]
        secrets["journal"] = null
        assertThrows(Exception::class.java) { openEncrypted(context, secrets) }
        secrets["journal"] = "x'" + "00".repeat(32) + "'"
        assertThrows(Exception::class.java) { openEncrypted(context, secrets) }
        assertArrayEquals(before, file.readBytes())
        secrets["journal"] = key
        assertEquals(sample.dreams.size, read().dreams.size)
    }
}
