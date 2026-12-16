package com.myailive.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var documentStore: DocumentStore
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private lateinit var tvStatus: TextView
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etPrompt: EditText
    private lateinit var etAutoHide: EditText
    private lateinit var etReferenceNotes: EditText
    private lateinit var tvDocsSummary: TextView
    private lateinit var btnClearDocs: Button
    private lateinit var docsListContainer: LinearLayout
    private lateinit var btnToggleBubble: Button

    private val pickDocumentsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importDocuments(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = Prefs(this)
        documentStore = DocumentStore(this)
        tvStatus = findViewById(R.id.tv_service_status)
        etApiKey = findViewById(R.id.et_api_key)
        etModel = findViewById(R.id.et_model)
        etPrompt = findViewById(R.id.et_prompt)
        etAutoHide = findViewById(R.id.et_auto_hide)
        etReferenceNotes = findViewById(R.id.et_reference_notes)
        tvDocsSummary = findViewById(R.id.tv_docs_summary)
        btnClearDocs = findViewById(R.id.btn_clear_docs)
        docsListContainer = findViewById(R.id.docs_list_container)
        btnToggleBubble = findViewById(R.id.btn_toggle_bubble)

        etApiKey.setText(prefs.apiKey)
        etModel.setText(prefs.model)
        etPrompt.setText(prefs.prompt)
        etAutoHide.setText(prefs.autoHideSeconds.toString())
        etReferenceNotes.setText(prefs.referenceNotes)

        findViewById<Button>(R.id.btn_open_accessibility).setOnClickListener {
            saveSettings()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<TextView>(R.id.tv_reset_prompt).setOnClickListener {
            etPrompt.setText(Prefs.DEFAULT_PROMPT)
        }

        findViewById<Button>(R.id.btn_add_docs).setOnClickListener {
            saveSettings()
            pickDocumentsLauncher.launch(arrayOf("*/*"))
        }

        btnClearDocs.setOnClickListener {
            documentStore.clearAll()
            renderDocsList()
            Toast.makeText(this, "Đã xóa toàn bộ file tài liệu", Toast.LENGTH_SHORT).show()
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

        renderDocsList()
    }

    override fun onResume() {
        super.onResume()
        ScreenBubbleService.stateListener = { runOnUiThread { refreshStatus() } }
        refreshStatus()
        renderDocsList()
    }

    override fun onPause() {
        super.onPause()
        ScreenBubbleService.stateListener = null
        saveSettings()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun importDocuments(uris: List<Uri>) {
        ioExecutor.execute {
            var added = 0
            var lastError: String? = null
            for (uri in uris) {
                documentStore.importUri(uri).fold(
                    onSuccess = { added++ },
                    onFailure = { err -> lastError = err.message }
                )
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderDocsList()
                val msg = when {
                    added > 0 && lastError != null -> "Đã thêm $added file (1 số file lỗi: $lastError)"
                    added > 0 -> "Đã thêm $added tài liệu tham khảo"
                    else -> lastError ?: "Không thể nhập tài liệu"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun renderDocsList() {
        val docs = documentStore.listDocs()
        val totalBytes = docs.sumOf { it.sizeBytes }
        tvDocsSummary.text = if (docs.isEmpty()) {
            "0 file"
        } else {
            "${docs.size} file • ${DocumentStore.formatSize(totalBytes)}"
        }
        btnClearDocs.visibility = if (docs.isEmpty()) View.GONE else View.VISIBLE

        docsListContainer.removeAllViews()
        for (doc in docs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_input)
                val padH = dp(10)
                val padV = dp(8)
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }

            val label = TextView(this).apply {
                text = "${doc.name} (${DocumentStore.formatSize(doc.sizeBytes)})"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val removeBtn = TextView(this).apply {
                text = "✕"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.danger))
                textSize = 15f
                setPadding(dp(10), dp(2), dp(4), dp(2))
                setOnClickListener {
                    documentStore.removeDoc(doc.id)
                    renderDocsList()
                }
            }

            row.addView(label)
            row.addView(removeBtn)
            docsListContainer.addView(row)
        }
    }

    private fun saveSettings() {
        prefs.apiKey = etApiKey.text.toString()
        prefs.model = etModel.text.toString()
        prefs.prompt = etPrompt.text.toString()
        prefs.autoHideSeconds = etAutoHide.text.toString().toIntOrNull() ?: Prefs.DEFAULT_AUTO_HIDE_SECONDS
        prefs.referenceNotes = etReferenceNotes.text.toString()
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
