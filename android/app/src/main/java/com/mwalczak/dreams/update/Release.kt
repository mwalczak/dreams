package com.mwalczak.dreams.update

import com.mwalczak.dreams.data.wire
import kotlinx.serialization.Serializable

/** Whether a newer build is on GitHub, and how installing it is going. */
data class UpdateState(
    /** Build number of this app; 0 for local builds, which never update. */
    val currentBuild: Int,
    /** Build number of the newest release; 0 when unknown. */
    val latestBuild: Int = 0,
    /** 0 to 1 while downloading, and 1 until Android has installed it. */
    val progress: Float? = null,
    /** What the user should know, e.g. after an error. */
    val message: String? = null,
    /** What the newest build changes, the newest first; empty when it has no news or they couldn't be read. */
    val news: List<NewsEntry> = emptyList(),
    /** The build that the user put off. It is no longer offered on the main screens. */
    val later: Int = 0,
    val checking: Boolean = false,
) {
    val available get() = currentBuild > 0 && latestBuild > currentBuild
    val offered get() = available && latestBuild > later
}

data class Release(val build: Int, val apkUrl: String, val size: Long)

object Releases {
    const val LATEST = "https://api.github.com/repos/mwalczak/dreams/releases/latest"
    const val APK = "dreams.apk"

    /** The log of changes as it was in a build. */
    fun newsOf(build: Int) = "https://raw.githubusercontent.com/mwalczak/dreams/build-$build/android/app/src/main/assets/changelog.json"

    @Serializable
    private class Asset(val name: String, val browserDownloadUrl: String, val size: Long = -1)

    @Serializable
    private class Answer(val tagName: String = "", val assets: List<Asset> = emptyList())

    /** Reads GitHub's "latest release" answer; null when it has no APK for us. */
    fun parse(answer: String): Release? {
        val release = runCatching { wire.decodeFromString<Answer>(answer) }.getOrNull() ?: return null
        val build = release.tagName.takeIf { it.startsWith("build-") }?.removePrefix("build-")?.toIntOrNull() ?: return null
        val apk = release.assets.find { it.name == APK } ?: return null
        return Release(build, apk.browserDownloadUrl, apk.size)
    }
}
