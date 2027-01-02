package com.mwalczak.dreams

import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.DreamFilter
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Journal
import com.mwalczak.dreams.data.MonthNumbers
import com.mwalczak.dreams.data.Note
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Period
import com.mwalczak.dreams.data.Proposals
import com.mwalczak.dreams.data.Stamp
import com.mwalczak.dreams.data.newId
import com.mwalczak.dreams.data.sampleJournal
import com.mwalczak.dreams.data.weeksOf
import com.mwalczak.dreams.ui.DarkColors
import com.mwalczak.dreams.ui.LightColors
import com.mwalczak.dreams.ui.dreams
import com.mwalczak.dreams.ui.nameOf
import com.mwalczak.dreams.ui.readable
import androidx.compose.ui.graphics.luminance
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is worked out from the journal, without Android. */
class JournalTest {
    private val today = LocalDate.of(2026, 12, 30)
    private val journal = sampleJournal(today).journal()
    private fun titles(filter: DreamFilter) = journal.find(filter, today).map { it.title }

    @Test
    fun `finds words anywhere, without Polish marks and in any order`() {
        assertEquals(listOf("Biblioteka pod jeziorem"), titles(DreamFilter("KSIAZKE jezioro".replace("jezioro", "jeziora"))))
        // Only in an association.
        assertEquals(listOf("Biblioteka pod jeziorem"), titles(DreamFilter("zeszytem")))
        assertEquals(emptyList<String>(), titles(DreamFilter("nosorożec")))
    }

    @Test
    fun `the last edited version is read first, and the original stays`() {
        val dream = Dream("d", EntryKind.Dream, null, today, title = null, original = "ide przez las", stamp = Stamp(Instant.EPOCH))
        fun edited(text: String, second: Long) = Note(newId(), NoteKind.Edited, "d", day = today, text = text, stamp = Stamp(Instant.ofEpochSecond(second)))
        val plain = Journal(dreams = listOf(dream))
        assertEquals("ide przez las", plain.textOf(dream))
        val corrected = plain.copy(notes = listOf(edited("Szłam przez las.", 2), edited("Idę przez las.", 1)))
        assertEquals("Szłam przez las.", corrected.textOf(dream))
        assertEquals("Szłam przez las.", corrected.nameOf(dream))
        assertEquals("ide przez las", corrected.dream("d")!!.original)
        // One that only waits for a decision is not shown as the dream.
        assertEquals("ide przez las", plain.copy(proposals = Proposals(notes = listOf(edited("Inaczej.", 3).copy(proposed = true)))).textOf(dream))
    }

    @Test
    fun `all filters have to be met`() {
        val water = journal.elements.first { it.name == "woda" }.id
        assertEquals(3, titles(DreamFilter(elements = setOf(water))).size)
        assertEquals(listOf("Most bez poręczy"), titles(DreamFilter(elements = setOf(water), emotions = setOf("lęk"))))
        assertEquals(2, titles(DreamFilter(elements = setOf(water), emotions = setOf("spokój"))).size)
        assertEquals(2, journal.find(DreamFilter(kind = EntryKind.NotRemembered), today).size)
        assertTrue(journal.find(DreamFilter(period = Period.Week), today).all { it.day >= today.minusDays(6) })
    }

    @Test
    fun `dreams of one day are all there, the last written first`() {
        assertEquals(listOf("Spóźniony pociąg", "Dom z dodatkowym pokojem"), journal.on(today.minusDays(8)).map { it.title })
    }

    @Test
    fun `alike dreams say what they share and leave out linked ones`() {
        val library = journal.dreams.first { it.title == "Biblioteka pod jeziorem" }
        assertEquals(listOf("Most bez poręczy"), journal.linked(library.id).map { it.title })
        assertEquals(mapOf("Dom z dodatkowym pokojem" to listOf("woda"), "List" to listOf("książka")), journal.alike(library.id).associate { (dream, shared) -> dream.title to shared.map { it.name } })
    }

    @Test
    fun `the atlas counts dreams`() {
        assertEquals("woda" to 3, journal.atlas(ElementKind.Symbol).first().let { it.first.name to it.second })
        assertEquals("Coraz częściej cisza i miejsce, do którego można zejść.", journal.meaningsOf(journal.elements.first { it.name == "woda" }.id).first().text)
    }

    @Test
    fun `weeks start on Monday`() {
        val weeks = weeksOf(YearMonth.of(2026, 12))
        assertEquals(listOf(null, 1, 2, 3, 4, 5, 6), weeks.first().map { it?.dayOfMonth })
        assertEquals(listOf(28, 29, 30, 31, null, null, null), weeks.last().map { it?.dayOfMonth })
    }

    @Test
    fun `numbers are said in Polish`() = assertEquals(listOf("0 snów", "1 sen", "2 sny", "5 snów", "12 snów", "22 sny"), listOf(0, 1, 2, 5, 12, 22).map(::dreams))

    @Test
    fun `letters can be read in both looks`() {
        for ((name, colors) in listOf("light" to LightColors, "dark" to DarkColors)) colors.readable().forEachIndexed { i, (letters, ground) ->
            val (light, dark) = listOf(letters.luminance(), ground.luminance()).sortedDescending()
            val contrast = (light + .05f) / (dark + .05f)
            // WCAG AA for ordinary text.
            assertTrue("$name $i: $contrast", contrast >= 4.5f)
        }
    }

    @Test
    fun `a month in numbers counts nights, not entries`() {
        val first = LocalDate.of(2026, 12, 1)
        fun entry(day: Long, kind: EntryKind) = Dream(newId(), kind, null, first.plusDays(day), title = null, original = "", stamp = Stamp(Instant.EPOCH))
        val all = listOf(entry(0, EntryKind.Dream), entry(0, EntryKind.Dream), entry(0, EntryKind.NotRemembered), entry(3, EntryKind.Dream), entry(5, EntryKind.NotRemembered), entry(31, EntryKind.Dream))
        assertEquals(MonthNumbers(dreams = 3, nights = 2, forgotten = 1), MonthNumbers.of(YearMonth.of(2026, 12), all))
    }
}
