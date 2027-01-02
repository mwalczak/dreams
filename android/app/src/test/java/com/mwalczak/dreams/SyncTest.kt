package com.mwalczak.dreams

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mwalczak.dreams.data.Accepted
import com.mwalczak.dreams.data.AcceptedProposal
import com.mwalczak.dreams.data.Account
import com.mwalczak.dreams.data.Api
import com.mwalczak.dreams.data.Decisions
import com.mwalczak.dreams.data.DreamDraft
import com.mwalczak.dreams.data.ElementDraft
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.FeelingDraft
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.LeftOut
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Phase
import com.mwalczak.dreams.data.Problem
import com.mwalczak.dreams.data.Pulled
import com.mwalczak.dreams.data.Pushed
import com.mwalczak.dreams.data.InsightDraft
import com.mwalczak.dreams.data.RitualDraft
import com.mwalczak.dreams.data.Secrets
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.data.WireRecord
import com.mwalczak.dreams.data.sampleJournal
import com.mwalczak.dreams.data.wire
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Behaves as backend/src/routes/sync.rs does. [real] runs the same exchanges with the true one. */
internal class FakeServer : Dispatcher() {
    val records = linkedMapOf<String, WireRecord>()
    var revision = 0L
    var user = "ola"
    var works = true
    /** Whole dreams from the agent: the queue as its items, and what was decided about them. */
    val proposed = linkedMapOf<String, JsonElement>()
    val decisions = mutableListOf<Decisions>()
    /** The ids of connected chats. */
    val chats = mutableListOf<String>()
    val photos = mutableMapOf<String, ByteArray>()
    /** Runs once, after a push was taken in and before the phone hears of it. */
    var meanwhile: () -> Unit = {}

    override fun dispatch(request: RecordedRequest): MockResponse {
        fun answer(body: String) = MockResponse(body = body)
        val path = request.url.encodedPath
        if (path == "/v1/auth/google") return answer("""{"session":{"token":"t-$user"},"user":{"id":"$user","email":"$user@example.com","name":null}}""")
        if (request.headers["Authorization"] != "Bearer t-$user") return MockResponse(401)
        if (!works) return MockResponse(503)
        return when {
            path == "/v1/me/connections" -> answer(chats.joinToString(",", "[", "]") { """{"id":"$it","name":"ChatGPT","connected_at":"2026-12-31T08:00:00.123456Z","last_used_at":null}""" })
            request.method == "DELETE" -> { chats -= path.substringAfterLast('/'); MockResponse(204) }
            path == "/v1/dream-proposals/report" -> answer("""{"total":{"waiting":${proposed.size},"accepted":0,"rejected":0},"sources":{}}""")
            path == "/v1/dream-proposals/decisions" -> {
                val new = wire.decodeFromString<Decisions>(request.body!!.utf8())
                decisions += new
                new.accept.forEach { accepted ->
                    val entry = proposed.remove(accepted.id)!!.jsonObject.getValue("entry").jsonObject
                    val body = JsonObject(listOf("kind", "recall", "day", "day_certain", "title", "original").associateWith { entry[it] ?: JsonNull })
                    records["d-${accepted.id}"] = WireRecord("d-${accepted.id}", ++revision, "2026-12-30T07:00:00Z", "2026-12-30T07:00:00Z", null, "dream", body)
                }
                new.reject.forEach(proposed::remove)
                answer("""{"accepted":[],"rejected":[],"decided_before":[]}""")
            }
            path == "/v1/dream-proposals" -> {
                val rest = proposed.entries.dropWhile { request.url.queryParameter("after") != null && it.key != request.url.queryParameter("after") }.drop(if (request.url.queryParameter("after") != null) 1 else 0)
                answer("""{"items":${JsonArray(rest.take(2).map { it.value })},"more":${rest.size > 2}}""")
            }
            path.startsWith("/v1/photos/") -> {
                val id = path.substringAfterLast('/')
                if (request.method == "PUT") { if (records[id]?.deletedAt == null && id in records) photos[id] = request.body!!.toByteArray(); MockResponse(204) }
                else photos[id]?.let { MockResponse.Builder().body(okio.Buffer().write(it)).build() } ?: MockResponse(404)
            }
            path != "/v1/sync" -> MockResponse(204)
            request.method == "GET" -> {
                val new = records.values.filter { it.revision > request.url.queryParameter("since")!!.toLong() }.sortedBy { it.revision }
                answer(wire.encodeToString(Pulled(new.take(5), new.size > 5)))
            }
            else -> {
                val accepted = mutableListOf<Accepted>()
                val conflicts = mutableListOf<WireRecord>()
                wire.parseToJsonElement(request.body!!.utf8()).jsonObject.getValue("records").jsonArray.map { wire.decodeFromJsonElement(WireRecord.serializer(), it) }.forEach {
                    val body = if (it.deletedAt != null) JsonNull else it.body
                    val old = records[it.id]
                    if (old != null && old.body == body) accepted += Accepted(old.id, old.revision)
                    else if (old != null && (old.revision != it.revision || rewrites(old, body))) conflicts += old
                    else {
                        records[it.id] = it.copy(revision = ++revision, body = body)
                        accepted += Accepted(it.id, revision)
                    }
                }
                meanwhile.also { meanwhile = {} }()
                answer(wire.encodeToString(Pushed(accepted, conflicts)))
            }
        }
    }

