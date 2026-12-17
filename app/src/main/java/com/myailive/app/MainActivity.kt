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
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var documentStore: DocumentStore
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val updateExecutor = Executors.newSingleThreadExecutor()
    private val isCheckingUpdate = AtomicBoolean(false)
    private val downloadCancelled = AtomicBoolean(false)
    private var availableUpdate: AppUpdater.UpdateInfo? = null
    private var pendingInstallApk: File? = null
    private var downloadDialog: AlertDialog? = null

    private lateinit var tvAppVersion: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var cardUpdateBanner: LinearLayout
    private lateinit var tvUpdateBanner: TextView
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

    private val installPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val apk = pendingInstallApk
            if (apk != null && apk.exists()) {
                if (AppUpdater.canInstallPackages(this)) {
                    pendingInstallApk = null
                    launchApkInstaller(apk)
                } else {
                    Toast.makeText(
                        this,
                        "Chưa cấp quyền cài ứng dụng. Bạn cần bật \"Cho phép từ nguồn này\" để cập nhật.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = Prefs(this)
        documentStore = DocumentStore(this)
        tvAppVersion = findViewById(R.id.tv_app_version)
        btnCheckUpdate = findViewById(R.id.btn_check_update)
        cardUpdateBanner = findViewById(R.id.card_update_banner)
        tvUpdateBanner = findViewById(R.id.tv_update_banner)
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

        tvAppVersion.text = "v${BuildConfig.VERSION_NAME}"

        etApiKey.setText(prefs.apiKey)
        etModel.setText(prefs.model)
        etPrompt.setText(prefs.prompt)
        etAutoHide.setText(prefs.autoHideSeconds.toString())
        etReferenceNotes.setText(prefs.referenceNotes)

        btnCheckUpdate.setOnClickListener {
            checkForUpdates(manual = true)
        }

        cardUpdateBanner.setOnClickListener {
            availableUpdate?.let { showUpdateDialog(it) }
        }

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
        updateExecutor.execute { AppUpdater.cleanupOldApks(applicationContext) }
        checkForUpdates(manual = false)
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
        downloadCancelled.set(true)
        downloadDialog?.dismiss()
        downloadDialog = null
        ioExecutor.shutdownNow()
        updateExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun checkForUpdates(manual: Boolean) {
        if (!isCheckingUpdate.compareAndSet(false, true)) {
            if (manual) {
                Toast.makeText(this, "Đang kiểm tra cập nhật...", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (manual) {
            btnCheckUpdate.isEnabled = false
            btnCheckUpdate.text = "Đang kiểm tra..."
        }

        updateExecutor.execute {
            val result = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
            runOnUiThread {
                isCheckingUpdate.set(false)
                if (isFinishing || isDestroyed) return@runOnUiThread
                btnCheckUpdate.isEnabled = true
                btnCheckUpdate.text = "Cập nhật"

                result.fold(
                    onSuccess = { info ->
                        if (info != null) {
                            availableUpdate = info
                            tvUpdateBanner.text = "Có bản cập nhật mới v${info.versionName}"
                            cardUpdateBanner.visibility = View.VISIBLE
                            showUpdateDialog(info)
                        } else {
                            availableUpdate = null
                            cardUpdateBanner.visibility = View.GONE
                            if (manual) {
                                Toast.makeText(
                                    this,
                                    "Bạn đang dùng phiên bản mới nhất (v${BuildConfig.VERSION_NAME})",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onFailure = { err ->
                        if (manual) {
                            Toast.makeText(
                                this,
                                err.message ?: "Không kiểm tra được cập nhật",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
            }
        }
    }

    private fun showUpdateDialog(info: AppUpdater.UpdateInfo) {
        val sizeText = AppUpdater.formatSize(info.apkSizeBytes)
        val header = buildString {
            append("Phiên bản mới: v${info.versionName} (hiện tại: v${BuildConfig.VERSION_NAME})")
            if (sizeText.isNotEmpty()) append("\nDung lượng: $sizeText")
            if (info.releaseNotes.isNotBlank()) {
                append("\n\n")
                append(info.releaseNotes)
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Có bản cập nhật mới")
            .setMessage(header)
            .setPositiveButton("Cập nhật ngay") { _, _ ->
                startDownloadAndInstall(info)
            }
            .setNegativeButton("Để sau", null)
            .show()
    }

    private fun startDownloadAndInstall(info: AppUpdater.UpdateInfo) {
        downloadCancelled.set(false)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(22)
            val padV = dp(16)
            setPadding(padH, padV, padH, dp(8))
        }
        val statusText = TextView(this).apply {
            text = "Đang kết nối máy chủ tải bản v${info.versionName}..."
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            textSize = 14f
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        container.addView(statusText)
        container.addView(progressBar)

        downloadDialog?.dismiss()
        downloadDialog = AlertDialog.Builder(this)
            .setTitle("Đang tải cập nhật")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Hủy") { _, _ ->
                downloadCancelled.set(true)
            }
            .create()
            .also { it.show() }

        updateExecutor.execute {
            val result = AppUpdater.downloadApk(
                context = applicationContext,
                info = info,
                onProgress = { downloaded, total ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (total > 0L) {
                            val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            progressBar.isIndeterminate = false
                            progressBar.progress = percent
                            statusText.text =
                                "Đang tải... $percent% (${AppUpdater.formatSize(downloaded)} / ${AppUpdater.formatSize(total)})"
                        } else {
                            progressBar.isIndeterminate = true
                            statusText.text = "Đang tải... ${AppUpdater.formatSize(downloaded)}"
                        }
                    }
                },
                isCancelled = { downloadCancelled.get() }
            )

            runOnUiThread {
                downloadDialog?.dismiss()
                downloadDialog = null
                if (isFinishing || isDestroyed) return@runOnUiThread

                result.fold(
                    onSuccess = { apkFile ->
                        installOrRequestPermission(apkFile)
                    },
                    onFailure = { err ->
                        if (err !is AppUpdater.DownloadCancelledException) {
                            Toast.makeText(
                                this,
                                err.message ?: "Tải bản cập nhật thất bại",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                )
            }
        }
    }

    private fun installOrRequestPermission(apkFile: File) {
        if (AppUpdater.canInstallPackages(this)) {
            launchApkInstaller(apkFile)
            return
        }

        pendingInstallApk = apkFile
        AlertDialog.Builder(this)
            .setTitle("Cấp quyền cài đặt cập nhật")
            .setMessage("Bật \"Cho phép từ nguồn này\" cho My AI Live 1 lần để cập nhật trực tiếp mà không cần tải lại từ trình duyệt.")
            .setPositiveButton("Mở cài đặt") { _, _ ->
                installPermissionLauncher.launch(AppUpdater.buildInstallPermissionIntent(this))
            }
            .setNegativeButton("Để sau", null)
            .show()
    }

    private fun launchApkInstaller(apkFile: File) {
        try {
            saveSettings()
            startActivity(AppUpdater.buildInstallApkIntent(this, apkFile))
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Không thể mở trình cài đặt: ${e.message ?: "lỗi không xác định"}",
                Toast.LENGTH_LONG
            ).show()
        }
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
