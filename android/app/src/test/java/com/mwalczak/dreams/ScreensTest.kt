package com.mwalczak.dreams

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.view.drawToBitmap
import com.mwalczak.dreams.data.Dream
import com.mwalczak.dreams.data.DreamLink
import com.mwalczak.dreams.data.Element
import com.mwalczak.dreams.data.ElementLink
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.Everything
import com.mwalczak.dreams.data.Insight
import com.mwalczak.dreams.data.Note
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Occurrence
import com.mwalczak.dreams.data.Origin
import com.mwalczak.dreams.data.Stamp
import com.mwalczak.dreams.data.Tie
import com.mwalczak.dreams.data.newId
import com.mwalczak.dreams.ui.name
import com.mwalczak.dreams.ui.named
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val PHONE = "pl-w400dp-h860dp-xhdpi"

/** Goes through the app as its user does, and leaves pictures in build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = PHONE, application = TestDreamsApp::class)
class ScreensTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()
    private val store get() = ((screen.activity.application as DreamsApp).opened.value as Opened.Ready).store

    @Before
    fun enter() {
        await("Zaloguj się przez Google")
        screen.onNodeWithText("Zapisz sen").assertDoesNotExist()
        picture("0-logowanie")
        touch("Zobacz na wymyślonych snach")
        await("Zapisz sen")
    }

    private fun await(text: String) = screen.waitUntil(10_000) { screen.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun tab(name: String) = screen.onAllNodes(hasText(name) and hasClickAction()).onLast().performClick()
    private fun touch(text: String) = screen.onNode(hasText(text) and hasClickAction()).performClick()

    private fun picture(name: String, sheet: String? = null) {
        screen.waitForIdle()
        val shot = if (sheet == null) screen.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        // A sheet is a window of its own.
        else (screen.onNode(isRoot() and hasAnyDescendant(hasText(sheet))).fetchSemanticsNode().root as ViewRootForTest).view.rootView.drawToBitmap()
        File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tour(suffix: String) {
        await("Biblioteka pod jeziorem")
        picture("1-dzis$suffix")
        tab("Dziennik")
        await("Szukaj we wpisach")
        picture("2-dziennik$suffix")
        touch("Kalendarz")
        picture("3-kalendarz$suffix")
        tab("Atlas")
        await("To, co powraca")
        picture("4-atlas$suffix")
        tab("Ja")
        await("Portret duszy")
        picture("5-ja$suffix")
    }

    @Test
    fun `the four tabs`() = tour("")

    @Test
    @Config(qualifiers = "pl-w400dp-h860dp-night-xhdpi")
    fun `the four tabs at night`() = tour("-noc")

    @Test
    @Config(qualifiers = "pl-w340dp-h700dp-xhdpi", fontScale = 1.6f)
    fun `the four tabs in large letters on a small phone`() = tour("-duze")

    @Test
    fun `a dream needs only its text`() {
        await("Zapisz sen")
        touch("Zapisz sen")
        await("Co Ci się śniło?")
        screen.onNodeWithText("Zapisz").assertIsNotEnabled()
        screen.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Lecę nisko nad polem rzepaku i słyszę własny oddech.")
        screen.onNodeWithText("Zapisz").assertIsEnabled()
        picture("6-nowy-sen")
        touch("Zapisz")
        await("Oryginalny zapis")
        screen.onNodeWithText("Lecę nisko nad polem rzepaku i słyszę własny oddech.").assertIsDisplayed()
        screen.onNodeWithText("Sen bez tytułu").assertIsDisplayed()
    }

    @Test
    fun `the next dream can follow at once, and a night without one is an entry`() {
        await("Zapisz sen")
        val before = store.journal.value!!.dreams.size
        touch("Zapisz sen")
        await("Co Ci się śniło?")
        screen.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Pierwszy")
        touch("Zapisz i dodaj następny sen")
        await("Następny sen")
        screen.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Drugi")
        touch("Zapisz")
        await("Oryginalny zapis")
        screen.onNodeWithContentDescription("Wróć").performClick()
        await("Nie pamiętam snu")
        touch("Nie pamiętam snu")
        await("To też jest wpis")
        touch("Zapisz")
        await("Tej nocy sen się nie zachował.")
        assertEquals(before + 3, store.journal.value!!.dreams.size)
    }

    @Test
    fun `details of a dream`() {
        await("Biblioteka pod jeziorem")
        touch("Zapisz sen")
        await("Dodaj szczegóły")
        touch("Dodaj szczegóły (można później)")
        screen.onNodeWithText("Symbole, postacie i miejsca").performScrollTo()
        picture("7-szczegoly-formularza")
        screen.onNodeWithContentDescription("Zamknij").performClick()
        await("Biblioteka pod jeziorem")
        screen.onNodeWithText("Biblioteka pod jeziorem").performScrollTo().performClick()
        await("Pokaż oryginał")
        val dream = store.journal.value!!.dreams.single { it.title == "Biblioteka pod jeziorem" }
        screen.onNodeWithText(store.journal.value!!.textOf(dream)).assertIsDisplayed()
        screen.onNodeWithText(dream.original).assertDoesNotExist()
        picture("8-sen")
        touch("Pokaż oryginał")
        screen.onNodeWithText(dream.original).assertExists()
        touch("Ukryj oryginał")
        screen.onNodeWithText(dream.original).assertDoesNotExist()
        screen.onNodeWithText("Osobiste skojarzenia").performScrollTo()
        picture("9-sen-dalej")
        screen.onNodeWithText("wspólne: woda").performScrollTo()
        picture("10-sen-powiazania")
        screen.onNodeWithText("woda").performScrollTo().performClick()
        await("Znaczenie dla mnie")
        picture("11-symbol")
    }

    @Test
    fun `a dream half written is not lost by mistake`() {
        await("Zapisz sen")
        touch("Zapisz sen")
        await("Co Ci się śniło?")
        screen.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Szkic")
        screen.onNodeWithContentDescription("Zamknij").performClick()
        await("Odrzucić niezapisane zmiany?")
        touch("Pisz dalej")
        screen.onNodeWithText("Szkic").assertIsDisplayed()
        screen.activityRule.scenario.recreate()
        await("Szkic")
    }

    @Test
    fun `mood and reflection of the day`() {
        await("Zapisz samopoczucie")
        screen.onNodeWithText("Zapisz samopoczucie").performScrollTo().performClick()
        await("Spokojnie")
        touch("Spokojnie")
        touch("ulga")
        picture("12-samopoczucie", "Emocje")
        screen.onNodeWithText("Zapisz").performScrollTo().performClick()
        await("Zapisz ponownie")
        screen.onNodeWithText("Napisz refleksję").performScrollTo().performClick()
        await("Pisz swobodnie")
        screen.onAllNodes(hasSetTextAction()).onLast().performTextInput("Dziś spokojniej.")
        screen.onNodeWithText("Zapisz").performClick()
        await("Dziś spokojniej.")
    }

    @Test
    fun `searching and filtering`() {
        await("Zapisz sen")
        tab("Dziennik")
        await("Szukaj we wpisach")
        screen.onNode(hasSetTextAction()).performTextInput("siostra")
        await("Most bez poręczy")
        screen.onNodeWithText("Biblioteka pod jeziorem").assertDoesNotExist()
        screen.onNodeWithContentDescription("Wyczyść").performClick()
        screen.onNodeWithContentDescription("Filtry").performClick()
        await("Rodzaj wpisu")
        touch("Nie pamiętam")
        picture("13-filtry", "Rodzaj wpisu")
        screen.onNodeWithText("Pokaż wpisy").performScrollTo().performClick()
        await("Nie pamiętam snu")
        screen.onNodeWithText("Biblioteka pod jeziorem").assertDoesNotExist()
    }

    @Test
    fun `the way to connect a chat is there with its address`() {
        await("Zapisz sen")
        tab("Ja")
        screen.onNodeWithText("Ustawienia").performScrollTo().performClick()
        await("Konto i synchronizacja")
        picture("14-ustawienia")
        screen.onNodeWithText("Jak połączyć czat").performScrollTo().performClick()
        await("Adres serwera MCP")
        screen.onNodeWithText("Połączone czaty").assertDoesNotExist()
        screen.onNodeWithText("Kopiuj adres").performScrollTo().performClick()
        val copied = screen.activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
        assertEquals("${BuildConfig.API_URL}/mcp", copied)
        picture("15-czaty")
        screen.onNodeWithText("Na początek").performScrollTo()
        picture("15-czaty-dalej")
    }

    @Test
    fun `an agent's proposal joins the dream only when accepted`() {
        await("Biblioteka pod jeziorem")
        val dream = store.journal.value!!.dreams.first { it.title == "Biblioteka pod jeziorem" }
        val element = Element(newId(), ElementKind.Symbol, "zegar", Stamp(Instant.now()))
        TestDreamsApp.insert(screen.activity, Everything(
            dreams = emptyList(), elements = listOf(element),
            notes = listOf(Note(newId(), NoteKind.Interpretation, dream.id, origin = Origin.Agent, day = dream.day, text = "Może chodzi o ciszę.", proposed = true, stamp = Stamp(Instant.now()))),
            occurrences = listOf(Occurrence(newId(), dream.id, element.id, Stamp(Instant.now()), proposed = true)),
        ))
        await("Do akceptacji: 2 propozycje")
        picture("16-dzis-propozycje")
        screen.onNodeWithText("Biblioteka pod jeziorem").performScrollTo().performClick()
        await("Propozycje agenta AI")
        picture("17-propozycje")
        screen.onNodeWithContentDescription("Akceptuj: Nowa interpretacja, Może chodzi o ciszę.").performScrollTo().performClick()
        screen.waitUntil(10_000) { store.journal.value!!.notesOf(dream.id, NoteKind.Interpretation).any { it.origin == Origin.Agent } }
        screen.onNodeWithContentDescription("Odrzuć: Symbol, zegar").performScrollTo().performClick()
        screen.waitUntil(10_000) { store.journal.value!!.offers.isEmpty() }
        assertEquals(0, store.journal.value!!.elements.count { it.name == "zegar" })
    }

    @Test
    fun `new dreams from an agent wait on a list of their own`() {
        await("Biblioteka pod jeziorem")
        val app = screen.activity.application as TestDreamsApp
        val own = store.journal.value!!.dreams.first { it.title == "Biblioteka pod jeziorem" }
        val server = FakeServer()
        server.proposed += proposedDream("p1", "Sad z latarniami", "Idę nocą przez stary sad. Na każdym drzewie wisi latarnia zamiast owoców, a trawa świeci pod stopami.")
        server.proposed += proposedDream("p2", "Pociąg bez okien", "Jadę pociągiem bez okien.")
        server.proposed += proposedDream("p3", "Biblioteka", "Znów biblioteka pod wodą.", """[{"place":"journal","id":"${own.id}","external_id":null,"day":"${own.day}","title":"${own.title}","reason":"similar_text"}]""")
        app.web.dispatcher = server
        val sync = (app.opened.value as Opened.Ready).sync
        runBlocking { sync.signIn("google") }
        val before = store.journal.value!!.dreams.size
        await("Nowe sny: 3")
        picture("19-nowe-sny-dzis")
        touch("Przejrzyj propozycje")
        await("Sad z latarniami")
        picture("20-nowe-sny")
        screen.onAllNodesWithText("Pokaż całość i dodatki (4)").onFirst().performClick()
        await("Odznacz to, czego nie chcesz")
        screen.onNodeWithText("Droga przez zmianę.").performClick()
        screen.onNodeWithContentDescription("Edytuj: Cień").performScrollTo().performClick()
        await("Gotowe")
        screen.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Wędrowiec")
        touch("Gotowe")
        await("Wędrowiec")
        picture("21-nowy-sen-calosc")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Akceptuj: Sad z latarniami"))
        screen.onNodeWithContentDescription("Akceptuj: Sad z latarniami").performClick()
        await("Zaakceptowano: 1 propozycja.")
        assertEquals(setOf(1), server.decisions.single().accept.single().without.notes)
        assertEquals(mapOf(0 to "Wędrowiec"), server.decisions.single().accept.single().edited.elements)
        screen.waitUntil(10_000) { store.journal.value!!.dreams.size == before + 1 }

        // All at once can leave those that look the same.
        screen.waitUntil(10_000) { screen.onAllNodes(hasText("Zaznacz wszystkie widoczne (2)")).fetchSemanticsNodes().isNotEmpty() }
        touch("Zaznacz wszystkie widoczne (2)")
        screen.waitUntil(10_000) { screen.onAllNodes(hasText("Akceptuj (2)") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        touch("Akceptuj (2)")
        await("Niektóre sny mogą się powtarzać")
        touch("Akceptuj bez nich (1)")
        screen.waitUntil(10_000) { server.proposed.keys == setOf("p3") }
        await("Może to ten sam wpis: Biblioteka pod jeziorem")
        picture("22-mozliwe-powtorzenie")
        screen.waitUntil(10_000) { screen.onAllNodes(hasContentDescription("Odrzuć: Biblioteka") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        screen.onNodeWithContentDescription("Odrzuć: Biblioteka").performClick()
        touch("Odrzuć wpis")
        await("Nic nie czeka na Twoją decyzję.")
        assertEquals(listOf("p3"), server.decisions.last().reject)
    }

    @Test
    fun `a proposal can be changed, and a month summed up`() {
        await("Biblioteka pod jeziorem")
        val (dream, other) = store.journal.value!!.dreams.filter { it.title != null }.sortedByDescending { it.day }
        val month = java.time.YearMonth.from(dream.day)
        fun note(kind: NoteKind, text: String, origin: Origin = Origin.Agent) = Note(newId(), kind, dream.id, origin = origin, day = dream.day, text = text, proposed = true, stamp = Stamp(Instant.now()))
        TestDreamsApp.insert(screen.activity, Everything(
            notes = listOf(note(NoteKind.Title, "Księga"), note(NoteKind.Interpretation, "Droga w głąb", Origin.Archive), note(NoteKind.Association, "Zapach starych książek"), note(NoteKind.Summary, "Dużo wody.").copy(dreamId = null, day = month.atDay(1))),
            links = listOf(DreamLink(newId(), dream.id, other.id, Stamp(Instant.now()), "W obu coś się otwiera.", proposed = true)),
        ))
        await("Podsumowania miesięczne: 1")
        touch("Przejrzyj propozycje")
        await("Podsumowania miesięczne (1)")
        touch("Podsumowania miesięczne (1)")
        screen.onNodeWithText("Miesiąc: ${month.named()}").performClick()
        await("Propozycje agenta AI")
        picture("27-podsumowanie-miesiaca")
        screen.onNodeWithContentDescription("Akceptuj: Podsumowanie miesiąca, Dużo wody.").performScrollTo().performClick()
        screen.waitUntil(10_000) { store.journal.value!!.summariesOf(month).size == 1 }
        screen.onNodeWithContentDescription("Wróć").performClick()

        // The filter stayed, and nothing is left under it.
        await("Podsumowania miesięczne (0)")
        touch("Wszystkie (4)")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Księga"))
        picture("26-do-akceptacji")
        screen.onAllNodes(hasText("Sen: Biblioteka pod jeziorem", substring = true)).onFirst().performClick()
        await("Interpretacja archiwalna")
        picture("28-propozycje")
        screen.onNodeWithContentDescription("Edytuj: Tytuł, Księga").performScrollTo().performClick()
        await("Zapisz i akceptuj")
        screen.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Pusta księga")
        touch("Zapisz i akceptuj")
        screen.waitUntil(10_000) { store.journal.value!!.dream(dream.id)!!.title == "Pusta księga" }
        assertEquals(dream.original, store.journal.value!!.dream(dream.id)!!.original)
        screen.onNode(hasContentDescription("Akceptuj: Powiązanie ze snem", substring = true)).performScrollTo().performClick()
        await("W obu coś się otwiera.")
    }

    @Test
    fun `chosen proposals are decided together, and the list stays as it was`() {
        await("Biblioteka pod jeziorem")
        val dreams = store.journal.value!!.dreams.filter { it.title != null }.sortedByDescending { it.day }
        fun note(i: Int, kind: NoteKind, text: String) = Note("n$i", kind, dreams[i % 3].id, origin = Origin.Agent, day = LocalDate.now(), text = text, proposed = true, stamp = Stamp(Instant.now().minusSeconds(i.toLong())))
        TestDreamsApp.insert(screen.activity, Everything(
            notes = (1..12).map { note(it, NoteKind.Interpretation, "Zmyślona hipoteza $it") } + note(20, NoteKind.Association, "Zmyślone skojarzenie") + note(21, NoteKind.Edited, "Długi zmyślony tekst. ".repeat(40)),
        ))
        await("Do akceptacji: 14 propozycji")
        picture("45-karta-i-licznik")
        touch("Przejrzyj propozycje")
        await("Interpretacje (12)")
        picture("46-do-akceptacji")
        touch("Interpretacje (12)")
        screen.onNodeWithText("Zmyślone skojarzenie").assertDoesNotExist()
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Akceptuj: Nowa interpretacja, Zmyślona hipoteza 9"))
        screen.onNodeWithContentDescription("Zaznacz: Nowa interpretacja, Zmyślona hipoteza 9").performClick()
        await("Akceptuj (1)")

        // To the dream and back: the same filter, place and choice.
        screen.onAllNodes(hasText("Sen: ", substring = true) and hasClickAction()).onLast().performScrollTo().performClick()
        await("Propozycje agenta AI")
        screen.onNodeWithContentDescription("Wróć").performClick()
        await("Akceptuj (1)")
        screen.onNodeWithText("Zmyślona hipoteza 9").assertIsDisplayed()
        picture("47-zaznaczone")
        touch("Akceptuj (1)")
        screen.waitUntil(10_000) { store.journal.value!!.notes.any { it.id == "n9" } }

        // What the filter hides isn't rejected with the rest.
        screen.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
        await("Zaakceptowano: 1 propozycja.")
        touch("Zaznacz wszystkie widoczne (11)")
        touch("Odrzuć (11)")
        await("Odrzucić 11 propozycji?")
        picture("48-odrzucanie", "Odrzuć zaznaczone")
        touch("Wróć")
        assertEquals(13, store.journal.value!!.offers.size)
        touch("Odrzuć (11)")
        touch("Odrzuć zaznaczone")
        screen.waitUntil(10_000) { store.journal.value!!.offers.size == 2 }
        touch("Wszystkie (2)")
        await("Zmyślone skojarzenie")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Pokaż całość"))
    }

    @Test
    fun `new proposals are told about only when asked for, and a locked screen shows nothing of them`() {
        val app = screen.activity.application as DreamsApp
        val system = app.getSystemService(android.app.NotificationManager::class.java)
        val notice = app.inboxNotice
        fun journal(vararg ids: String) = com.mwalczak.dreams.data.Journal(proposals = com.mwalczak.dreams.data.Proposals(notes = ids.map { Note(it, NoteKind.Interpretation, "d", day = LocalDate.now(), text = "Zmyślona tajemnica", stamp = Stamp(Instant.now()), proposed = true) }))
        notice.tell(journal("a"), 0)
        assertEquals(0, system.activeNotifications.size)

        tab("Ja")
        screen.onNodeWithText("Ustawienia").performScrollTo().performClick()
        screen.onNodeWithText("Powiadamiaj o nowych propozycjach").performScrollTo().performClick()
        picture("49-powiadomienia")
        assertTrue(notice.on.value)
        org.robolectric.Shadows.shadowOf(system).setNotificationsEnabled(true)
        notice.tell(journal("a"), 1)
        val told = system.activeNotifications.single().notification
        fun words(one: android.app.Notification) = one.extras.getCharSequence("android.title").toString() + one.extras.getCharSequence("android.text")
        assertEquals("Nowe propozycjeDo akceptacji: 2 propozycje.", words(told))
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, told.visibility)
        assertEquals("Nowe propozycjeDotknij, aby otworzyć aplikację.", words(told.publicVersion))

        // Not again about the same ones, nor about those seen in the app.
        system.cancelAll()
        notice.tell(journal("a"), 1)
        notice.seen(journal("a", "b"), 1)
        notice.tell(journal("b"), 1)
        assertEquals(0, system.activeNotifications.size)
        notice.tell(journal("b"), 2)
        assertEquals(1, system.activeNotifications.size)
        notice.turn(false)
        assertEquals(0, system.activeNotifications.size)

        // Touching it leads to the list.
        screen.activity.runOnUiThread { MainActivity::class.java.getDeclaredMethod("onNewIntent", android.content.Intent::class.java).apply { isAccessible = true }.invoke(screen.activity, android.content.Intent(com.mwalczak.dreams.inbox.InboxNotice.OPEN)) }
        await("Nic nie czeka na Twoją decyzję.")
    }

    @Test
    fun `a ritual is planned, done and seen in the history of a symbol`() {
        await("Zapisz sen")
        tab("Ja")
        screen.onNodeWithText("Intencje i rytuały").performScrollTo().performClick()
        await("Zaplanowane")
        picture("29-rytualy")
        touch("Nowy rytuał")
        await("Intencja")
        screen.onNodeWithText("Zapisz").assertIsNotEnabled()
        screen.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Kąpiel w ciszy")
        touch("Wybierz sny")
        await("Gotowe")
        screen.onAllNodes(hasText("Biblioteka pod jeziorem") and hasClickAction()).onLast().performClick()
        touch("Gotowe")
        screen.onNode(hasText("woda") and hasClickAction()).performScrollTo().performClick()
        screen.onNodeWithText("Powiązane sny").performScrollTo()
        picture("30-rytual-formularz")
        touch("Zapisz")
        await("Oznacz jako wykonany dziś")
        touch("Oznacz jako wykonany dziś")
        await("Wykonanie: ")
        screen.onNodeWithContentDescription("Dodaj: późniejsze obserwacje").performScrollTo().performClick()
        await("Co widać po czasie?")
        screen.onAllNodes(hasSetTextAction()).onLast().performTextInput("Lżejszy poranek")
        screen.onAllNodesWithText("Zapisz").onLast().performClick()
        await("Lżejszy poranek")
        val ritual = store.journal.value!!.rituals.single { it.name == "Kąpiel w ciszy" }
        runBlocking { store.addPhoto(ritual.id, jpeg()) }
        screen.waitUntil(10_000) { screen.onAllNodes(hasContentDescription("Zdjęcie 1")).fetchSemanticsNodes().isNotEmpty() }
        picture("31-rytual")

        screen.onNode(hasText("woda") and hasClickAction()).performScrollTo().performClick()
        await("Znaczenie dla mnie")
        picture("32-symbol")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Zapisz spotkanie na jawie"))
        screen.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp() }
        picture("33-historia-symbolu")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Zapisz spotkanie na jawie"))
        touch("Zapisz spotkanie na jawie")
        await("Gdzie i jak się pojawia?")
        screen.onAllNodes(hasSetTextAction()).onLast().performTextInput("Fontanna w parku")
        screen.onNodeWithText("Zapisz").performScrollTo().performClick()
        screen.waitUntil(10_000) { store.journal.value!!.notes.any { it.text == "Fontanna w parku" } }
        screen.waitForIdle()
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Fontanna w parku"))
    }

    @Test
    fun `the atlas is the user's own dictionary, and an agent's ideas wait beside it`() {
        await("Zapisz sen")
        val journal = store.journal.value!!
        val water = journal.elements.single { it.name == "woda" }
        fun note(id: String, element: String, kind: NoteKind, text: String) = Note(id, kind, elementId = element, origin = Origin.Agent, day = LocalDate.now(), text = text, stamp = Stamp(Instant.now()), proposed = true)
        TestDreamsApp.insert(screen.activity, Everything(
            elements = listOf(Element("m", ElementKind.Motif, "spóźnianie się", Stamp(Instant.now()), proposed = true)),
            notes = listOf(note("m1", "m", NoteKind.Meaning, "Boję się, że kogoś zawiodę."), note("m2", "m", NoteKind.Interpretation, "Może chodzi o cudze tempo."), note("w1", water.id, NoteKind.Interpretation, "Może woda to uczucia, które się uspokajają.")),
            occurrences = listOf(Occurrence("o", journal.dreams.single { it.title == "Spóźniony pociąg" }.id, "m", Stamp(Instant.now()), proposed = true)),
            elementLinks = listOf(ElementLink("l", "m", water.id, Stamp(Instant.now()), "Obie mnie niosą.", proposed = true)),
        ))
        tab("Atlas")
        await("Propozycje do słownika")
        touch("Motywy")
        await("ukryte przejście")
        picture("50-motywy")
        screen.onNodeWithText("spóźnianie się").assertDoesNotExist()
        touch("Propozycje do słownika")
        await("Słownik Atlasu (5)")
        picture("51-slownik-do-akceptacji")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Akceptuj: Nowe hasło: motyw, spóźnianie się"))
        screen.onAllNodes(hasText("Hasło: spóźnianie się") and hasClickAction()).onFirst().performScrollTo().performClick()
        await("To hasło czeka na Twoją decyzję.")
        picture("52-haslo-czeka")
        for (one in listOf("Znaczenie: spóźnianie się, Boję się", "Hipoteza: spóźnianie się, Może", "Motyw, spóźnianie się", "Powiązanie: spóźnianie się i woda")) {
            screen.onNode(hasContentDescription("Akceptuj: $one", substring = true)).performScrollTo().performClick()
            screen.waitUntil(10_000) { screen.onAllNodes(hasContentDescription("Akceptuj: $one", substring = true)).fetchSemanticsNodes().isEmpty() }
        }
        await("Hipotezy agenta")
        picture("53-motyw")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Spóźniony pociąg"))
        picture("54-motyw-historia")
        screen.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
        screen.onNode(hasText("woda") and hasClickAction()).performScrollTo().performClick()
        await("Woda mnie niesie")
        await("Może woda to uczucia")
        picture("55-symbol-karta")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Pokaż interpretacje (2)"))
        touch("Pokaż interpretacje (2)")
        await("To tylko trop, nie wyjaśnienie.")
        picture("56-historia-z-interpretacja")
        repeat(3) { screen.activity.runOnUiThread { screen.activity.onBackPressedDispatcher.onBackPressed() }; screen.waitForIdle() }

        touch("Dodaj hasło")
        await("Co to znaczy dla Ciebie?")
        screen.onNode(hasText("Nazwa") and hasSetTextAction()).performTextInput("lot nad miastem")
        screen.onNode(hasText("Co to znaczy dla Ciebie?") and hasSetTextAction()).performTextInput("Lekkość.")
        picture("57-nowe-haslo", "Nowe hasło")
        screen.onNodeWithText("Zapisz").performScrollTo().performClick()
        await("Dodaj zdanie przewodnie")
        assertEquals(ElementKind.Motif, store.journal.value!!.elements.single { it.name == "lot nad miastem" }.kind)
    }

    @Test
    fun `a synchronicity tells how many days were between`() {
        await("Zapisz sen")
        tab("Ja")
        screen.onNodeWithText("Synchroniczności").performScrollTo().performClick()
        await("12 dni między nimi")
        picture("34-synchronicznosci")
        touch("Latarka na moście")
        await("Alternatywne wyjaśnienia")
        picture("35-synchronicznosc")
        screen.onNodeWithText("Świeca przy oknie").performScrollTo()
        screen.onNodeWithContentDescription("Zmień").performClick()
        await("Co się wydarzyło?")
        picture("36-synchronicznosc-formularz")
        screen.onNodeWithContentDescription("Usuń datę: Sen lub przeczucie").performScrollTo().performClick()
        touch("Zapisz")
        await("Alternatywne wyjaśnienia")
        assertEquals(null, store.journal.value!!.synchronicities.single().daysBetween)
        screen.onNodeWithContentDescription("Usuń").performClick()
        touch("Usuń")
        await("Tu zapiszesz doświadczenia")
        assertEquals(0, store.journal.value!!.notes.count { it.kind == NoteKind.Alternative })
    }

    @Test
    fun `an insight from long ago, proposed by an agent, is changed and accepted`() {
        await("Biblioteka pod jeziorem")
        val dream = store.journal.value!!.latestDream!!
        val stamp = Stamp(Instant.now())
        TestDreamsApp.insert(screen.activity, Everything(
            insights = listOf("x" to "Wtedy pierwszy raz powiedziałam „nie”.", "y" to "Zmyślona myśl do odrzucenia.").map { (id, text) -> Insight(id, text, "Lato po maturze", LocalDate.of(1998, 7, 2), false, Origin.Agent, stamp, true) },
            ties = listOf(Tie("t", "x", dream.id, stamp)),
            notes = listOf(Note("n", NoteKind.Interpretation, origin = Origin.Agent, day = LocalDate.now(), text = "Może to był początek stawiania granic.", stamp = stamp, proposed = true, aboutId = "x")),
        ))
        await("Wewnętrzne odkrycia: 2")
        tab("Ja")
        screen.onNodeWithText("Wewnętrzne odkrycia").performScrollTo().performClick()
        await("Propozycje agenta AI")
        picture("40-odkrycia-propozycje")
        screen.onNodeWithContentDescription("Odrzuć: Zmyślona myśl do odrzucenia.").performScrollTo().performClick()
        screen.waitUntil(10_000) { store.journal.value!!.proposals.insights.size == 1 }
        screen.onNode(hasText("Edytuj")).performClick()
        await("To propozycja agenta")
        picture("41-odkrycie-formularz")
        screen.onNode(hasText("Lato po maturze") and hasSetTextAction()).performTextReplacement("Lato po zmyślonej maturze")
        touch("Zapisz")
        await("1 propozycja od agenta")
        picture("42-odkrycia")
        screen.onNodeWithText("Wtedy pierwszy raz", substring = true).performClick()
        await("Lato po zmyślonej maturze")
        picture("43-odkrycie")
        screen.onNodeWithText("Akceptuj").performScrollTo().performClick()
        await("Interpretacje agenta")
        picture("44-odkrycie-interpretacja")
        screen.onNodeWithText(dream.name).performScrollTo().performClick()
        await("Emocje podczas snu")
        screen.onNodeWithText("Wtedy pierwszy raz", substring = true).performScrollTo()

        // The user's own, without a date.
        repeat(3) { screen.activity.runOnUiThread { screen.activity.onBackPressedDispatcher.onBackPressed() }; screen.waitForIdle() }
        tab("Ja")
        screen.onNodeWithText("Wewnętrzne odkrycia").performScrollTo().performClick()
        touch("Nowe odkrycie")
        await("Co odkrywasz?")
        screen.onNode(hasText("Co odkrywasz?") and hasSetTextAction()).performTextInput("Wolę pytać.")
        screen.onNodeWithContentDescription("Usuń datę: Kiedy").performClick()
        touch("Zapisz")
        await("Bez daty")
        assertEquals(null, store.journal.value!!.insights.single { it.text == "Wolę pytać." }.day)
    }

    @Test
    fun `any month is a few taps away and the button hides nothing`() {
        await("Biblioteka pod jeziorem")
        // Two dreams of one night, last on a list, in a month of six rows.
        val day = LocalDate.of(2026, 8, 31)
        TestDreamsApp.insert(screen.activity, Everything(dreams = (1..3).map { Dream("sierpien-$it", if (it < 3) EntryKind.Dream else EntryKind.NotRemembered, null, if (it < 3) day else day.minusDays(1), title = "Zmyślony sierpień $it", original = "", stamp = Stamp(Instant.EPOCH)) }))
        tab("Dziennik")
        await("Szukaj we wpisach")
        screen.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Zmyślony sierpień 3"))
        screen.onNode(hasScrollToNodeAction()).performTouchInput { repeat(3) { swipeUp() } }
        picture("37-koniec-listy")
        assertTrue(screen.onNodeWithText("Zmyślony sierpień 3").fetchSemanticsNode().boundsInRoot.bottom < screen.onNodeWithText("Zapisz sen").fetchSemanticsNode().boundsInRoot.top)

        screen.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
        touch("Kalendarz")
        val now = YearMonth.now()
        screen.onNodeWithText(now.named(), substring = true).performClick()
        await("Anuluj")
        repeat(now.year - 2026) { screen.onNodeWithContentDescription("Poprzedni rok").performClick() }
        picture("38-wybor-miesiaca", "Anuluj")
        touch("sierpień")
        await("Sierpień 2026")
        await("2 sny · 1 noc ze snem")
        screen.onNodeWithContentDescription("31 sierpnia, 2 sny").performClick()
        picture("39-kalendarz-sierpien")
        val days = screen.onNodeWithContentDescription("31 sierpnia, 2 sny").fetchSemanticsNode().boundsInRoot
        assertTrue(days.bottom < screen.onNodeWithText("Zapisz sen").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun `a photo is made small enough to keep`() {
        val random = java.util.Random(1)
        val noise = Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888).apply { setPixels(IntArray(2400 * 1800) { random.nextInt() or (0xFF shl 24) }, 0, 2400, 0, 0, 2400, 1800) }
        val file = File(screen.activity.cacheDir, "noise.jpg").apply { outputStream().use { noise.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
        val small = com.mwalczak.dreams.ui.readPhoto(screen.activity.contentResolver, android.net.Uri.fromFile(file))
        val picture = android.graphics.BitmapFactory.decodeByteArray(small, 0, small.size)
        assertEquals(true, small.size <= 900_000 && picture.width in 200..1600)
        assertEquals(4f / 3, picture.width.toFloat() / picture.height, .01f)
    }

    private fun jpeg() = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF7D9280.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()

    @Test
    fun `two versions of a dream wait for a choice`() {
        await("Biblioteka pod jeziorem")
        val dream = store.journal.value!!.dreams.first { it.title == "Biblioteka pod jeziorem" }
        TestDreamsApp.conflict(screen.activity, dream.copy(title = "Czytelnia pod wodą", stamp = dream.stamp.copy(revision = 9)))
        await("dwie wersje do wyboru")
        screen.onNodeWithText("dwie wersje do wyboru").performScrollTo().performClick()
        await("Dwie wersje tego wpisu")
        picture("18-dwie-wersje")
        screen.onNodeWithText("Wybierz tę").performScrollTo().performClick()
        screen.waitUntil(10_000) { store.journal.value!!.dream(dream.id)?.title == "Czytelnia pod wodą" }
        assertEquals(0, store.journal.value!!.conflicts.size)
    }

    @Test
    fun `an ended session leaves the journal open until the app is left`() {
        val app = screen.activity.application as DreamsApp
        // As if signed in: the version for trying things out would open it anyway.
        app.settings.tryOut(false)
        await("Zaloguj się przez Google")
        val sync = (app.opened.value as Opened.Ready).sync
        TestDreamsApp.signedIn(sync, expired = false)
        await("Zapisz sen")
        TestDreamsApp.signedIn(sync, expired = true)
        screen.waitForIdle()
        screen.onNodeWithText("Zapisz sen").assertIsDisplayed()
        screen.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        screen.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        await("Zaloguj się przez Google")
        screen.onNodeWithText("Zapisz sen").assertDoesNotExist()
    }
}
