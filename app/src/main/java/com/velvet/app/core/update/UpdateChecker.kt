package com.velvet.app.core.update

import com.velvet.app.BuildConfig
import com.velvet.app.core.data.repo.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional in-app update check. Off until you set an "update URL" in Settings → About: a
 * small JSON file on your own website, e.g.
 * {"versionCode": 42, "versionName": "1.0.42", "url": "https://your.site/velvet-1.0.42.apk", "notes": "..."}
 * Only that file is fetched (no chat data). At most once a day.
 */
@Singleton
class UpdateChecker @Inject constructor(private val settings: SettingsRepository) {
    @Serializable
    data class UpdateInfo(val versionCode: Int, val versionName: String = "", val url: String, val notes: String = "")

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun check(force: Boolean = false): UpdateInfo? = withContext(Dispatchers.IO) {
        val s = settings.current()
        if (s.updateUrl.isBlank() || !s.updateUrl.startsWith("https://")) return@withContext null
        if (!force && System.currentTimeMillis() - s.lastUpdateCheck < 24 * 3_600_000L) return@withContext null
        settings.setLastUpdateCheck(System.currentTimeMillis())
        runCatching {
            val c = URL(s.updateUrl).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "Velvet-Android")
            val info = c.inputStream.bufferedReader().use { json.decodeFromString(UpdateInfo.serializer(), it.readText()) }
            info.takeIf { it.versionCode > BuildConfig.VERSION_CODE && it.url.startsWith("https://") }
        }.getOrNull()
    }
}