    private fun original(body: Any?) = (body as? kotlinx.serialization.json.JsonObject)?.get("original")?.jsonPrimitive?.content.orEmpty()
    private fun rewrites(old: WireRecord, body: kotlinx.serialization.json.JsonElement) = old.kind == "dream" && body != JsonNull && original(old.body).isNotEmpty() && original(old.body) != original(body)
}

/** As backend/src/routes/dreams.rs sends one that waits. */
internal fun proposedDream(id: String, title: String, original: String, duplicates: String = "[]") = id to wire.parseToJsonElement(
    """{"id":"$id","source":"Zeszyt 2019","external_id":"$id","status":"waiting","proposed_at":"2026-12-30T07:00:00Z","decided_at":null,"dream_id":null,
    "entry":{"kind":"dream","day":"2019-03-02","day_certain":false,"title":"$title","recall":"fragment","original":"$original",
    "notes":[{"kind":"edited","origin":"agent","day":null,"text":"Uporządkowany tekst."},{"kind":"interpretation","origin":"archive","day":"2019-03-04","text":"Droga przez zmianę."}],
    "feelings":[{"phase":"during","name":"lęk","intensity":"clear"}],"elements":[{"kind":"archetype","name":"Cień"}]},"possible_duplicates":$duplicates}""",
)

