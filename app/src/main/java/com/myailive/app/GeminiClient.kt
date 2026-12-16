package com.myailive.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

object GeminiClient {

    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private val MODEL_PATTERN = Regex("^[a-zA-Z0-9._-]+$")

    fun askAboutImage(
        apiKey: String,
        model: String,
        prompt: String,
        jpegBase64: String
    ): Result<String> {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("Chưa nhập Gemini API Key"))
        }
        if (!MODEL_PATTERN.matches(cleanModel)) {
            return Result.failure(IllegalArgumentException("Tên model không hợp lệ"))
        }

        val endpoint = "$BASE_URL/$cleanModel:generateContent"
        val body = buildRequestBody(cleanModel, prompt, jpegBase64)

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-goog-api-key", cleanKey)
            }

            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code in 200..299) {
                parseAnswerText(responseText)
            } else {
                Result.failure(IOException(formatHttpError(code, responseText)))
            }
        } catch (_: SocketTimeoutException) {
            Result.failure(IOException("Quá thời gian chờ phản hồi AI"))
        } catch (e: IOException) {
            Result.failure(IOException("Lỗi kết nối mạng: ${e.message ?: "không xác định"}"))
        } finally {
            conn?.disconnect()
        }
    }

    internal fun buildRequestBody(model: String, prompt: String, jpegBase64: String): String {
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", jpegBase64)
                )
            )

        val generationConfig = JSONObject()
            .put("temperature", 0.2)
            .put("maxOutputTokens", 512)

        // Disable thinking on gemini-2.5-flash so short overlay answers stay under ~1-2s
        if (model.startsWith("gemini-2.5-flash")) {
            generationConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }

        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", generationConfig)
            .toString()
    }

    internal fun parseAnswerText(responseJson: String): Result<String> {
        if (responseJson.isBlank()) {
            return Result.failure(IOException("AI trả về rỗng"))
        }
        return try {
            val root = JSONObject(responseJson)
            root.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { "Lỗi từ Gemini API" }
                return Result.failure(IOException(msg))
            }

            val candidates = root.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                val blockReason = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
                val msg = if (blockReason.isNotBlank()) "Bị chặn: $blockReason" else "Không nhận diện được câu hỏi"
                return Result.failure(IOException(msg))
            }

            val first = candidates.getJSONObject(0)
            val parts = first.optJSONObject("content")?.optJSONArray("parts")
            val sb = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    if (part.optBoolean("thought", false)) continue
                    val text = part.optString("text", "")
                    if (text.isNotEmpty()) sb.append(text)
                }
            }

            val cleaned = sb.toString()
                .trim()
                .replace(Regex("[ \t]+\n"), "\n")
                .replace(Regex("\n{2,}"), "\n")

            if (cleaned.isEmpty()) {
                val finishReason = first.optString("finishReason", "")
                val msg = if (finishReason.isNotBlank() && finishReason != "STOP") {
                    "AI dừng ($finishReason)"
                } else {
                    "Không có câu trả lời"
                }
                Result.failure(IOException(msg))
            } else {
                Result.success(cleaned)
            }
        } catch (_: Exception) {
            Result.failure(IOException("Không đọc được dữ liệu từ AI"))
        }
    }

    internal fun formatHttpError(code: Int, responseJson: String): String {
        val apiMessage = try {
            JSONObject(responseJson).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Exception) {
            ""
        }

        return when (code) {
            400 -> if (apiMessage.contains("API key", ignoreCase = true)) {
                "API Key không hợp lệ"
            } else {
                "Yêu cầu lỗi (400)"
            }
            401, 403 -> "Sai API Key hoặc không có quyền"
            404 -> "Không tìm thấy model đã chọn"
            429 -> "Vượt giới hạn tốc độ, đợi vài giây"
            in 500..599 -> "Máy chủ Gemini đang bận ($code)"
            else -> "Lỗi API ($code)"
        }
    }
}
