package com.mwalczak.dreams.data

import androidx.room.withTransaction
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

@Serializable
private class SavedSession(val token: String, val account: Account)

data class SyncState(
    /** Null when nobody is signed in. */
    val account: Account? = null,
    /** The session ended by itself. The journal stays open until the app is left, so that nothing being written is lost. */
    val expired: Boolean = false,
    val running: Boolean = false,
    /** When it last went through, since the app was started. */
    val doneAt: Instant? = null,
    val problem: String? = null,
    /** Records that the server doesn't have yet. */
    val waiting: Int = 0,
    /** Whole dreams from the user's agent that wait for a decision on the server. */
    val proposed: Int = 0,
)

/**
 * Keeps the journal the same here and on the server, once someone is signed in; see docs/synchronizacja.md. It never stands in
 * the way of writing: what can't be sent now waits.
 */
class Sync(private val db: JournalDatabase, private val store: JournalStore, private val api: Api, private val secrets: Secrets, private val scope: CoroutineScope) {
    private val dao = db.journal()
    private val running = Mutex()
    private val asked = Channel<Unit>(Channel.CONFLATED)
    private var token: String? = null
    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state
    private val _queue = MutableStateFlow<List<ProposedDream>>(emptyList())
    /** The whole dreams that wait, as they were last read: kept only while the app runs, never saved on the phone. */
    val queue: StateFlow<List<ProposedDream>> = _queue

    init {
        // A session that can't be opened is as good as none.
        runCatching { secrets[SESSION]?.let { wire.decodeFromString<SavedSession>(it) } }.getOrNull()?.let {
            token = it.token
            _state.value = SyncState(it.account)
        }
    }

    /** Sends changes soon after they are made, and whenever [now] is called. */
    @OptIn(FlowPreview::class)
    fun start(changes: Flow<Any>) {
        scope.launch { for (ask in asked) run() }
        scope.launch {
            changes.collect { count() }
        }
        scope.launch { changes.debounce(3_000).collect { if (count() > 0) now() } }
        now()
    }

    fun now() { asked.trySend(Unit) }

    private suspend fun count() = dao.waiting().also { waiting -> _state.update { it.copy(waiting = waiting) } }

    suspend fun googleClientId() = api.googleClientId() ?: throw Problem("Logowanie nie jest jeszcze włączone na serwerze.")

    /** The first account to sign in owns the journal of this phone; another one is refused, so that two journals never mix. */
    suspend fun signIn(idToken: String) = running.withLock {
        val (token, account) = api.signIn(idToken)
        val own = store.exclusively {
            val point = dao.syncPoint() ?: SyncPoint(owner = account.id).also { dao.savePoint(it) }
            point.owner == account.id
        }
        if (!own) {
            runCatching { api.signOut(token) }
            throw Problem("Dziennik na tym telefonie należy do innego konta. Zaloguj się tym, którego używano wcześniej.")
        }
        secrets[SESSION] = wire.encodeToString(SavedSession(token, account))
        this.token = token
        _state.update { it.copy(account = account, expired = false, problem = null) }
        now()
    }

    /** The journal stays on the phone. */
    suspend fun signOut() = running.withLock {
        // Without the network the session ends here now, and on the server when it expires.
        token?.let { try { api.signOut(it) } catch (_: Problem) { } }
        forget(expired = false)
        _state.update { it.copy(problem = null, doneAt = null) }
    }

    /** After a session that ended: from now on signing in comes first. */
    fun lock() = _state.update { it.copy(expired = false) }

    private fun forget(expired: Boolean) {
        secrets[SESSION] = null
        token = null
        _queue.value = emptyList()
        _state.update { it.copy(account = null, expired = expired, proposed = 0) }
    }

    suspend fun chats(): List<Chat> = asUser { api.chats(it) }
    suspend fun disconnect(chat: Chat): List<Chat> = asUser { api.disconnect(it, chat.id); api.chats(it) }

    /** Reads all that waits, the oldest first. */
    suspend fun proposedDreams(): List<ProposedDream> = asUser { token ->
        val all = mutableListOf<ProposedDream>()
        do {
            val page = api.proposedDreams(token, all.lastOrNull()?.id)
            all += page.items
        } while (page.more && page.items.isNotEmpty())
        _queue.value = all
        _state.update { it.copy(proposed = all.size) }
        all
    }

    /** Puts accepted dreams in the journal on the server, from where they come here. */
    suspend fun decide(decisions: Decisions) {
        // First what was written here, so that a symbol added on the phone isn't made once more there.
        run()
        try {
            decisions.accept.chunked(MAX_DECISIONS).forEach { part -> asUser { api.decide(it, Decisions(accept = part)) } }
            decisions.reject.chunked(MAX_DECISIONS).forEach { part -> asUser { api.decide(it, Decisions(reject = part)) } }
        } finally {
            now()
        }
    }

    private suspend fun <T> asUser(call: suspend (String) -> T): T = try {
        call(token ?: throw SignedOut())
    } catch (e: SignedOut) {
        forget(expired = true)
        throw e
    }

    /** One whole exchange. Says in [state] how it went. */
    suspend fun run() = running.withLock {
        if (token == null) return@withLock
        _state.update { it.copy(running = true) }
        val problem = try {
            asUser { exchange(it) }
            countProposed()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            wordsFor(e)
        }
        _state.update { it.copy(running = false, problem = problem, doneAt = if (problem == null) Instant.now() else it.doneAt) }
        count()
    }

    /** A journal that went through is not held to have failed for this. */
    private suspend fun countProposed() {
        val count = try {
            asUser { api.proposedCount(it) }
        } catch (_: Problem) {
            return
        } catch (_: SerializationException) {
            return
        }
        if (count == 0) _queue.value = emptyList()
        _state.update { it.copy(proposed = count) }
    }

