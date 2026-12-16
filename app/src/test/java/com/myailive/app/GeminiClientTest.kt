package com.myailive.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiClientTest {

    @Test
    fun buildRequestBody_includesThinkingBudgetZeroForGemini25Flash() {
        val raw = GeminiClient.buildRequestBody(
            model = "gemini-2.5-flash",
            prompt = "Trả lời ngắn gọn",
            jpegBase64 = "ZmFrZQ=="
        )
        val json = JSONObject(raw)
        val genConfig = json.getJSONObject("generationConfig")
        assertEquals(0, genConfig.getJSONObject("thinkingConfig").getInt("thinkingBudget"))

        val parts = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("Trả lời ngắn gọn", parts.getJSONObject(0).getString("text"))
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inline_data").getString("mime_type"))
        assertEquals("ZmFrZQ==", parts.getJSONObject(1).getJSONObject("inline_data").getString("data"))
    }

    @Test
    fun buildRequestBody_omitsThinkingConfigForNon25FlashModels() {
        val raw = GeminiClient.buildRequestBody(
            model = "gemini-2.0-flash",
            prompt = "Test",
            jpegBase64 = "ZmFrZQ=="
        )
        val genConfig = JSONObject(raw).getJSONObject("generationConfig")
        assertFalse(genConfig.has("thinkingConfig"))
    }

    @Test
    fun buildRequestBody_includesReferenceTextAndPdfAttachmentsBeforeScreenshot() {
        val raw = GeminiClient.buildRequestBody(
            model = "gemini-3.5-flash-lite",
            prompt = "Trả lời ngắn gọn",
            jpegBase64 = "U0NSRUVO",
            attachments = listOf(
                GeminiClient.Attachment.Text("Đề cương", "Câu 1: Đáp án B"),
                GeminiClient.Attachment.InlineFile("slide.pdf", "application/pdf", "UERGREFUQQ==")
            )
        )
        val parts = JSONObject(raw).getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        // Expected order: ref intro, text doc, pdf label, pdf inline_data, user prompt, screenshot inline_data
        assertEquals(6, parts.length())
        assertTrue(parts.getJSONObject(0).getString("text").contains("tài liệu tham khảo"))
        assertTrue(parts.getJSONObject(1).getString("text").contains("Câu 1: Đáp án B"))
        assertEquals("application/pdf", parts.getJSONObject(3).getJSONObject("inline_data").getString("mime_type"))
        assertEquals("UERGREFUQQ==", parts.getJSONObject(3).getJSONObject("inline_data").getString("data"))
        assertEquals("Trả lời ngắn gọn", parts.getJSONObject(4).getString("text"))
        assertEquals("U0NSRUVO", parts.getJSONObject(5).getJSONObject("inline_data").getString("data"))
    }

    @Test
    fun parseAnswerText_extractsTextAndSkipsThoughtParts() {
        val response = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "thought": true, "text": "suy nghĩ nội bộ..." },
                      { "text": "Đáp án: C. Hà Nội\n\n\n(Thủ đô Việt Nam)" }
                    ]
                  },
                  "finishReason": "STOP"
                }
              ]
            }
        """.trimIndent()

        val result = GeminiClient.parseAnswerText(response)
        assertTrue(result.isSuccess)
        assertEquals("Đáp án: C. Hà Nội\n(Thủ đô Việt Nam)", result.getOrNull())
    }

    @Test
    fun parseAnswerText_handlesBlockedPrompt() {
        val response = """{"promptFeedback": {"blockReason": "SAFETY"}}"""
        val result = GeminiClient.parseAnswerText(response)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("SAFETY"))
    }

    @Test
    fun askAboutImage_rejectsMissingKeyAndInvalidModel() {
        val missingKey = GeminiClient.askAboutImage("", "gemini-2.5-flash", "Hi", "AA==")
        assertTrue(missingKey.isFailure)

        val badModel = GeminiClient.askAboutImage("AIza123", "../evil", "Hi", "AA==")
        assertTrue(badModel.isFailure)
    }

    @Test
    fun formatHttpError_mapsCommonStatusCodes() {
        assertEquals("Sai API Key hoặc không có quyền", GeminiClient.formatHttpError(403, "{}"))
        assertEquals("Vượt giới hạn tốc độ, đợi vài giây", GeminiClient.formatHttpError(429, "{}"))
        assertEquals(
            "API Key không hợp lệ",
            GeminiClient.formatHttpError(400, """{"error":{"message":"API key not valid."}}""")
        )
    }

    @Test
    fun shouldRetry_retriesOnlyOn503WithinRetryLimit() {
        assertTrue(GeminiClient.shouldRetry(503, 0))
        assertTrue(GeminiClient.shouldRetry(503, 1))
        assertFalse(GeminiClient.shouldRetry(503, 2))
        assertFalse(GeminiClient.shouldRetry(429, 0))
        assertFalse(GeminiClient.shouldRetry(400, 0))
    }
}
