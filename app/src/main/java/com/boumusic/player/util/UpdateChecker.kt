package com.boumusic.player.util

import com.boumusic.player.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ReleaseUpdateInfo(
    val versionTag: String,
    val title: String,
    val notes: String,
    val releasePageUrl: String,
    val apkDownloadUrl: String?
)

object UpdateChecker {

    private const val LATEST_RELEASE_API = "https://api.github.com/repos/bouet21/Boumusic-mobile/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    internal fun isNewerVersion(remoteTag: String, currentVersion: String = BuildConfig.VERSION_NAME): Boolean {
        val rParts = remoteTag.trim().removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = currentVersion.trim().removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    suspend fun checkForUpdates(currentVersion: String = BuildConfig.VERSION_NAME): Result<ReleaseUpdateInfo?> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Boumusic-Android/$currentVersion")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful || resp.body == null) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code} al comprobar actualizaciones"))
                }
                val json = JSONObject(resp.body!!.string())
                val tag = json.optString("tag_name", "").trim()
                if (tag.isBlank() || !isNewerVersion(tag, currentVersion)) {
                    return@withContext Result.success(null)
                }

                val assets = json.optJSONArray("assets")
                var bestApkUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val name = a.optString("name", "").lowercase()
                        val dlUrl = a.optString("browser_download_url", "")
                        if (name == "boumusic.apk") {
                            bestApkUrl = dlUrl
                            break
                        } else if (name.endsWith(".apk") && !name.contains("debug") && bestApkUrl == null) {
                            bestApkUrl = dlUrl
                        }
                    }
                }

                Result.success(
                    ReleaseUpdateInfo(
                        versionTag = tag,
                        title = json.optString("name", "Boumusic Mobile $tag"),
                        notes = json.optString("body", ""),
                        releasePageUrl = json.optString("html_url", "https://github.com/bouet21/Boumusic-mobile/releases/latest"),
                        apkDownloadUrl = bestApkUrl
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
