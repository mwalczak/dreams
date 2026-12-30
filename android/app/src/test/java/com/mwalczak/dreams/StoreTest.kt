package com.mwalczak.dreams

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mwalczak.dreams.data.DreamDraft
import com.mwalczak.dreams.data.ElementDraft
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.FeelingDraft
import com.mwalczak.dreams.data.Intensity
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Phase
import com.mwalczak.dreams.data.sampleJournal
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What is kept in the database of the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class StoreTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), JournalDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val store = JournalStore(db.journal(), emptyFlow(), scope)
    private val draft = DreamDraft(day = "2026-12-30", original = "Idę przez las.")
    private fun journal(): Journal = runBlocking { db.journal().journal() }

    @After
    fun close() { scope.cancel(); db.close() }

    @Test
    fun `the original stays when a dream is changed`() = runBlocking {
        val id = store.save(draft)
        store.save(DreamDraft.of(journal(), journal().dream(id)!!).copy(title = "Las", original = "Coś zupełnie innego", day = "2026-12-29"))
        store.addNote(NoteKind.Edited, "Szłam przez las.", dreamId = id)
        val dream = journal().dream(id)!!
        assertEquals("Idę przez las.", dream.original)
        assertEquals("Las", dream.title)
        assertEquals(LocalDate.of(2026, 12, 29), dream.day)
        assertEquals("Szłam przez las.", journal().notesOf(id, NoteKind.Edited).single().text)
    }

    @Test
    fun `two dreams of a day and a night without one are three entries`() = runBlocking {
        assertNotEquals(store.save(draft), store.save(draft.copy(original = "Drugi sen")))
        store.save(DreamDraft(kind = EntryKind.NotRemembered, day = "2026-12-30", elements = listOf(ElementDraft(ElementKind.Symbol, "las"))))
        assertEquals(3, journal().on(LocalDate.of(2026, 12, 30)).size)
        assertTrue(journal().elements.isEmpty())
    }

    @Test
    fun `the same symbol is not made twice and the removed one leaves a tombstone`() = runBlocking {
        val id = store.save(draft.copy(elements = listOf(ElementDraft(ElementKind.Symbol, "Las"))))
        store.save(draft.copy(elements = listOf(ElementDraft(ElementKind.Symbol, "las "), ElementDraft(ElementKind.Place, "las"))))
        assertEquals(2, journal().elements.size)
        store.save(DreamDraft.of(journal(), journal().dream(id)!!).copy(elements = emptyList()))
        assertTrue(journal().elementsOf(id).isEmpty())
        db.query("SELECT count(*) FROM occurrences WHERE deleted_at IS NOT NULL AND pending", null).use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
    }

    @Test
    fun `feelings keep their ids, phases and strength`() = runBlocking {
        val id = store.save(draft.copy(during = listOf(FeelingDraft("lęk")), after = listOf(FeelingDraft("lęk"), FeelingDraft("ulga"))))
        val before = journal().feelingsOf(id, Phase.During).single()
        assertNull(before.intensity)
        val now = DreamDraft.of(journal(), journal().dream(id)!!)
        store.save(now.copy(during = listOf(FeelingDraft("lęk", Intensity.Strong)), after = listOf(FeelingDraft("ulga"))))
        assertEquals(before.id to Intensity.Strong, journal().feelingsOf(id, Phase.During).single().let { it.id to it.intensity })
        assertEquals(listOf("ulga"), journal().feelingsOf(id, Phase.After).map { it.name })
    }

    @Test
    fun `a deleted dream takes all that is about it`() = runBlocking {
        val id = store.save(draft.copy(elements = listOf(ElementDraft(ElementKind.Symbol, "las")), after = listOf(FeelingDraft("spokój"))))
        val other = store.save(draft)
        store.addNote(NoteKind.Reflection, "Myśl", dreamId = id)
        store.link(id, other)
        store.link(other, id)
        assertEquals(1, journal().links.size)
        store.delete(id)
        val left = journal()
        assertEquals(listOf(other), left.dreams.map { it.id })
        assertTrue(left.notes.isEmpty() && left.feelings.isEmpty() && left.occurrences.isEmpty() && left.links.isEmpty())
        assertNotNull(left.elements.single())
    }

    @Test
    fun `invented dreams come only into a new journal`() = runBlocking {
        val id = store.save(draft)
        store.delete(id)
        store.startWith(sampleJournal(LocalDate.now()))
        assertTrue(journal().dreams.isEmpty())
    }
}
