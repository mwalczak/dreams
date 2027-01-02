package com.mwalczak.dreams.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Keeps the app up to date from GitHub Releases, as in garden: it looks for a newer build while it is on the screen, and a tap
 * streams the APK straight into Android's installer. Android installs it only when it is signed with the same key. GitHub is told
 * nothing about the user or the journal.
 */
class Updater(
    private val context: Context, private val scope: CoroutineScope, build: Int, private val news: News, private val latestUrl: String, private val newsUrl: (build: Int) -> String = Releases::newsOf,
) {
    private val http = OkHttpClient()
    private val store = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UpdateState(build, later = store.getInt(LATER, 0)))
    val state: StateFlow<UpdateState> = _state

    private var checkedAt: Long? = null
    private var release: Release? = null
    private var installing: Job? = null
    private var session = NONE

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onStatus(intent)
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Looks for a newer build now, and then every few minutes, until cancelled. */
    suspend fun watch() {
        if (_state.value.currentBuild == 0) return
        while (true) {
            // GitHub answers 60 times an hour, so not again when the user only left for a moment.
            val now = SystemClock.elapsedRealtime()
            if (checkedAt?.let { now - it < CHECK_AGAIN_MS } != true) {
                try {
                    look()
                    checkedAt = now
                } catch (_: IOException) {
                    // Without a connection; the next look need not wait.
                }
            }
            delay(CHECK_EVERY_MS)
        }
    }

    /** The newest build, when it is newer than this app. */
    suspend fun look(): Release? = withContext(Dispatchers.IO) {
        if (_state.value.currentBuild == 0) return@withContext null
        val request = Request.Builder().url(latestUrl).header("Accept", "application/vnd.github+json").build()
        val latest = http.newCall(request).execute().use { if (it.isSuccessful) Releases.parse(it.body.string()) else null }
            ?: throw IOException("no release")
        release = latest
        val newer = latest.build > _state.value.currentBuild
        val told = if (!newer) emptyList() else if (_state.value.latestBuild == latest.build && _state.value.news.isNotEmpty()) _state.value.news else newsOf(latest.build)
        _state.update { it.copy(latestBuild = latest.build, news = told) }
        latest.takeIf { newer }
    }

    /** Changes that this version doesn't have; a list that can't be read doesn't stand in the way of the update. */
    private fun newsOf(build: Int): List<NewsEntry> = try {
        http.newCall(Request.Builder().url(newsUrl(build)).build()).execute()
            .use { if (it.isSuccessful) NewsEntry.parse(it.body.string()) else emptyList() }.filter { it.id > news.known }
    } catch (_: IOException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

    /** Because the user asked, so it also says when it fails. */
    fun checkNow() {
        if (_state.value.checking || _state.value.progress != null) return
        _state.update { it.copy(checking = true, message = null) }
        scope.launch {
            val problem = try {
                look()
                null
            } catch (_: IOException) {
                "Nie udało się sprawdzić. Spróbuj ponownie za chwilę."
            }
            _state.update { it.copy(checking = false, message = problem) }
        }
    }

    /** Stops offering this build on the main screens; the next one is offered again. */
    fun later() {
        val build = _state.value.latestBuild
        store.edit { putInt(LATER, build) }
        _state.update { it.copy(later = build) }
    }

    fun install(activity: Activity) {
        val state = _state.value
        val target = release ?: return
        if (!state.available || state.progress != null) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            // Asked once, in the system's settings.
            _state.update { it.copy(message = "Zezwól na instalowanie z tej aplikacji, wróć tu i dotknij „Aktualizuj teraz” jeszcze raz.") }
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${activity.packageName}".toUri()))
            return
        }
        _state.update { it.copy(message = null, progress = 0f) }
        installing = scope.launch(Dispatchers.IO) { download(target) }
    }

    /** Also when Android's own question was left without an answer. */
    fun cancel() {
        installing?.cancel()
        abandon()
        _state.update { it.copy(progress = null, message = null) }
    }

    private fun abandon(id: Int = session) {
        if (id != NONE) runCatching { context.packageManager.packageInstaller.abandonSession(id) }
        if (id == session) session = NONE
    }

    /** Nothing after the user gave up in the meantime: [cancel] can come between any two steps of the download. */
    private fun progressed(to: Float) = _state.update { if (it.progress == null) it else it.copy(progress = to) }

    private fun failed() {
        abandon()
        // Given up in the meantime, it is no news to the user.
        _state.update { if (it.progress == null) it else it.copy(progress = null, message = "Aktualizacja się nie udała. Spróbuj ponownie.") }
    }

    private suspend fun download(target: Release) {
        val installer = context.packageManager.packageInstaller
        var id = NONE
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            if (target.size > 0) params.setSize(target.size)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            id = installer.createSession(params)
            session = id
            installer.openSession(id).use { open ->
                http.newCall(Request.Builder().url(target.apkUrl).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val total = response.body.contentLength().takeIf { it > 0 } ?: target.size
                    open.openWrite(Releases.APK, 0, total).use { out ->
                        val input = response.body.byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buffer)
                            currentCoroutineContext().ensureActive()
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            // Whole percents, so the screen isn't redrawn for every block.
                            if (total > 0) progressed((done * 100 / total).coerceAtMost(100) / 100f)
                        }
                        open.fsync(out)
                    }
                }
                currentCoroutineContext().ensureActive()
                progressed(1f)
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val status = PendingIntent.getBroadcast(context, id, Intent(STATUS).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                open.commit(status.intentSender)
            }
        } catch (e: CancellationException) {
            abandon(id)
            throw e
        } catch (_: Exception) {
            // A cancelled session also fails while it is written to; that is no news to the user.
            currentCoroutineContext().ensureActive()
            failed()
        }
    }

    private fun onStatus(intent: Intent) {
        // An answer about an attempt that was given up.
        if (session == NONE || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, NONE) != session) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else failed()
            }
            // Android closes the app and puts the new version in its place.
            PackageInstaller.STATUS_SUCCESS -> _state.update { it.copy(progress = null) }
            // The user said no: it is offered again.
            PackageInstaller.STATUS_FAILURE_ABORTED -> cancel()
            else -> failed()
        }
    }

    private companion object {
        const val NONE = -1
        const val LATER = "later"
        const val STATUS = "com.mwalczak.dreams.INSTALL_STATUS"
        const val CHECK_EVERY_MS = 5 * 60 * 1000L
        const val CHECK_AGAIN_MS = 60 * 1000L
    }
}