/** One journal on two phones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SyncTest {
    private val server = FakeServer()
    private val web = MockWebServer().apply { dispatcher = server; start() }
    private val scope = CoroutineScope(Dispatchers.Default)
    private val phones = mutableListOf<Phone>()
    private val draft = DreamDraft(day = "2026-12-30", title = "Las", original = "Idę przez las.")

    private inner class Phone(url: String = web.url("/").toString().trimEnd('/')) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, JournalDatabase::class.java).allowMainThreadQueries().build()
        val store = JournalStore(db.journal(), emptyFlow(), scope)
        val secrets = Secrets(context, NoSeal).also { it["session"] = null; phones += this }
        val sync = Sync(db, store, Api(url), secrets, scope)
        fun journal() = runBlocking { db.journal().journal() }
        fun waiting() = runBlocking { db.journal().waiting() }
        fun rows(table: String) = db.query("SELECT count(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) }
        suspend fun signIn() = apply { sync.signIn("google") }
        suspend fun exchange() { sync.run(); assertNull(sync.state.value.problem) }
    }

    @After
    fun close() { scope.cancel(); phones.forEach { it.db.close() }; web.close() }

    private fun same(a: Phone, b: Phone) {
        fun Phone.all() = runBlocking { db.journal().everything().all }.sortedBy { it.id }
        assertEquals(a.all(), b.all())
        assertEquals(0, a.waiting() + b.waiting())
    }

    private suspend fun together(a: Phone, b: Phone) {
        a.store.startWith(sampleJournal(LocalDate.of(2026, 12, 30)))
        val id = a.store.save(draft.copy(during = listOf(FeelingDraft("lęk")), elements = listOf(ElementDraft(ElementKind.Archetype, "Cień"))))
        a.exchange()
        b.exchange()
        same(a, b)
        assertEquals("Idę przez las.", b.journal().dream(id)!!.original)

        b.store.addNote(NoteKind.Association, "Dom babci", dreamId = id)
        b.store.save(DreamDraft.of(b.journal(), b.journal().dream(id)!!).copy(title = "Ciemny las", during = emptyList()))
        b.exchange()
        a.exchange()
        same(a, b)
        assertEquals("Ciemny las", a.journal().dream(id)!!.title)
        assertTrue(a.journal().feelingsOf(id, Phase.During).isEmpty())

        // Both change the title: the second one to arrive has to choose.
        a.store.save(DreamDraft.of(a.journal(), a.journal().dream(id)!!).copy(title = "A"))
        b.store.save(DreamDraft.of(b.journal(), b.journal().dream(id)!!).copy(title = "B"))
        a.exchange()
        b.exchange()
        assertEquals("B" to "A", b.journal().let { it.dream(id)!!.title to it.conflicts.getValue(id).title })
        b.exchange()
        b.store.settle(id, mine = true)
        b.exchange()
        a.exchange()
        same(a, b)
        assertEquals("B", a.journal().dream(id)!!.title)

        // A deletion loses to a change made at the same time.
        a.store.delete(id)
        b.store.save(DreamDraft.of(b.journal(), b.journal().dream(id)!!).copy(title = "Zostaje"))
        a.exchange()
        b.exchange()
        a.exchange()
        same(a, b)
        assertEquals("Zostaje", a.journal().dream(id)!!.title)

        // And one that nobody objects to leaves nothing on the phones.
        b.store.delete(id)
        b.exchange()
        a.exchange()
        same(a, b)
        assertFalse(runBlocking { a.db.journal().dreams() }.any { it.id == id })
    }

    @Test
    fun `two phones have one journal`() = runBlocking {
        val a = Phone().signIn()
        val b = Phone().signIn()
        together(a, b)
        assertFalse(server.records.values.any { it.deletedAt != null && it.body != JsonNull })
    }

    /** With the true API: DREAMS_TEST_API has its address DREAMS_TEST_TOKEN a session of a new user and DREAMS_TEST_CHAT the token of their chat. */
    @Test
    fun real() = runBlocking {
        val url = System.getenv("DREAMS_TEST_API")
        assumeTrue(url != null)
        val session = """{"token":"${System.getenv("DREAMS_TEST_TOKEN")}","account":{"id":"x","email":"ola@example.com"}}"""
        val (a, b) = List(2) {
            val phone = Phone(url!!)
            phone.db.journal().savePoint(com.mwalczak.dreams.data.SyncPoint(owner = "x"))
            phone.secrets["session"] = session
            phone to Sync(phone.db, phone.store, Api(url), phone.secrets, scope)
        }
        a.first.db.journal().save(sampleJournal(LocalDate.of(2026, 12, 30)))
        a.second.run()
        assertNull(a.second.state.value.problem)
        b.second.run()
        assertNull(b.second.state.value.problem)
        same(a.first, b.first)
        val id = a.first.journal().dreams.first().id
        for ((phone, title) in listOf(a to "A", b to "B")) phone.first.store.save(DreamDraft.of(phone.first.journal(), phone.first.journal().dream(id)!!).copy(title = title))
        a.second.run()
        b.second.run()
        assertEquals("A", b.first.journal().conflicts.getValue(id).title)
        b.first.store.settle(id, mine = true)
        b.second.run()
        a.second.run()
        same(a.first, b.first)
        a.first.store.delete(id)
        a.second.run()
        b.second.run()
        same(a.first, b.first)
        assertNull(b.first.journal().dream(id))

        rituals(a.first, a.second, b.first, b.second)

        // An insight that a chat proposes, with its dream and what the chat makes of it.
        val known = a.first.journal().dreams.first { it.original.isNotEmpty() }.id
        chat(url!!, "propose_additions", """{"proposals":[{"type":"insight","text":"Zmyślona myśl","day":"1998-05-02","dream_ids":["$known"],"interpretation":"Może tak"}]}""", "proposed", 1)
        b.second.run()
        val insight = b.first.journal().proposals.insights.single().id
        assertEquals(listOf(known), b.first.journal().dreamsTied(insight).map { it.id })
        b.first.store.accept(setOf(insight))
        b.second.run()
        a.second.run()
        same(a.first, b.first)
        assertEquals("Zmyślona myśl", a.first.journal().insights.single { it.id == insight }.text)
        assertEquals(1, a.first.journal().proposals.about(insight).notes.size)

        // A chat proposes whole dreams, and they come to both phones when accepted on one.
        val (one, two) = listOf("Sad z latarniami", "Pociąg bez okien").mapIndexed { i, title ->
            proposedDream("$i", title, "Tekst: $title").second.jsonObject.run { JsonObject(getValue("entry").jsonObject + mapOf("source" to getValue("source"), "external_id" to getValue("external_id"))) }
        }
        chat(url, "propose_dreams", """{"dreams":[$one,$two]}""", "proposed", 2)
        a.second.run()
        assertEquals(2, a.second.state.value.proposed)
        val waiting = a.second.proposedDreams()
        a.second.decide(Decisions(listOf(AcceptedProposal(waiting[0].id, LeftOut(notes = setOf(1)))), listOf(waiting[1].id)))
        a.second.run()
        b.second.run()
        same(a.first, b.first)
        val dream = b.first.journal().dreams.single { it.title == "Sad z latarniami" }
        assertEquals(listOf(NoteKind.Edited), b.first.journal().run { NoteKind.entries.filter { notesOf(dream.id, it).isNotEmpty() } })
        assertEquals(listOf("Cień"), b.first.journal().elementsOf(dream.id).map { it.name })
        assertEquals(0, a.second.state.value.proposed)
    }

    private fun chat(url: String, tool: String, arguments: String, count: String, expected: Int) {
        val request = okhttp3.Request.Builder().url("$url/mcp").header("Authorization", "Bearer ${System.getenv("DREAMS_TEST_CHAT")}").header("Accept", "application/json, text/event-stream")
            .post("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$arguments}}""".toRequestBody("application/json".toMediaType())).build()
        okhttp3.OkHttpClient().newCall(request).execute().use { answer -> answer.body.string().let { assertTrue(it, it.contains("""\"$count\":$expected""")) } }
    }

    @Test
    fun `an insight changed in two places keeps both texts`() = runBlocking {
        val a = Phone().signIn()
        val b = Phone().signIn()
        val id = a.store.save(InsightDraft(text = "Lubię ciszę.", context = "Zima"))
        a.exchange()
        b.exchange()
        same(a, b)
        a.store.save(InsightDraft.of(a.journal(), a.journal().insight(id)!!).copy(text = "Potrzebuję ciszy."))
        b.store.save(InsightDraft.of(b.journal(), b.journal().insight(id)!!).copy(text = "Boję się ciszy."))
        a.exchange()
        b.exchange()
        a.exchange()
        same(a, b)
        assertEquals("Potrzebuję ciszy.", a.journal().insight(id)!!.text)
        assertTrue(a.journal().notesAbout(id, NoteKind.Reflection).single().text.contains("Boję się ciszy."))
    }

    @Test
    fun `rituals and their photos come to the other phone`() = runBlocking {
        val a = Phone().signIn()
        val b = Phone().signIn()
        rituals(a, a.sync, b, b.sync)
        assertTrue(server.photos.isNotEmpty())
    }

    private suspend fun rituals(a: Phone, sendA: Sync, b: Phone, sendB: Sync) {
        suspend fun Sync.go() { run(); assertNull(state.value.problem) }
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
        val id = a.store.save(RitualDraft(name = "Świeca", intention = "Spokój"))
        a.store.addPhoto(id, jpeg)
        assertTrue(a.waiting() >= 3)
        sendA.go()
        assertEquals(0, a.waiting())
        sendB.go()
        same(a, b)
        val photo = b.journal().photosOf(id).single()
        assertTrue(jpeg.contentEquals(b.store.photo(photo.id)))

        // Changed in two places: the words that lose stay as a note.
        a.store.save(RitualDraft.of(a.journal(), a.journal().ritual(id)!!).copy(intention = "Cisza"))
        b.store.save(RitualDraft.of(b.journal(), b.journal().ritual(id)!!).copy(intention = "Odwaga"))
        sendA.go()
        sendB.go()
        sendA.go()
        same(a, b)
        assertEquals("Cisza", b.journal().ritual(id)!!.intention)
        assertTrue(a.journal().notesAbout(id, NoteKind.Reflection).single().text.contains("Odwaga"))

        b.store.deletePhoto(photo.id)
        sendB.go()
        sendA.go()
        same(a, b)
        assertNull(a.store.photo(photo.id))
    }

    @Test
    fun `what is written during an exchange is sent too`() = runBlocking {
        val phone = Phone().signIn()
        val id = phone.store.save(draft)
        server.meanwhile = { runBlocking { phone.store.save(DreamDraft.of(phone.journal(), phone.journal().dream(id)!!).copy(title = "Nowy")) } }
        phone.exchange()
        assertEquals("Nowy", phone.journal().dream(id)!!.title)
        assertEquals("Nowy", server.records.getValue(id).body.jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals(0, phone.waiting())
    }

    @Test
    fun `without the server nothing is lost and the rest goes later`() = runBlocking {
        val phone = Phone().signIn()
        server.works = false
        val id = phone.store.save(draft)
        phone.sync.run()
        assertNotNull(phone.sync.state.value.problem)
        assertEquals(1, phone.sync.state.value.waiting)
        assertEquals("Idę przez las.", phone.journal().dream(id)!!.original)
        server.works = true
        phone.exchange()
        assertEquals(setOf(id), server.records.keys)
    }

    @Test
    fun `nothing is sent before signing in or after signing out`() = runBlocking {
        val phone = Phone()
        phone.store.save(draft)
        phone.sync.run()
        assertEquals(0, web.requestCount)
        phone.signIn().sync.signOut()
        val count = web.requestCount
        phone.store.save(draft)
        phone.sync.run()
        assertEquals(count, web.requestCount)
        assertNull(phone.secrets["session"])
        assertEquals(2, phone.journal().dreams.size)
    }

    @Test
    fun `another account can't get into the journal of this phone`() = runBlocking {
        val phone = Phone().signIn()
        phone.store.save(draft)
        phone.sync.signOut()
        server.user = "jan"
        assertThrows(Problem::class.java) { runBlocking { phone.signIn() } }
        assertNull(phone.sync.state.value.account)
        phone.sync.run()
        assertTrue(server.records.isEmpty())
    }

    @Test
    fun `a session that ended asks to sign in again and keeps the journal`() = runBlocking {
        val phone = Phone().signIn()
        phone.store.save(draft)
        server.user = "somebody else"
        phone.sync.run()
        assertNull(phone.sync.state.value.account)
        assertTrue(phone.sync.state.value.problem!!.contains("Zaloguj się"))
        assertEquals(1, phone.journal().dreams.size)
        server.user = "ola"
        phone.signIn().exchange()
        assertEquals(1, server.records.size)
    }

    @Test
    fun `whole dreams from an agent come only when accepted`() = runBlocking {
        val phone = Phone().signIn()
        repeat(5) { server.proposed += proposedDream("p$it", "Sen $it", "Tekst $it") }
        phone.exchange()
        assertEquals(5, phone.sync.state.value.proposed)
        assertTrue(phone.journal().dreams.isEmpty())
        val all = phone.sync.proposedDreams()
        assertEquals(List(5) { "Sen $it" }, all.map { it.entry.title })
        assertTrue(phone.journal().dreams.isEmpty())

        phone.sync.decide(Decisions(listOf(AcceptedProposal("p1", LeftOut(notes = setOf(1)))), listOf("p0", "p2")))
        assertEquals(listOf(setOf(1)), server.decisions.flatMap { it.accept }.map { it.without.notes })
        phone.exchange()
        assertEquals(listOf("Tekst 1"), phone.journal().dreams.map { it.original })
        assertEquals(2, phone.sync.state.value.proposed)

        // A word that only a newer app knows: nothing of it is shown.
        server.proposed["p3"] = wire.parseToJsonElement(server.proposed.getValue("p3").toString().replace("archetype", "colour"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { phone.sync.proposedDreams() } }
        phone.exchange()
    }

    @Test
    fun `the session is there after a restart`() = runBlocking {
        val phone = Phone().signIn()
        val again = Sync(phone.db, phone.store, Api(web.url("/").toString().trimEnd('/')), phone.secrets, scope)
        assertEquals(Account("ola", "ola@example.com"), again.state.value.account)
    }

    @Test
    fun `a chat can be disconnected`() = runBlocking {
        val phone = Phone().signIn()
        server.chats += listOf("a", "b")
        val chats = phone.sync.chats()
        assertEquals(listOf("a", "b"), chats.map { it.id })
        assertEquals(listOf("b"), phone.sync.disconnect(chats.first()).map { it.id })
    }
}
