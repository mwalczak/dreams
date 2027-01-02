package com.mwalczak.dreams.data

import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** Something the user should know, in words for them. It never holds anything from the journal. */
open class Problem(message: String) : Exception(message)

/** The server doesn't accept the session any more. */
class SignedOut : Problem("Sesja wygasła. Zaloguj się ponownie.")

class Offline : Problem("Brak połączenia z serwerem. Spróbuj ponownie za chwilę.")

@Serializable
data class Account(val id: String, val email: String, val name: String? = null)

@Serializable
data class Accepted(val id: String, val revision: Long)

@Serializable
data class Pushed(val accepted: List<Accepted>, val conflicts: List<WireRecord>)

@Serializable
data class Pulled(val records: List<WireRecord>, val more: Boolean)

/** A chat (ChatGPT, Claude) that can read the journal. */
@Serializable
data class Chat(val id: String, val name: String, val connectedAt: String)

/** Calls of the API; all but the first two need the token of a session. */
class Api(private val url: String) {
    @Serializable private class Config(val googleClientId: String? = null)
    @Serializable private class IdToken(val idToken: String)
    @Serializable private class Token(val token: String)
    @Serializable private class SignedIn(val session: Token, val user: Account)
    @Serializable private class Counts(val waiting: Int)
    @Serializable private class Report(val total: Counts)
    @Serializable private class Records(val records: List<WireRecord>)

    private val http = OkHttpClient.Builder().callTimeout(Duration.ofMinutes(1)).build()

    suspend fun googleClientId(): String? = wire.decodeFromString<Config>(call("GET", "/v1/auth/config")).googleClientId

    suspend fun signIn(idToken: String): Pair<String, Account> =
        wire.decodeFromString<SignedIn>(call("POST", "/v1/auth/google", body = wire.encodeToString(IdToken(idToken)))).let { it.session.token to it.user }

    suspend fun signOut(token: String) { call("POST", "/v1/auth/sign-out", token) }

    suspend fun push(token: String, records: List<WireRecord>): Pushed = wire.decodeFromString(call("POST", "/v1/sync", token, wire.encodeToString(Records(records))))
    suspend fun pull(token: String, since: Long): Pulled = wire.decodeFromString(call("GET", "/v1/sync?since=$since&format=2", token))

    /** False when the server doesn't know the photo, or not any more. */
    suspend fun sendPhoto(token: String, id: String, jpeg: ByteArray): Boolean = exchange("PUT", "/v1/photos/$id", token, jpeg.toRequestBody("image/jpeg".toMediaType()), true) != null
    /** Null when it isn't there. */
    suspend fun photo(token: String, id: String): ByteArray? = exchange("GET", "/v1/photos/$id", token, null, true)

    suspend fun chats(token: String): List<Chat> = wire.decodeFromString(call("GET", "/v1/me/connections", token))
    /** Ends the chat's access at once. */
    suspend fun disconnect(token: String, id: String) { call("DELETE", "/v1/me/connections/$id", token) }

    /** How many whole dreams from the user's agent wait for a decision. */
    suspend fun proposedCount(token: String): Int = wire.decodeFromString<Report>(call("GET", "/v1/dream-proposals/report", token)).total.waiting
    suspend fun proposedDreams(token: String, after: String?): ProposedPage =
        wire.decodeFromString<ProposedPage>(call("GET", "/v1/dream-proposals?limit=100" + after?.let { "&after=$it" }.orEmpty(), token)).checked()
    suspend fun decide(token: String, decisions: Decisions) { call("POST", "/v1/dream-proposals/decisions", token, wire.encodeToString(decisions)) }

    private suspend fun call(method: String, path: String, token: String? = null, body: String? = null): String =
        exchange(method, path, token, if (method == "GET") null else body.orEmpty().toRequestBody("application/json".toMediaType()), false)!!.decodeToString()

    /** The answer, or null when there is nothing there and that is [expected]. */
    private suspend fun exchange(method: String, path: String, token: String?, body: RequestBody?, expected: Boolean): ByteArray? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url + path).method(method, body)
        if (token != null) request.header("Authorization", "Bearer $token")
        val (status, answer) = try {
            http.newCall(request.build()).execute().use { it.code to it.body.bytes() }
        } catch (_: IOException) {
            throw Offline()
        }
        when {
            status in 200..299 -> answer
            status == 404 && expected -> null
            status == 401 && token != null -> throw SignedOut()
            status == 401 -> throw Problem("Serwer nie potwierdził logowania. Spróbuj ponownie.")
            status == 403 -> throw Problem("To konto nie ma dostępu do tego dziennika.")
            status == 409 -> throw Problem("Ten adres należy już do innego konta Google.")
            status == 429 -> throw Problem("Za dużo zapytań naraz. Spróbuj za chwilę.")
            status >= 500 -> throw Problem("Serwer jest chwilowo niedostępny. Spróbuj później.")
            else -> throw Problem("Serwer nie przyjął zapytania ($status). Być może trzeba zaktualizować aplikację.")
        }
    }
}

/** What to tell about [e]; details stay out, as they could quote the journal. */
fun wordsFor(e: Exception) = when (e) {
    is Problem -> e.message!!
    is SerializationException, is IllegalArgumentException -> "Serwer wysłał coś, czego ta wersja aplikacji nie zna. Zaktualizuj aplikację."
    else -> "Coś poszło nie tak. Spróbuj ponownie."
}
