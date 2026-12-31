package com.mwalczak.dreams

import android.Manifest
import android.app.NotificationManager
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mwalczak.dreams.update.Release
import com.mwalczak.dreams.update.Releases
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
                "/apk" -> MockResponse.Builder().code(apkStatus).body("invented!").build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }

    override val build get() = 5
    override val latestReleaseUrl get() = web.url("/latest").toString()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "pl-w400dp-h860dp-xhdpi", application = ReleasedApp::class)
class UpdateTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()
    private val app get() = screen.activity.application as ReleasedApp
    private val shown get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    private fun await(text: String) = screen.waitUntil(10_000) { screen.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun touch(text: String) = screen.onNode(hasText(text) and hasClickAction()).performClick()
    private fun picture(name: String) {
        screen.waitForIdle()
        val shot = screen.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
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
    fun `it looks for new versions also when closed`() = screen.waitUntil(10_000) {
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
        await("Jest nowa wersja aplikacji.")
        picture("23-aktualizacja-logowanie")
        touch("Zobacz na wymyślonych snach")
        await("Zapisz sen")
        assertEquals(Manifest.permission.POST_NOTIFICATIONS, shadowOf(screen.activity).lastRequestedPermission.requestedPermissions.single())
        picture("24-aktualizacja")

        // First Android has to let the app install.
        touch("Aktualizuj")
        await("Zezwól na instalowanie")
        assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(app).nextStartedActivity.action)
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        app.apkStatus = 500
        touch("Aktualizuj")
        await("Aktualizacja się nie udała")

        app.apkStatus = 200
        touch("Aktualizuj")
        await("Instaluję nową wersję")
        touch("Anuluj")
        await("Jest nowa wersja aplikacji.")

        touch("Ja")
        await("Ustawienia")
        screen.onNodeWithText("Ustawienia").performScrollTo().performClick()
        await("Wersja aplikacji")
        screen.onNodeWithText("Aktualizuj").performScrollTo()
        picture("25-aktualizacja-ustawienia")
    }
}
