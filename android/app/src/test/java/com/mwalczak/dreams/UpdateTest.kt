package com.mwalczak.dreams

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.drawToBitmap
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mwalczak.dreams.update.News
import com.mwalczak.dreams.update.Release
import com.mwalczak.dreams.update.Releases
import com.mwalczak.dreams.update.UpdateLater
import com.mwalczak.dreams.update.UpdateState
import java.io.File
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val SLOW = 60_000L

/** Build 5 of the app, with a GitHub of its own. */
class ReleasedApp : TestDreamsApp(), Configuration.Provider {
    // Robolectric starts the app before what sets this up on a phone.
    override val workManagerConfiguration get() = Configuration.Builder().build()
    @Volatile var latest = 7
    @Volatile var apkStatus = 200

    init {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.url.encodedPath) {
                "/latest" -> MockResponse.Builder().body("""{"tag_name":"build-$latest","assets":[{"name":"dreams.apk","browser_download_url":"${web.url("/apk")}","size":9}]}""").build()
                "/news/$latest" -> MockResponse.Builder().body("""[{"id":1,"date":"2026-12-31","title":"Stare","items":["Znane"]},{"id":999,"date":"2027-01-02","title":"Zmyślona nowość","items":["Coś wygodniejszego"]}]""").build()
                "/apk" -> MockResponse.Builder().code(apkStatus).body("invented!").build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    override val build get() = 5
    override fun newsUrl(build: Int) = web.url("/news/$build").toString()
    override val latestReleaseUrl get() = web.url("/latest").toString()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "pl-w400dp-h860dp-xhdpi", application = ReleasedApp::class)
class UpdateTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()
    private val app get() = screen.activity.application as ReleasedApp
    private val shown get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    // CI builds the release at the same time, so a step can take long there.
    private fun await(text: String) = try {
        screen.waitUntil(SLOW) { screen.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("„$text” is not shown; ${app.updater.state.value}", e)
    }
    private fun touch(text: String, dialog: Boolean = false) =
        screen.onNode(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog()).let { if (dialog) it else !it }).performClick()
    private fun picture(name: String, window: String? = null) {
        screen.waitForIdle()
        val shot = if (window == null) screen.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        else (screen.onNode(isRoot() and hasAnyDescendant(hasText(window))).fetchSemanticsNode().root as ViewRootForTest).view.rootView.drawToBitmap()
        File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `updates come from releases with our apk`() {
        val asset = """{"name":"dreams.apk","browser_download_url":"https://x/dreams.apk","size":9}"""
        assertEquals(Release(7, "https://x/dreams.apk", 9), Releases.parse("""{"tag_name":"build-7","assets":[$asset]}"""))
        assertNull(Releases.parse("""{"tag_name":"v7","assets":[$asset]}"""))
        assertNull(Releases.parse("""{"tag_name":"build-7","assets":[]}"""))
        assertNull(Releases.parse("""{"message":"Not Found"}"""))
        assertFalse(UpdateState(currentBuild = 0, latestBuild = 9).available)
        assertFalse(UpdateState(currentBuild = 9, latestBuild = 9).available)
        assertTrue(UpdateState(currentBuild = 8, latestBuild = 9).available)
    }

    @Test
    fun `it looks for new versions also when closed`() = screen.waitUntil(SLOW) {
        WorkManager.getInstance(app).getWorkInfosForUniqueWork("update").get().singleOrNull()?.state == WorkInfo.State.ENQUEUED
    }

    @Test
    fun `each new version is told once, and only when notifications are allowed`() = runBlocking {
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        manager.setNotificationsEnabled(false)
        app.updateNotice.check()
        assertEquals(0, shown.size)
        manager.setNotificationsEnabled(true)
        app.updateNotice.check()
        assertEquals("Nowa wersja aplikacji: 1.7", shown.single().extras.getString("android.title"))
        app.getSystemService(NotificationManager::class.java).cancelAll()
        app.updateNotice.check()
        assertEquals(0, shown.size)
        app.latest = 8
        app.updateNotice.check()
        assertEquals("Nowa wersja aplikacji: 1.8", shown.single().extras.getString("android.title"))
        app.getSystemService(NotificationManager::class.java).cancelAll()
        app.latest = 5
        app.updateNotice.check()
        assertEquals(0, shown.size)
    }

    @Test
    fun `a new version is offered in the app and downloaded into the installer`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        await("Jest nowa wersja aplikacji: 1.7.")
        picture("23-aktualizacja-logowanie")
        touch("Zobacz na wymyślonych snach")
        await("Zapisz sen")
        assertEquals(Manifest.permission.POST_NOTIFICATIONS, shadowOf(screen.activity).lastRequestedPermission.requestedPermissions.single())
        picture("24-aktualizacja")

        // First Android has to let the app install.
        touch("Aktualizuj teraz")
        await("Zezwól na instalowanie")
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(app).nextStartedActivity.action)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        app.apkStatus = 500
        touch("Aktualizuj teraz")
        await("Aktualizacja się nie udała")

