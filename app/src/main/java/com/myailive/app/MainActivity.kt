package com.myailive.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var tvStatus: TextView
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etPrompt: EditText
    private lateinit var etAutoHide: EditText
    private lateinit var btnToggleBubble: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = Prefs(this)
        tvStatus = findViewById(R.id.tv_service_status)
        etApiKey = findViewById(R.id.et_api_key)
        etModel = findViewById(R.id.et_model)
        etPrompt = findViewById(R.id.et_prompt)
        etAutoHide = findViewById(R.id.et_auto_hide)
        btnToggleBubble = findViewById(R.id.btn_toggle_bubble)

        etApiKey.setText(prefs.apiKey)
        etModel.setText(prefs.model)
        etPrompt.setText(prefs.prompt)
        etAutoHide.setText(prefs.autoHideSeconds.toString())

        findViewById<Button>(R.id.btn_open_accessibility).setOnClickListener {
            saveSettings()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<TextView>(R.id.tv_reset_prompt).setOnClickListener {
            etPrompt.setText(Prefs.DEFAULT_PROMPT)
        }

        btnToggleBubble.setOnClickListener {
            saveSettings()
            if (!ScreenBubbleService.isServiceRunning()) {
                Toast.makeText(this, "Đã lưu. Hãy bật quyền Trợ năng ở bước 1 trước.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (prefs.apiKey.isBlank()) {
                Toast.makeText(this, "Hãy nhập Gemini API Key trước khi bật bong bóng.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val nextVisible = !ScreenBubbleService.isBubbleVisible()
            ScreenBubbleService.setBubbleVisible(nextVisible)
            refreshStatus()

            if (nextVisible) {
                Toast.makeText(this, "Đã bật bong bóng AI!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ScreenBubbleService.stateListener = { runOnUiThread { refreshStatus() } }
        refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        ScreenBubbleService.stateListener = null
        saveSettings()
    }

    private fun saveSettings() {
        prefs.apiKey = etApiKey.text.toString()
        prefs.model = etModel.text.toString()
        prefs.prompt = etPrompt.text.toString()
        prefs.autoHideSeconds = etAutoHide.text.toString().toIntOrNull() ?: Prefs.DEFAULT_AUTO_HIDE_SECONDS
    }

    private fun refreshStatus() {
        val running = ScreenBubbleService.isServiceRunning()
        val bubbleVisible = ScreenBubbleService.isBubbleVisible()

        if (running) {
            tvStatus.text = "Đã bật"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.status_on))
        } else {
            tvStatus.text = "Chưa bật"
            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.status_off))
        }

        btnToggleBubble.text = when {
            !running -> "Lưu cài đặt"
            bubbleVisible -> "Lưu & Ẩn bong bóng"
            else -> "Lưu & Hiện bong bóng"
        }
    }
}