    private suspend fun exchange(token: String) {
        // Again when reading brought something that makes a record go again, such as a deletion that lost to a change.
        repeat(3) {
            while (true) {
                val batch = store.exclusively { toSend() }
                if (batch.isEmpty()) break
                val answer = api.push(token, batch.map { it.toWire() })
                change { sent(batch, answer) }
            }
            for (id in dao.unsentPhotos()) {
                val photo = dao.content(id) ?: continue
                if (api.sendPhoto(token, id, photo.data)) dao.photoSent(id)
            }
            while (true) {
                val point = dao.syncPoint() ?: return
                val answer = api.pull(token, point.cursor)
                val last = answer.records.lastOrNull() ?: break
                change {
                    val here = here()
                    answer.records.forEach { read(here[it.id], it) }
                    dao.savePoint(point.copy(cursor = last.revision))
                }
                if (!answer.more) break
            }
            if (dao.waiting() == 0) return fetchPhotos(token)
        }
        fetchPhotos(token)
    }

    /** Those added on another phone. One that isn't on the server yet comes another time. */
    private suspend fun fetchPhotos(token: String) {
        for (id in dao.missingPhotos()) {
            val data = api.photo(token, id) ?: continue
            change { if (id in dao.missingPhotos()) dao.saveContent(PhotoContent(id, data, sent = true)) }
        }
    }

    private suspend fun change(block: suspend () -> Unit) = store.exclusively { db.withTransaction { block() } }
    private suspend fun here() = dao.everything().all.associateBy { it.id }

    private suspend fun toSend(): List<Record> {
        val undecided = dao.conflicts().map { it.id }.toSet()
        var size = 0
        return dao.everything().all.filter { it.stamp.pending && it.id !in undecided }.take(MAX_RECORDS)
            .takeWhile { size += textOf(it).length; size <= MAX_TEXT || size == textOf(it).length }
    }

    private fun textOf(record: Record) = when (record) { is Dream -> record.original; is Note -> record.text; is Ritual -> record.about + record.intention; is Synchronicity -> record.text; is Insight -> record.text + record.context; else -> "" }

    private suspend fun sent(batch: List<Record>, answer: Pushed) {
        val here = here()
        val sent = batch.associateBy { it.id }
        answer.accepted.forEach { (id, revision) ->
            val now = here[id] ?: return@forEach
            when {
                // Changed again while it was on its way: it goes once more, as a change to the version just sent.
                now != sent[id] -> dao.save(Everything.of(listOf(now.with(now.stamp.copy(revision = revision)))))
                now.stamp.deletedAt != null -> dao.drop(now)
                else -> dao.save(Everything.of(listOf(now.with(now.stamp.copy(revision = revision, pending = false)))))
            }
        }
        answer.conflicts.forEach { other -> here[other.id]?.let { meet(it, other) } }
    }

    /** Takes in what changed on the server. */
    private suspend fun read(here: Record?, other: WireRecord) {
        when {
            here != null && other.revision <= here.stamp.revision -> {}
            here != null && here.stamp.pending -> meet(here, other)
            else -> other.toRecord()?.let { dao.save(Everything.of(listOf(it))) } ?: here?.let { dao.drop(it) }
        }
    }

    /** [here] was changed on this phone and [other] on the server, without one knowing of the other. */
    private suspend fun meet(here: Record, other: WireRecord) {
        dao.settle(here.id)
        val there = other.toRecord()
        val deleted = here.stamp.deletedAt != null
        when {
            there == null && deleted -> dao.drop(here)
            // A deletion loses to a change, here and there: something deleted once more is better than something lost.
            there == null -> dao.save(Everything.of(listOf(here.with(here.stamp.copy(revision = other.revision)))))
            here is Ritual || here is Synchronicity || here is Insight -> {
                dao.save(Everything.of(listOf(there)))
                // What was written here isn't lost: it stays as a note.
                if (!deleted && wordsOf(here) != wordsOf(there)) dao.save(Everything(notes = listOf(
                    Note(newId(), NoteKind.Reflection, day = LocalDate.now(), text = "Inna wersja z tego telefonu:\n" + wordsOf(here), stamp = Stamp(Instant.now()), aboutId = here.id),
                )))
            }
            deleted || here !is Dream || here.copy(stamp = there.stamp) == there -> dao.save(Everything.of(listOf(there)))
            else -> dao.saveConflict(conflictOf(other))
        }
    }

    private fun wordsOf(record: Record) = when (record) {
        is Ritual -> listOf(record.name, record.about, record.intention)
        is Synchronicity -> listOf(record.title.orEmpty(), record.text)
        is Insight -> listOf(record.text, record.context)
        else -> emptyList()
    }.filter { it.isNotEmpty() }.joinToString("\n")

    private fun Record.with(stamp: Stamp): Record = when (this) {
        is Dream -> copy(stamp = stamp)
        is Note -> copy(stamp = stamp)
        is Feeling -> copy(stamp = stamp)
        is CheckIn -> copy(stamp = stamp)
        is Element -> copy(stamp = stamp)
        is Occurrence -> copy(stamp = stamp)
        is DreamLink -> copy(stamp = stamp)
        is Ritual -> copy(stamp = stamp)
        is Synchronicity -> copy(stamp = stamp)
        is Tie -> copy(stamp = stamp)
        is Photo -> copy(stamp = stamp)
        is Insight -> copy(stamp = stamp)
        is ElementLink -> copy(stamp = stamp)
    }

    private companion object {
        const val SESSION = "session"
        const val MAX_RECORDS = 300
        const val MAX_DECISIONS = 100
        /** In characters. The server takes 16 MB, and one can have 4 bytes. */
        const val MAX_TEXT = 1_000_000
    }
}
