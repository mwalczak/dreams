package com.mwalczak.dreams.data

import android.content.Context
import androidx.room.Room
import java.io.File
import java.security.SecureRandom
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

const val JOURNAL_FILE = "atlas.db"
/** Where the first prototype kept the journal, in plain form. */
const val PLAIN_FILE = "journal.db"
private const val KEY = "journal"

/** Leaves the file as it is; the usual handler deletes one that it can't read. */
private val KEEP = DatabaseErrorHandler { _, e -> throw e }

/**
 * Opens the journal, encrypted with a random key that [secrets] keep. Throws when it can't be read and never replaces or
 * deletes it then: what was written may still be saved.
 */
fun openEncrypted(context: Context, secrets: Secrets): JournalDatabase {
    System.loadLibrary("sqlcipher")
    val file = context.getDatabasePath(JOURNAL_FILE).apply { parentFile?.mkdirs() }
    check(KEY in secrets || !file.exists()) { "the key of the journal is missing" }
    // Raw key: it is random already, so deriving another one from it would only take time.
    val key = secrets[KEY] ?: ("x'" + ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) } + "'").also { secrets[KEY] = it }
    encryptOld(context.getDatabasePath(PLAIN_FILE), file, key)
    if (file.exists()) SQLiteDatabase.openDatabase(file.path, key, null, SQLiteDatabase.OPEN_READWRITE, KEEP, null).use { db ->
        db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() }
    }
    return Room.databaseBuilder(context, JournalDatabase::class.java, JOURNAL_FILE).openHelperFactory(SupportOpenHelperFactory(key.toByteArray())).build()
        .apply { openHelper.writableDatabase }
}

/** Moves the plain journal into the encrypted one. The plain file goes only when the new one is whole and in its place. */
private fun encryptOld(plain: File, encrypted: File, key: String) {
    if (!plain.exists()) return
    if (!encrypted.exists()) {
        val part = File(encrypted.path + ".part")
        SQLiteDatabase.deleteDatabase(part)
        // The flag is for the file attached below, which is a new one.
        SQLiteDatabase.openDatabase(plain.path, "", null, SQLiteDatabase.CREATE_IF_NECESSARY, KEEP, null).use { db ->
            db.execSQL("ATTACH DATABASE ? AS encrypted KEY ?", arrayOf<Any>(part.path, key))
            db.rawQuery("SELECT sqlcipher_export('encrypted')", null).use { it.moveToFirst() }
            // Room looks at it to know what to migrate; the export leaves it out.
            db.execSQL("PRAGMA encrypted.user_version = ${db.version}")
            db.execSQL("DETACH DATABASE encrypted")
        }
        check(part.renameTo(encrypted)) { "the encrypted journal could not be put in its place" }
    }
    SQLiteDatabase.deleteDatabase(plain)
}
