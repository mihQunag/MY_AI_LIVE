package com.myailive.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale

object AppUpdater {

    private const val GITHUB_REPO = "mihQunag/MY_AI_LIVE"
    private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    private const val USER_AGENT = "MyAILive-Android"
    private const val UPDATES_DIR = "updates"
    private const val MAX_REDIRECTS = 5
    private const val BUFFER_SIZE = 16 * 1024

    data class UpdateInfo(
        val versionName: String,
        val tagName: String,
        val releaseNotes: String,
        val downloadUrl: String,
        val apkFileName: String,
        val apkSizeBytes: Long
    )

    class DownloadCancelledException : IOException("Đã hủy tải bản cập nhật")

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
                return Result.failure(IOException("Phiên bản $tagName chưa có file APK để tải"))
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

    fun downloadApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
        isCancelled: () -> Boolean
    ): Result<File> {
        val updatesDir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
        val safeName = info.apkFileName
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "MyAILive-${info.versionName}.apk" }
        val targetFile = File(updatesDir, safeName)
        val tempFile = File(updatesDir, "$safeName.tmp")

        var conn: HttpURLConnection? = null
        return try {
            conn = openFollowingRedirects(info.downloadUrl)
            val code = conn.responseCode
            if (code !in 200..299) {
                return Result.failure(IOException("Tải bản cập nhật thất bại (HTTP $code)"))
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
            var downloaded = 0L
            var lastReported = 0L

            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        if (isCancelled()) {
                            throw DownloadCancelledException()
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= 32 * 1024 || (totalBytes > 0 && downloaded >= totalBytes)) {
                            lastReported = downloaded
                            onProgress(downloaded, totalBytes)
                        }
                    }
                    output.flush()
                }
            }

            if (isCancelled()) {
                throw DownloadCancelledException()
            }
            if (downloaded <= 0L) {
                throw IOException("File cập nhật tải về bị rỗng")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            onProgress(downloaded, if (totalBytes > 0) totalBytes else downloaded)
            Result.success(targetFile)
        } catch (e: DownloadCancelledException) {
            tempFile.delete()
            Result.failure(e)
        } catch (_: SocketTimeoutException) {
            tempFile.delete()
            Result.failure(IOException("Quá thời gian tải file cập nhật"))
        } catch (e: IOException) {
            tempFile.delete()
            Result.failure(IOException(e.message ?: "Lỗi khi tải file cập nhật"))
        } finally {
            conn?.disconnect()
        }
    }

    private fun openFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Chuyển hướng tải file không hợp lệ")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("Quá nhiều lần chuyển hướng khi tải file")
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun buildInstallPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )

    fun buildInstallApkIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun cleanupOldApks(context: Context) {
        val dir = File(context.cacheDir, UPDATES_DIR)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".apk") || file.name.endsWith(".tmp"))) {
                file.delete()
            }
        }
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
