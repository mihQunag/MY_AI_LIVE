package com.myailive.app

import android.content.Context

class Prefs(context: Context) {

    // shortcut: stores API key in app-private SharedPreferences instead of EncryptedSharedPreferences, upgrade before public release
    private val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString(KEY_API_KEY, "") ?: ""
        set(value) = sp.edit().putString(KEY_API_KEY, value.trim()).apply()

    var model: String
        get() = sp.getString(KEY_MODEL, DEFAULT_MODEL)?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL
        set(value) = sp.edit().putString(KEY_MODEL, value.trim().ifBlank { DEFAULT_MODEL }).apply()

    var prompt: String
        get() = sp.getString(KEY_PROMPT, DEFAULT_PROMPT)?.ifBlank { DEFAULT_PROMPT } ?: DEFAULT_PROMPT
        set(value) = sp.edit().putString(KEY_PROMPT, value.trim().ifBlank { DEFAULT_PROMPT }).apply()

    var autoHideSeconds: Int
        get() = sp.getInt(KEY_AUTO_HIDE_SECONDS, DEFAULT_AUTO_HIDE_SECONDS).coerceIn(0, 60)
        set(value) = sp.edit().putInt(KEY_AUTO_HIDE_SECONDS, value.coerceIn(0, 60)).apply()

    var bubbleEnabled: Boolean
        get() = sp.getBoolean(KEY_BUBBLE_ENABLED, true)
        set(value) = sp.edit().putBoolean(KEY_BUBBLE_ENABLED, value).apply()

    var referenceNotes: String
        get() = sp.getString(KEY_REFERENCE_NOTES, "") ?: ""
        set(value) = sp.edit().putString(KEY_REFERENCE_NOTES, value.trim()).apply()

    companion object {
        private const val PREFS_NAME = "my_ai_live_prefs"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_PROMPT = "prompt"
        private const val KEY_AUTO_HIDE_SECONDS = "auto_hide_seconds"
        private const val KEY_BUBBLE_ENABLED = "bubble_enabled"
        private const val KEY_REFERENCE_NOTES = "reference_notes"

        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_AUTO_HIDE_SECONDS = 8
        const val DEFAULT_PROMPT =
            "Đọc câu hỏi đang hiển thị trên màn hình và trả lời thật ngắn gọn trong 1-2 dòng bằng tiếng Việt. Chỉ đưa thẳng đáp án hoặc ý chính, không giải thích dài dòng."
    }
}