        app.apkStatus = 200
        touch("Aktualizuj teraz")
        await("Instaluję nową wersję")
        touch("Anuluj", dialog = true)
        await("Jest nowa wersja aplikacji: 1.7.")
        // An answer that Android sends about it only now is no news.
        app.sendBroadcast(Intent("com.mwalczak.dreams.INSTALL_STATUS").setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(app.updater.state.value.message)

        // The changes can be read first, and the update put off.
        touch("Zobacz zmiany")
        await("Zmyślona nowość")
        screen.onNodeWithText("Stare").assertDoesNotExist()
        picture("24-zmiany", "Zmyślona nowość")
        touch("Później", dialog = true)
        screen.waitUntil(SLOW) { screen.onAllNodesWithText("Jest nowa wersja", substring = true).fetchSemanticsNodes().isEmpty() }

        touch("Ja")
        await("Ustawienia")
        screen.onNodeWithText("Ustawienia").performScrollTo().performClick()
        await("O aplikacji")
        screen.onNodeWithText("Aktualizuj teraz").performScrollTo()
        picture("25-aktualizacja-ustawienia")
        app.latest = 5
        runBlocking { app.updater.look() }
        await("Masz najnowszą wersję.")
        app.latest = 8
        screen.onNodeWithText("Sprawdź aktualizacje").performScrollTo().performClick()
        await("Jest nowsza wersja: 1.8.")
        screen.onNodeWithText("Historia zmian").performScrollTo().performClick()
        await("Pierwsze wersje")
        picture("25-historia-zmian", "Pierwsze wersje")
    }

    @Test
    fun `the notification shows the changes, updates or puts it off`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        runBlocking { app.updateNotice.check() }
        val actions = shown.single().actions.associate { it.title.toString() to shadowOf(it.actionIntent) }
        assertEquals(setOf("Zobacz zmiany", "Aktualizuj teraz", "Później"), actions.keys)
        await("Zobacz na wymyślonych snach")
        screen.activityRule.scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, actions.getValue("Zobacz zmiany").savedIntent) }
        await("Co zmieni wersja 1.7")
        screen.activityRule.scenario.onActivity { UpdateLater().onReceive(it, actions.getValue("Później").savedIntent) }
        assertEquals(7, app.updater.state.value.later)
        assertFalse(app.updater.state.value.offered)
        app.latest = 8
        runBlocking { app.updater.look() }
        assertTrue(app.updater.state.value.offered)
    }

    @Test
    fun `after an update it says so once`() {
        val info = app.packageManager.getPackageInfo(app.packageName, 0).apply { firstInstallTime = 1_000; lastUpdateTime = 2_000 }
        shadowOf(app.packageManager).installPackage(info)
        app.getSharedPreferences("updates", 0).edit().clear().commit()
        val news = News(app, 5)
        assertTrue(news.updated)
        assertEquals(news.entries.filter { it.id > 1 }, news.unseen())
        news.markSeen()
        assertFalse(News(app, 5).updated)
        assertTrue(News(app, 6).updated)
        assertTrue(News(app, 6).unseen().isEmpty())
        assertFalse(News(app, 0).updated)

        // Nothing is new to someone who has just installed it.
        app.getSharedPreferences("updates", 0).edit().clear().commit()
        shadowOf(app.packageManager).installPackage(info.apply { lastUpdateTime = 1_000 })
        assertFalse(News(app, 5).updated)
    }

    @Test
    fun `the log of changes is in order`() {
        val entries = app.news.entries
        assertEquals((1..entries.size).toList().reversed(), entries.map { it.id })
        assertTrue(entries.all { it.title.isNotBlank() && it.items.isNotEmpty() })
        assertEquals(entries.map { it.day }.sortedDescending(), entries.map { it.day })
    }
}
