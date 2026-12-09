package com.example.update

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val publishedDateLabel: String,
    val directApkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val releasePageUrl: String
) {
    val formattedApkSize: String
        get() {
            if (apkSizeBytes <= 0L) return ""
            val mb = apkSizeBytes / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }

    val bestDownloadUrl: String
        get() = directApkDownloadUrl.ifBlank { releasePageUrl }
}

sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState
    data object Checking : AppUpdateUiState
    data class UpdateAvailable(val info: AppUpdateInfo) : AppUpdateUiState
    data class UpToDate(
        val currentVersion: String,
        val latestInfo: AppUpdateInfo? = null
    ) : AppUpdateUiState
    data class Error(
        val message: String,
        val currentVersion: String
    ) : AppUpdateUiState
}

object AppVersionComparator {
    fun normalizeVersionTag(raw: String): String {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        return cleaned.substringBefore("-").substringBefore("+").trim()
    }

    fun parseSegments(raw: String): List<Int> {
        val normalized = normalizeVersionTag(raw)
        if (normalized.isEmpty()) return emptyList()
        return normalized.split(".").map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    /**
     * Returns true strictly when [latestVersion] is newer than [currentVersion].
     * Examples: ("1.1", "1.1.13") -> true, ("1.1.13", "1.1.13") -> false, ("1.1.13", "1.1.14") -> true.
     */
    fun isNewerVersion(currentVersion: String, latestVersion: String): Boolean {
        val cur = parseSegments(currentVersion)
        val lat = parseSegments(latestVersion)
        if (lat.isEmpty()) return false
        val maxLen = maxOf(cur.size, lat.size)
        for (i in 0 until maxLen) {
            val c = cur.getOrElse(i) { 0 }
            val l = lat.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }
}

class AppUpdateChecker(
    private val repoOwner: String = DEFAULT_REPO_OWNER,
    private val repoName: String = DEFAULT_REPO_NAME
) {
    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        preferDebugApk: Boolean = BuildConfig.DEBUG
    ): AppUpdateUiState = withContext(Dispatchers.IO) {
        val latestUrl = "https://api.github.com/repos/$repoOwner/$repoName/releases/latest"
        val fallbackListUrl = "https://api.github.com/repos/$repoOwner/$repoName/releases?per_page=1"

        try {
            val releaseJson = fetchReleaseJsonObject(latestUrl)
                ?: fetchFirstReleaseFromList(fallbackListUrl)
                ?: return@withContext AppUpdateUiState.Error(
                    message = "Belum ada rilis tersedia atau server tidak merespons. Periksa koneksi internet Anda.",
                    currentVersion = AppVersionComparator.normalizeVersionTag(currentVersion)
                )

            val parsed = parseReleaseJson(
                releaseJson = releaseJson,
                currentVersion = currentVersion,
                preferDebugApk = preferDebugApk
            )
            if (parsed == null) {
                return@withContext AppUpdateUiState.Error(
                    message = "Data versi rilis tidak valid.",
                    currentVersion = AppVersionComparator.normalizeVersionTag(currentVersion)
                )
            }

            if (AppVersionComparator.isNewerVersion(parsed.currentVersion, parsed.latestVersion)) {
                AppUpdateUiState.UpdateAvailable(parsed)
            } else {
                AppUpdateUiState.UpToDate(
                    currentVersion = parsed.currentVersion,
                    latestInfo = parsed
                )
            }
        } catch (e: Exception) {
            AppUpdateUiState.Error(
                message = "Gagal memeriksa pembaruan. Pastikan koneksi internet aktif lalu coba lagi.",
                currentVersion = AppVersionComparator.normalizeVersionTag(currentVersion)
            )
        }
    }

    private fun fetchReleaseJsonObject(url: String): JSONObject? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "GPSMapCameraAndroid/${BuildConfig.VERSION_NAME}")
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val bodyStr = response.body?.string().orEmpty()
            if (bodyStr.isBlank()) return null
            return JSONObject(bodyStr)
        }
    }

    private fun fetchFirstReleaseFromList(url: String): JSONObject? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "GPSMapCameraAndroid/${BuildConfig.VERSION_NAME}")
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val bodyStr = response.body?.string().orEmpty()
            if (bodyStr.isBlank()) return null
            val arr = JSONArray(bodyStr)
            if (arr.length() == 0) return null
            return arr.optJSONObject(0)
        }
    }

    companion object {
        const val DEFAULT_REPO_OWNER = "thosikodyana-ai"
        const val DEFAULT_REPO_NAME = "gps-map-camera-android"

        internal fun parseReleaseJson(
            releaseJson: JSONObject,
            currentVersion: String,
            preferDebugApk: Boolean
        ): AppUpdateInfo? {
            val rawTag = releaseJson.optString("tag_name").trim()
            if (rawTag.isEmpty()) return null

            val normalizedCurrent = AppVersionComparator.normalizeVersionTag(currentVersion)
            val normalizedLatest = AppVersionComparator.normalizeVersionTag(rawTag)
            val title = releaseJson.optString("name").trim().ifBlank { "GPS Map Camera v$normalizedLatest" }
            val body = cleanMarkdownNotes(releaseJson.optString("body"))
            val publishedAt = formatPublishedDate(releaseJson.optString("published_at"))
            val htmlUrl = releaseJson.optString("html_url").trim()

            val assets = releaseJson.optJSONArray("assets")
            val apkAssets = mutableListOf<Triple<String, String, Long>>()
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    val downloadUrl = asset.optString("browser_download_url").trim()
                    val size = asset.optLong("size", 0L)
                    if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotBlank()) {
                        apkAssets.add(Triple(name, downloadUrl, size))
                    }
                }
            }

            val selectedAsset = if (preferDebugApk) {
                apkAssets.firstOrNull { it.first.contains("debug", ignoreCase = true) }
                    ?: apkAssets.firstOrNull()
            } else {
                apkAssets.firstOrNull { it.first.contains("release", ignoreCase = true) }
                    ?: apkAssets.firstOrNull()
            }

            return AppUpdateInfo(
                currentVersion = normalizedCurrent,
                latestVersion = normalizedLatest,
                releaseTitle = title,
                releaseNotes = body,
                publishedDateLabel = publishedAt,
                directApkDownloadUrl = selectedAsset?.second.orEmpty(),
                apkFileName = selectedAsset?.first.orEmpty(),
                apkSizeBytes = selectedAsset?.third ?: 0L,
                releasePageUrl = htmlUrl
            )
        }

        private fun cleanMarkdownNotes(raw: String): String {
            return raw.lines()
                .map { line ->
                    line.trim()
                        .removePrefix("### ")
                        .removePrefix("## ")
                        .removePrefix("# ")
                        .replace("**", "")
                        .replace("`", "")
                }
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }

        private fun formatPublishedDate(isoDate: String): String {
            if (isoDate.isBlank()) return ""
            return runCatching {
                val inputFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = inputFmt.parse(isoDate) ?: return ""
                val outputFmt = SimpleDateFormat("dd MMM yyyy, HH:mm 'WIB'", Locale.forLanguageTag("id-ID")).apply {
                    timeZone = TimeZone.getTimeZone("Asia/Jakarta")
                }
                outputFmt.format(parsed)
            }.getOrDefault("")
        }
    }
}
