package com.mwalczak.dreams.update

import android.content.Context
import androidx.core.content.edit
import com.mwalczak.dreams.data.wire
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

/** What one version changed, in the user's words. A higher `id` is newer. */
@Serializable
data class NewsEntry(val id: Int, private val date: String, val title: String, val items: List<String>) {
    val day: LocalDate get() = LocalDate.parse(date)

    companion object {
        /** The newest first. */
        fun parse(log: String) = wire.decodeFromString<List<NewsEntry>>(log).sortedByDescending { it.id }
    }
}

/** The log of changes from assets/changelog.json, and how much of it was shown on this phone. [build] is 0 for local builds. */
class News(context: Context, private val build: Int) {
    private val store = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val app = context.packageManager.getPackageInfo(context.packageName, 0)

    val entries: List<NewsEntry> by lazy { NewsEntry.parse(context.assets.open("changelog.json").bufferedReader().use { it.readText() }) }
    /** The newest entry of this version. */
    val known get() = entries.first().id

    /** When this version came to the phone. */
    val updatedOn: LocalDate get() = Instant.ofEpochMilli(app.lastUpdateTime).atZone(ZoneId.systemDefault()).toLocalDate()

    init {
        // Nothing is new to someone who has just installed the app. Before this log there was no trace of what was seen.
        if (!store.contains(SEEN_BUILD) && app.firstInstallTime == app.lastUpdateTime) markSeen()
    }

    /** This version came over an older one, and the user hasn't been told yet. */
    val updated get() = build > 0 && store.getInt(SEEN_BUILD, 0) < build
    /** What came with it, also when some versions were skipped. */
    fun unseen() = store.getInt(SEEN_NEWS, 1).let { seen -> entries.filter { it.id > seen } }

    fun markSeen() = store.edit { putInt(SEEN_BUILD, build); putInt(SEEN_NEWS, known) }

    private companion object {
        const val SEEN_BUILD = "seen_build"
        const val SEEN_NEWS = "seen_news"
    }
}
