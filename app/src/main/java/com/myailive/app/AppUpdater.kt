package com.myailive.app

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale

object AppUpdater {

    private const val GITHUB_REPO = "mihQunag/MY_AI_LIVE"
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    private const val USER_AGENT = "MyAILive-Android"

    data class UpdateInfo(
        val versionName: String,
        val tagName: String,
        val releaseNotes: String,
        val downloadUrl: String,
        val apkFileName: String,
        val apkSizeBytes: Long
    )

    fun checkForUpdate(
        currentVersion: String,
        apiUrl: String = LATEST_RELEASE_URL
    ): Result<UpdateInfo?> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code == 404) {
                return Result.success(null)
            }
            if (code !in 200..299) {
                return Result.failure(IOException("Không kiểm tra được cập nhật (HTTP $code)"))
            }
            parseLatestRelease(body, currentVersion)
        } catch (_: SocketTimeoutException) {
            Result.failure(IOException("Quá thời gian kết nối máy chủ cập nhật"))
        } catch (e: IOException) {
            Result.failure(IOException("Lỗi mạng khi kiểm tra cập nhật: ${e.message ?: "không xác định"}"))
        } catch (e: Exception) {
            Result.failure(IOException("Lỗi kiểm tra cập nhật: ${e.message ?: "không xác định"}"))
        } finally {
            conn?.disconnect()
        }
    }

    internal fun parseLatestRelease(jsonText: String, currentVersion: String): Result<UpdateInfo?> {
        return try {
            val json = JSONObject(jsonText)
            if (json.optBoolean("draft", false)) {
                return Result.success(null)
            }
            val tagName = json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) {
                return Result.failure(IOException("Dữ liệu bản phát hành không hợp lệ"))
            }
            val remoteVersion = normalizeVersion(tagName)
            if (!isNewerVersion(remoteVersion, currentVersion)) {
                return Result.success(null)
            }

            val assets = json.optJSONArray("assets")
            var downloadUrl = ""
            var apkName = ""
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "").trim()
                    val url = asset.optString("browser_download_url", "").trim()
                    if (name.lowercase(Locale.US).endsWith(".apk") && url.isNotEmpty()) {
                        apkName = name
                        downloadUrl = url
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }

            if (downloadUrl.isEmpty()) {
                return Result.failure(IOException("Phiên bản $tagName chưa có file cập nhật để tải"))
            }

            val notes = formatReleaseNotes(json.optString("body", ""))
            Result.success(
                UpdateInfo(
                    versionName = remoteVersion,
                    tagName = tagName,
                    releaseNotes = notes,
                    downloadUrl = downloadUrl,
                    apkFileName = apkName,
                    apkSizeBytes = apkSize
                )
            )
        } catch (e: Exception) {
            Result.failure(IOException("Không đọc được thông tin cập nhật: ${e.message ?: "lỗi JSON"}"))
        }
    }

    internal fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V")

    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val cleanRemote = normalizeVersion(remote)
        val cleanCurrent = normalizeVersion(current)
        if (cleanRemote.isEmpty()) return false
        if (cleanCurrent.isEmpty()) return true

        val remoteCore = cleanRemote.substringBefore("-")
        val currentCore = cleanCurrent.substringBefore("-")
        val remoteParts = remoteCore.split(".").map { it.toIntOrNull() ?: 0 }
        val currentParts = currentCore.split(".").map { it.toIntOrNull() ?: 0 }

        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }

        val remoteHasPre = cleanRemote.contains("-")
        val currentHasPre = cleanCurrent.contains("-")
        return !remoteHasPre && currentHasPre
    }

    internal fun formatReleaseNotes(raw: String): String {
        val cleaned = raw
            .replace("\r\n", "\n")
            .lines()
            .map { line ->
                line.trimStart('#', ' ')
                    .replace("**", "")
                    .replace("`", "")
                    .trimEnd()
            }
            .filterIndexed { index, line -> line.isNotEmpty() || index > 0 }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return if (cleaned.length > 700) cleaned.take(700).trimEnd() + "…" else cleaned
    }

    fun enqueueDownload(context: Context, info: UpdateInfo): Result<Long> {
        return try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return Result.failure(IOException("Không tìm thấy trình tải xuống của hệ thống"))
            val safeName = info.apkFileName
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .ifBlank { "MyAILive-v${info.versionName}.apk" }

            val request = DownloadManager.Request(Uri.parse(info.downloadUrl))
                .setTitle("Cập nhật My AI Live v${info.versionName}")
                .setDescription("Tải xong chạm vào đây để cập nhật")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)

            val downloadId = dm.enqueue(request)
            Result.success(downloadId)
        } catch (e: Exception) {
            Result.failure(IOException(e.message ?: "Không thể bắt đầu tải cập nhật"))
        }
    }

    fun buildOpenDownloadsIntent(): Intent =
        Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildBrowserDownloadIntent(url: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            "${(bytes / 1024L).coerceAtLeast(1L)} KB"
        }
    }
}
