package com.mwalczak.dreams

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mwalczak.dreams.data.Accepted
import com.mwalczak.dreams.data.Account
import com.mwalczak.dreams.data.Api
import com.mwalczak.dreams.data.DreamDraft
import com.mwalczak.dreams.data.ElementDraft
import com.mwalczak.dreams.data.ElementKind
import com.mwalczak.dreams.data.FeelingDraft
import com.mwalczak.dreams.data.JournalDatabase
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.NoteKind
import com.mwalczak.dreams.data.Phase
import com.mwalczak.dreams.data.Problem
import com.mwalczak.dreams.data.Pulled
import com.mwalczak.dreams.data.Pushed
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
private class FakeServer : Dispatcher() {
    val records = linkedMapOf<String, WireRecord>()
    var revision = 0L
    var user = "ola"
    var works = true
    /** Runs once, after a push was taken in and before the phone hears of it. */
    var meanwhile: () -> Unit = {}

    override fun dispatch(request: RecordedRequest): MockResponse {
        fun answer(body: String) = MockResponse(body = body)
        val path = request.url.encodedPath
        if (path == "/v1/auth/google") return answer("""{"session":{"token":"t-$user"},"user":{"id":"$user","email":"$user@example.com","name":null}}""")
        if (request.headers["Authorization"] != "Bearer t-$user") return MockResponse(401)
        if (!works) return MockResponse(503)
        return when {
            path == "/v1/me/agent-key" -> answer("""{"key":${if (request.method == "POST") "\"dreams_agent_x\"" else "null"},"created_at":null}""")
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

    /** With the true API: DREAMS_TEST_API has its address and DREAMS_TEST_TOKEN a session of a new user. */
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
        assertNull(a.second.agentKey())
        assertTrue(a.second.resetAgentKey()!!.startsWith("dreams_agent_"))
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
    fun `the session is there after a restart, and a key only when asked for`() = runBlocking {
        val phone = Phone().signIn()
        assertNull(phone.sync.agentKey())
        assertEquals("dreams_agent_x", phone.sync.resetAgentKey())
        val again = Sync(phone.db, phone.store, Api(web.url("/").toString().trimEnd('/')), phone.secrets, scope)
        assertEquals(Account("ola", "ola@example.com"), again.state.value.account)
        assertNull(again.agentKey())
    }
}
