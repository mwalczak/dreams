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
import android.database.sqlite.SQLiteDatabase
import com.mwalczak.dreams.data.DreamFilter
import com.mwalczak.dreams.data.DreamLink
import com.mwalczak.dreams.data.Element
import com.mwalczak.dreams.data.ElementLink
import com.mwalczak.dreams.data.Moment
import com.mwalczak.dreams.data.RitualDraft
import com.mwalczak.dreams.data.RitualStatus
import com.mwalczak.dreams.data.Insight
import com.mwalczak.dreams.data.InsightDraft
import com.mwalczak.dreams.data.SynchronicityDraft
import com.mwalczak.dreams.data.Tie
import com.mwalczak.dreams.data.Everything
import com.mwalczak.dreams.data.Feeling
import com.mwalczak.dreams.data.Note
import com.mwalczak.dreams.data.Occurrence
import com.mwalczak.dreams.data.Origin
import com.mwalczak.dreams.data.Stamp
import com.mwalczak.dreams.data.conflictOf
import com.mwalczak.dreams.data.toWire
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    private val now = Instant.parse("2026-12-30T08:00:00Z")

    @Test
    fun `proposals are apart until accepted`() = runBlocking {
        val id = store.save(draft.copy(during = listOf(FeelingDraft("lęk")), elements = listOf(ElementDraft(ElementKind.Symbol, "las"))))
        val forest = journal().elements.single()
        val river = Element("river", ElementKind.Symbol, "rzeka", Stamp(now))
        val moon = Element("moon", ElementKind.Symbol, "księżyc", Stamp(now))
        fun seen(name: String, element: Element) = Occurrence(name, id, element.id, Stamp(now), proposed = true)
        db.journal().save(Everything(
            notes = listOf(Note("note", NoteKind.Interpretation, id, origin = Origin.Agent, day = LocalDate.of(2026, 12, 30), text = "Może droga", stamp = Stamp(now), proposed = true)),
            feelings = listOf("lęk", "ulga").map { Feeling("feeling $it", id, null, Phase.During, it, stamp = Stamp(now), proposed = true) },
            elements = listOf(river, moon), occurrences = listOf(seen("forest again", forest), seen("river seen", river), seen("moon seen", moon)),
        ))
        journal().let {
            assertEquals(6, it.proposals.byDream[id])
            assertEquals(listOf("las"), it.elements.map { e -> e.name })
            assertEquals(listOf("lęk" to 1), it.emotions)
            assertTrue(it.find(DreamFilter(words = "droga"), LocalDate.of(2026, 12, 30)).isEmpty())
        }
        store.reject(setOf("moon seen"))
        store.accept(setOf("note", "feeling lęk", "feeling ulga", "forest again", "river seen"))
        journal().let {
            assertTrue(it.offers.isEmpty())
            assertEquals(listOf("las", "rzeka"), it.elementsOf(id).map { e -> e.name })
            assertEquals(listOf("las", "rzeka"), it.elements.map { e -> e.name })
            assertEquals(listOf("lęk", "ulga"), it.feelingsOf(id, Phase.During).map { f -> f.name })
            assertEquals(Origin.Agent, it.notesOf(id, NoteKind.Interpretation).single().origin)
        }
    }

    @Test
    fun `both texts stay whichever version is chosen`() = runBlocking {
        for (mine in listOf(true, false)) {
            val id = store.save(draft.copy(title = "Moja", original = "Mój tekst"))
            val other = journal().dream(id)!!.let { it.copy(title = "Tamta", original = "Tamten tekst", stamp = it.stamp.copy(revision = 7)) }
            db.journal().saveConflict(conflictOf(other.toWire()))
            assertEquals("Tamta", journal().conflicts.getValue(id).title)
            store.settle(id, mine)
            val left = journal()
            assertTrue(left.conflicts.isEmpty())
            assertEquals(if (mine) "Moja" else "Tamta", left.dream(id)!!.title)
            assertEquals("Tamten tekst", left.dream(id)!!.original)
            assertEquals("Mój tekst", left.notesOf(id, NoteKind.Edited).single().text)
            assertEquals(7L to mine, left.dream(id)!!.stamp.let { it.revision to it.pending })
        }
    }

    @Test
    fun `a proposal can be changed before it is accepted`() = runBlocking {
        val id = store.save(draft.copy(elements = listOf(ElementDraft(ElementKind.Symbol, "las"))))
        val other = store.save(draft.copy(original = "Płynę."))
        val day = LocalDate.of(2026, 12, 30)
        fun note(name: String, kind: NoteKind) = Note(name, kind, id, origin = Origin.Agent, day = day, text = name, stamp = Stamp(now), proposed = true)
        val element = Element("bor", ElementKind.Symbol, "bór", Stamp(now))
        db.journal().save(Everything(
            notes = listOf(note("one title", NoteKind.Title), note("other title", NoteKind.Title), note("thought", NoteKind.Association), note("month", NoteKind.Summary).copy(dreamId = null, day = LocalDate.of(2026, 12, 1))),
            feelings = listOf(Feeling("feeling", id, null, Phase.During, "strach", stamp = Stamp(now), proposed = true)),
            elements = listOf(element), occurrences = listOf(Occurrence("seen", id, "bor", Stamp(now), proposed = true)),
            links = listOf(DreamLink("link", id, other, Stamp(now), "Droga", proposed = true)),
        ))
        assertEquals(6, journal().proposals.byDream[id])
        assertTrue(journal().linked(id).isEmpty())
        assertEquals(1, journal().proposals.summaries.size)
        store.accept(setOf("one title", "thought", "feeling", "seen", "link", "month"), mapOf("one title" to " Ciemny\n las ", "thought" to "Mój dom", "feeling" to "Lęk", "seen" to "Las", "link" to "W obu idę"))
        journal().let {
            assertEquals("Ciemny las" to "Idę przez las.", it.dream(id)!!.run { title to original })
            assertEquals("Mój dom", it.notesOf(id, NoteKind.Association).single().text)
            assertEquals(listOf("lęk"), it.feelingsOf(id, Phase.During).map { f -> f.name })
            // The name is that of a symbol that was there, so nothing new is made.
            assertEquals(listOf("las"), it.elements.map { e -> e.name })
            assertEquals(listOf("las"), it.elementsOf(id).map { e -> e.name })
            assertEquals("W obu idę", it.linkOf(other, id)!!.why)
            assertEquals("month", it.summariesOf(java.time.YearMonth.of(2026, 12)).single().text)
            assertTrue(it.proposals.notes.isEmpty() && it.proposals.byDream.isEmpty() && it.proposals.elements.isEmpty())
        }
    }

    @Test
    fun `a ritual and a synchronicity with all that is about them`() = runBlocking {
        val dream = store.save(draft.copy(elements = listOf(ElementDraft(ElementKind.Symbol, "woda"))))
        val ritual = store.save(RitualDraft(name = " Świeca ", intention = "Spokój", status = RitualStatus.Done, performed = "2026-12-28", feelings = listOf(FeelingDraft("ulga")), elements = listOf(ElementDraft(ElementKind.Symbol, "Woda")), dreams = setOf(dream)))
        val event = store.save(SynchronicityDraft(text = "Spotkanie", foreseen = "2026-12-20", happened = "2026-12-29", elements = listOf(ElementDraft(ElementKind.Symbol, "woda")), rituals = setOf(ritual)))
        val water = journal().elements.single().id
        store.addNote(NoteKind.Meaning, "Spokój", elementId = water, day = LocalDate.of(2026, 12, 1))
        store.addNote(NoteKind.Sighting, "Fontanna", elementId = water, day = LocalDate.of(2026, 12, 31))
        store.addNote(NoteKind.Meaning, "Ruch", elementId = water, day = LocalDate.of(2027, 1, 1))
        store.addNote(NoteKind.Observation, "Lżej", aboutId = ritual)
        store.addPhoto(ritual, byteArrayOf(1, 2))
        journal().let {
            assertEquals("Świeca", it.ritual(ritual)!!.name)
            assertEquals(9L, it.synchronicity(event)!!.daysBetween)
            assertEquals(listOf(dream), it.dreamsTied(ritual).map { d -> d.id })
            assertEquals(listOf(ritual), it.ritualsTied(event).map { r -> r.id })
            assertEquals(listOf("Meant", "InRitual", "InSynchronicity", "InDream", "Awake", "Meant"), it.historyOf(water).map { m -> m.javaClass.simpleName })
            assertEquals(listOf(true, false), it.historyOf(water).filterIsInstance<Moment.Meant>().map { m -> m.first })
            assertTrue(it.reflectionsOn(LocalDate.now()).isEmpty())
            assertEquals(1, it.photosHere.size)
        }
        store.save(RitualDraft.of(journal(), journal().ritual(ritual)!!).copy(dreams = emptySet(), feelings = emptyList()))
        assertTrue(journal().dreamsTied(ritual).isEmpty() && journal().feelingsAbout(ritual).isEmpty())
        store.deleteAbout(ritual)
        journal().let {
            assertTrue(it.rituals.isEmpty() && it.photos.isEmpty() && it.photosHere.isEmpty() && it.notes.none { n -> n.aboutId != null })
            assertTrue(it.ritualsTied(event).isEmpty())
            assertEquals(listOf("woda"), it.elementsTied(event).map { e -> e.name })
        }
    }

    @Test
    fun `insights, and those that an agent proposes`() = runBlocking {
        val dream = store.save(draft)
        val own = store.save(InsightDraft(text = " Lubię ciszę. ", day = "2009-06-01", dayCertain = false, dreams = setOf(dream)))
        fun proposed(id: String) = Insight(id, "Milczę, gdy się boję.", "", LocalDate.of(1998, 5, 2), true, Origin.Agent, Stamp(Instant.EPOCH), true)
        fun thought(about: String) = Note("n-$about", NoteKind.Interpretation, origin = Origin.Agent, day = LocalDate.of(2026, 12, 30), text = "Może dawny sposób", stamp = Stamp(Instant.EPOCH), proposed = true, aboutId = about)
        db.journal().save(Everything(
            insights = listOf("a", "b", "c").map(::proposed), notes = listOf("a", "b", own).map(::thought), ties = listOf("a", "b").map { Tie("t-$it", it, dream, Stamp(Instant.EPOCH)) },
        ))
        journal().let {
            assertEquals("Lubię ciszę.", it.insights.single().text)
            assertEquals("one that waits is not shown with the dream", listOf(own), it.insightsWith(dream).map { one -> one.id })
            assertEquals(4, it.offers.size)
            assertTrue(it.proposals.byDream.isEmpty() && it.notes.isEmpty())
        }
        store.accept(setOf("a"))
        store.reject(setOf("b"))
        store.save(InsightDraft.of(journal(), journal().insight("c")!!).copy(text = "Milczałam."))
        journal().let {
            assertEquals(mapOf("a" to "Milczę, gdy się boję.", "c" to "Milczałam."), it.insights.filter { one -> one.id != own }.associate { one -> one.id to one.text })
            assertEquals(Origin.Agent, it.insight("c")!!.origin)
            assertEquals("what the agent makes of it waits for its own decision", listOf("n-a"), it.proposals.about("a").notes.map { n -> n.id })
            assertTrue(it.insight("b") == null && it.proposals.about("b").notes.isEmpty() && it.ties.none { tie -> tie.aboutId == "b" })
        }
        store.accept(setOf("n-a"))
        assertEquals(listOf("Może dawny sposób"), journal().notesAbout("a", NoteKind.Interpretation).map { it.text })
        store.deleteAbout("a")
        store.deleteAbout(own)
        assertTrue(journal().let { it.insights.single().id == "c" && it.notes.isEmpty() && it.proposals.notes.isEmpty() && it.ties.isEmpty() && it.dreams.size == 1 })
    }

    @Test
    fun `an entry of the atlas from an agent waits apart from what the user wrote`() = runBlocking {
        val dream = store.save(draft.copy(elements = listOf(ElementDraft(ElementKind.Symbol, "woda"))))
        val water = journal().elements.single().id
        val day = LocalDate.of(2026, 12, 30)
        fun entry(id: String, name: String) = Element(id, ElementKind.Motif, name, Stamp(now), proposed = true)
        fun note(id: String, element: String, kind: NoteKind) = Note(id, kind, elementId = element, origin = Origin.Agent, day = day, text = id, stamp = Stamp(now), proposed = true)
        fun link(id: String, a: String, b: String) = ElementLink(id, a, b, Stamp(now), "Obie niosą", proposed = true)
        db.journal().save(Everything(
            elements = listOf(entry("late", "spóźnianie się"), entry("lost", "zgubienie"), entry("fall", "spadanie")),
            notes = listOf(note("meaning", "late", NoteKind.Meaning), note("guess", "late", NoteKind.Interpretation), note("motto", water, NoteKind.Motto), note("lost note", "lost", NoteKind.Meaning)),
            occurrences = listOf(Occurrence("late seen", dream, "late", Stamp(now), true), Occurrence("lost seen", dream, "lost", Stamp(now), true)),
            elementLinks = listOf(link("late water", "late", water), link("water late", water, "late"), link("lost late", "lost", "late")),
        ))
        journal().let {
            assertEquals(listOf("woda"), it.elements.map { e -> e.name })
            assertEquals(setOf("late", "lost", "fall"), it.proposals.elements.mapTo(HashSet()) { e -> e.id })
            assertEquals(12, it.offers.size)
            assertTrue(it.mottosOf(water).isEmpty() && it.relatedTo(water).isEmpty())
        }
        // All about a rejected one goes with it.
        store.reject(setOf("lost"))
        assertEquals(setOf("late", "fall", "meaning", "guess", "motto", "late seen", "late water", "water late"), journal().offers.mapTo(HashSet()) { it.id })

        // Anything accepted about a new entry lets it in, and the rest still waits.
        store.accept(setOf("meaning"), mapOf("meaning" to "Nie chcę zawieść"))
        journal().let {
            assertEquals(listOf("Nie chcę zawieść"), it.meaningsOf("late").map { n -> n.text })
            assertEquals(false, it.element("late")!!.proposed)
            assertTrue(it.hypothesesOf("late").isEmpty() && it.dreamsWith("late").isEmpty())
            assertEquals(setOf("guess", "late seen", "late water", "water late"), it.proposals.ofElement("late").run { notes + occurrences + elementLinks }.mapTo(HashSet()) { o -> o.id })
        }
        store.accept(setOf("guess", "late seen", "late water", "water late", "motto"))
        journal().let {
            assertEquals(listOf("fall"), it.offers.map { o -> o.id })
            assertEquals("guess", it.hypothesesOf("late").single().text)
            assertEquals(listOf("woda"), it.relatedTo("late").map { (e) -> e.name })
            assertEquals(listOf("late"), it.relatedTo(water).map { (e) -> e.id })
            assertEquals("motto", it.mottosOf(water).single().text)
        }

        // Another name may be one that is there.
        db.journal().save(Everything(notes = listOf(note("fear", "fall", NoteKind.Association))))
        store.accept(setOf("fall"), mapOf("fall" to "Spóźnianie się"))
        journal().let {
            assertEquals(setOf("woda", "spóźnianie się"), it.elements.mapTo(HashSet()) { e -> e.name })
            assertEquals("late", it.proposals.notes.single().elementId)
        }

        // The user's own.
        val own = store.addEntry(ElementKind.Motif, " Zejście  w głąb", "Cisza ")
        assertEquals(own, store.addEntry(ElementKind.Motif, "zejście w głąb", "Spokój"))
        store.relate(water, setOf(own))
        journal().let {
            assertEquals("Zejście w głąb", it.element(own)!!.name)
            assertEquals(setOf("Cisza", "Spokój"), it.meaningsOf(own).mapTo(HashSet()) { n -> n.text })
            assertEquals(listOf(own), it.relatedTo(water).map { (e) -> e.id })
            assertEquals(listOf("InDream", "Meant"), it.historyOf(water).map { m -> m.javaClass.simpleName }.sorted())
        }
    }

    @Test
    fun `another name given in a dream takes along what waits about the element`() = runBlocking {
        val dream = store.save(draft)
        db.journal().save(Everything(
            elements = listOf(Element("e", ElementKind.Symbol, "wodę", Stamp(now))), occurrences = listOf(Occurrence("seen", dream, "e", Stamp(now), true)),
            notes = listOf(Note("n", NoteKind.Interpretation, elementId = "e", origin = Origin.Agent, day = LocalDate.of(2026, 12, 30), text = "Może cisza", stamp = Stamp(now), proposed = true)),
        ))
        store.accept(setOf("seen"), mapOf("seen" to "woda"))
        journal().let {
            assertEquals("woda", it.elementsOf(dream).single().name)
            assertEquals(it.elements.single().id, it.proposals.notes.single().elementId)
        }
    }

    @Test
    fun `a journal of an older version opens with all that was in it`() = listOf(1, 2, 3, 4).forEach { version ->
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = context.getDatabasePath("old$version.db").apply { parentFile!!.mkdirs() }
        val schema = Json.parseToJsonElement(File("schemas/com.mwalczak.dreams.data.JournalDatabase/$version.json").readText()).jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            schema.getValue("entities").jsonArray.map { it.jsonObject }.forEach { table ->
                fun run(sql: JsonObject) = old.execSQL(sql.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table.getValue("tableName").jsonPrimitive.content))
                run(table)
                table["indices"]?.jsonArray?.forEach { run(it.jsonObject) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
            old.execSQL("INSERT INTO dreams VALUES ('d', 'Dream', 'Clear', '2026-12-30', 1, 'Las', 'Idę przez las.', 1000, 1000, NULL, 0, 1)")
            old.execSQL("INSERT INTO feelings (id, dream_id, phase, name, position, created_at, changed_at, revision, pending) VALUES ('f', 'd', 'During', 'spokój', 0, 1000, 1000, 0, 1)")
            old.execSQL("INSERT INTO elements (id, kind, name, created_at, changed_at, revision, pending) VALUES ('e', 'Symbol', 'las', 1000, 1000, 0, 1)")
            if (version >= 2) old.execSQL("INSERT INTO sync VALUES (0, 'ola', 42)")
            old.version = version
        }
        val now = Room.databaseBuilder(context, JournalDatabase::class.java, "old$version.db").build()
        val journal = runBlocking { now.journal().journal() }
        // What the server kept back from the older app is asked for again.
        assertEquals(if (version >= 2) 0L else null, runBlocking { now.journal().syncPoint() }?.cursor)
        now.close()
        assertEquals("Idę przez las.", journal.dream("d")!!.original)
        assertEquals("spokój", journal.feelingsOf("d", Phase.During).single().name)
        assertTrue(journal.proposals.byDream.isEmpty())
        assertEquals("las" to false, journal.element("e")!!.run { name to proposed })
    }
}
