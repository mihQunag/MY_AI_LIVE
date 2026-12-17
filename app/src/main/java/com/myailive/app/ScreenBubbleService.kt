package com.myailive.app

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class ScreenBubbleService : AccessibilityService() {

    private lateinit var prefs: Prefs
    private lateinit var documentStore: DocumentStore
    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var bubbleView: View? = null
    private var bubbleIcon: ImageView? = null
    private var bubbleProgress: ProgressBar? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var pillView: TextView? = null
    private var pillParams: WindowManager.LayoutParams? = null

    private var dismissView: TextView? = null

    private var isProcessing = false
    private var isDestroyed = false
    private var snapAnimator: ValueAnimator? = null
    private var hidePillRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        documentStore = DocumentStore(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        instance = this
        if (prefs.bubbleEnabled) {
            showBubble()
        }
        stateListener?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Capture happens strictly on bubble tap; no background event scraping needed.
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hidePill()
        val params = bubbleParams ?: return
        val view = bubbleView ?: return
        val (w, h) = screenSize()
        val size = dp(BUBBLE_SIZE_DP)
        val margin = dp(EDGE_MARGIN_DP)
        params.x = if (params.x + size / 2 > w / 2) w - size - margin else margin
        params.y = params.y.coerceIn(dp(TOP_SAFE_DP), (h - size - dp(BOTTOM_SAFE_DP)).coerceAtLeast(dp(TOP_SAFE_DP)))
        safeUpdateLayout(view, params)
    }

    override fun onDestroy() {
        isDestroyed = true
        removeAllOverlays()
        worker.shutdownNow()
        if (instance === this) {
            instance = null
        }
        stateListener?.invoke()
        super.onDestroy()
    }

    fun showBubble() {
        if (bubbleView != null) return
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_bubble, null)
        bubbleIcon = view.findViewById(R.id.bubble_icon)
        bubbleProgress = view.findViewById(R.id.bubble_progress)

        val (screenW, screenH) = screenSize()
        val sizePx = dp(BUBBLE_SIZE_DP)
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - sizePx - dp(EDGE_MARGIN_DP)
            y = (screenH * 0.28f).roundToInt()
        }

        attachDragAndTapHandler(view, params)
        windowManager.addView(view, params)
        bubbleView = view
        bubbleParams = params
        prefs.bubbleEnabled = true
        stateListener?.invoke()
    }

    fun hideBubble() {
        prefs.bubbleEnabled = false
        removeAllOverlays()
        stateListener?.invoke()
    }

    private fun attachDragAndTapHandler(view: View, params: WindowManager.LayoutParams) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                        hidePill()
                        showDismissTarget()
                    }
                    if (dragging) {
                        val (screenW, screenH) = screenSize()
                        val size = dp(BUBBLE_SIZE_DP)
                        params.x = (startX + dx.roundToInt()).coerceIn(0, (screenW - size).coerceAtLeast(0))
                        params.y = (startY + dy.roundToInt()).coerceIn(
                            dp(TOP_SAFE_DP),
                            (screenH - size - dp(16)).coerceAtLeast(dp(TOP_SAFE_DP))
                        )
                        safeUpdateLayout(view, params)
                        updateDismissHighlight(params.x + size / 2f, params.y + size / 2f)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val overDismiss = dragging && isOverDismissTarget(
                        params.x + dp(BUBBLE_SIZE_DP) / 2f,
                        params.y + dp(BUBBLE_SIZE_DP) / 2f
                    )
                    hideDismissTarget()

                    if (!dragging) {
                        onBubbleTapped()
                    } else if (overDismiss) {
                        hideBubble()
                    } else {
                        snapToNearestEdge(view, params)
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun snapToNearestEdge(view: View, params: WindowManager.LayoutParams) {
        val (screenW, _) = screenSize()
        val size = dp(BUBBLE_SIZE_DP)
        val margin = dp(EDGE_MARGIN_DP)
        val targetX = if (params.x + size / 2 > screenW / 2) {
            screenW - size - margin
        } else {
            margin
        }
        val startX = params.x
        if (abs(targetX - startX) < 2) return

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                safeUpdateLayout(view, params)
            }
            start()
        }
    }

    private fun onBubbleTapped() {
        if (isProcessing) return

        val apiKey = prefs.apiKey
        if (apiKey.isBlank()) {
            showPill("Chưa nhập Gemini API Key trong app", isError = true, autoHideSec = 5)
            return
        }

        val view = bubbleView ?: return
        isProcessing = true
        hidePill()

        // Hide the bubble briefly so SurfaceFlinger renders a clean screenshot without our overlay.
        view.visibility = View.INVISIBLE
        mainHandler.postDelayed({ captureAndAsk(apiKey) }, CAPTURE_HIDE_DELAY_MS)
    }

    private fun captureAndAsk(apiKey: String) {
        val view = bubbleView
        if (isDestroyed || view == null) {
            isProcessing = false
            return
        }

        val model = prefs.model
        val prompt = prefs.prompt
        val referenceNotes = prefs.referenceNotes

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    view.visibility = View.VISIBLE
                    setLoading(true)
                    showPill("Đang đọc...", isError = false, autoHideSec = 0)

                    val hardwareBuffer = screenshot.hardwareBuffer
                    val colorSpace = screenshot.colorSpace
                    val softwareBitmap: Bitmap? = try {
                        val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                        val copy = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        hwBitmap?.recycle()
                        copy
                    } finally {
                        hardwareBuffer.close()
                    }

                    if (softwareBitmap == null) {
                        finishWithError("Không thể xử lý ảnh màn hình")
                        return
                    }

                    worker.execute {
                        val base64 = try {
                            encodeBitmapToJpegBase64(softwareBitmap)
                        } finally {
                            softwareBitmap.recycle()
                        }

                        val attachments = documentStore.loadAttachments(referenceNotes)
                        val result = GeminiClient.askAboutImage(
                            apiKey = apiKey,
                            model = model,
                            prompt = prompt,
                            jpegBase64 = base64,
                            attachments = attachments
                        )

                        mainHandler.post {
                            if (isDestroyed || bubbleView == null) {
                                isProcessing = false
                                return@post
                            }
                            isProcessing = false
                            setLoading(false)
                            result.fold(
                                onSuccess = { answer ->
                                    showPill(answer, isError = false, autoHideSec = prefs.autoHideSeconds)
                                },
                                onFailure = { err ->
                                    showPill(err.message ?: "Có lỗi xảy ra", isError = true, autoHideSec = 6)
                                }
                            )
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    view.visibility = View.VISIBLE
                    val message = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Đợi 1 giây rồi bấm lại"
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "Cần bật lại quyền Trợ năng"
                        CODE_SECURE_WINDOW -> "Ứng dụng này chặn chụp màn hình"
                        else -> "Không chụp được màn hình ($errorCode)"
                    }
                    finishWithError(message)
                }
            }
        )
    }

    private fun finishWithError(message: String) {
        isProcessing = false
        setLoading(false)
        showPill(message, isError = true, autoHideSec = 5)
    }

    private fun setLoading(loading: Boolean) {
        bubbleView?.foreground = getDrawable(
            if (loading) R.drawable.bg_bubble_loading else R.drawable.bg_bubble_ring
        )
        bubbleIcon?.alpha = if (loading) 0.45f else 1f
        bubbleProgress?.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun showPill(text: String, isError: Boolean, autoHideSec: Int) {
        val bParams = bubbleParams ?: return
        hidePillRunnable?.let { mainHandler.removeCallbacks(it) }
        hidePillRunnable = null

        val pill = pillView ?: createPillView().also { pillView = it }
        pill.text = text
        pill.setBackgroundResource(if (isError) R.drawable.bg_answer_pill_error else R.drawable.bg_answer_pill)

        val (screenW, screenH) = screenSize()
        val bubbleSize = dp(BUBBLE_SIZE_DP)
        val gap = dp(8)
        val margin = dp(12)
        val maxPillWidth = (screenW * 0.68f).roundToInt()

        pill.maxWidth = maxPillWidth
        pill.measure(
            View.MeasureSpec.makeMeasureSpec(maxPillWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenH / 2, View.MeasureSpec.AT_MOST)
        )
        val pillW = pill.measuredWidth
        val pillH = pill.measuredHeight

        val bubbleOnRight = (bParams.x + bubbleSize / 2) > (screenW / 2)
        val desiredX = if (bubbleOnRight) {
            bParams.x - pillW - gap
        } else {
            bParams.x + bubbleSize + gap
        }
        val clampedX = desiredX.coerceIn(margin, (screenW - pillW - margin).coerceAtLeast(margin))
        val desiredY = bParams.y + (bubbleSize - pillH) / 2
        val clampedY = desiredY.coerceIn(dp(TOP_SAFE_DP), (screenH - pillH - dp(BOTTOM_SAFE_DP)).coerceAtLeast(dp(TOP_SAFE_DP)))

        val params = pillParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }.also { pillParams = it }

        params.x = clampedX
        params.y = clampedY

        if (pill.parent == null) {
            windowManager.addView(pill, params)
        } else {
            safeUpdateLayout(pill, params)
        }

        if (autoHideSec > 0) {
            val runnable = Runnable { hidePill() }
            hidePillRunnable = runnable
            mainHandler.postDelayed(runnable, autoHideSec * 1000L)
        }
    }

    private fun createPillView(): TextView {
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_answer_pill, null) as TextView
        view.setOnClickListener { hidePill() }
        view.setOnLongClickListener {
            val text = view.text?.toString().orEmpty()
            if (text.isNotBlank() && text != "Đang đọc...") {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("My AI Live", text))
                Toast.makeText(this, "Đã sao chép câu trả lời", Toast.LENGTH_SHORT).show()
            }
            true
        }
        return view
    }

    private fun hidePill() {
        hidePillRunnable?.let { mainHandler.removeCallbacks(it) }
        hidePillRunnable = null
        pillView?.let { safeRemoveView(it) }
        pillView = null
        pillParams = null
    }

    private fun showDismissTarget() {
        if (dismissView != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_dismiss, null) as TextView
        val size = dp(DISMISS_SIZE_DP)
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(DISMISS_BOTTOM_MARGIN_DP)
        }
        windowManager.addView(view, params)
        dismissView = view
    }

    private fun updateDismissHighlight(bubbleCenterX: Float, bubbleCenterY: Float) {
        val active = isOverDismissTarget(bubbleCenterX, bubbleCenterY)
        dismissView?.setBackgroundResource(
            if (active) R.drawable.bg_dismiss_circle_active else R.drawable.bg_dismiss_circle
        )
    }

    private fun isOverDismissTarget(bubbleCenterX: Float, bubbleCenterY: Float): Boolean {
        val (screenW, screenH) = screenSize()
        val targetX = screenW / 2f
        val targetY = screenH - dp(DISMISS_BOTTOM_MARGIN_DP) - dp(DISMISS_SIZE_DP) / 2f
        val distance = hypot((bubbleCenterX - targetX).toDouble(), (bubbleCenterY - targetY).toDouble())
        return distance < dp(DISMISS_HIT_RADIUS_DP)
    }

    private fun hideDismissTarget() {
        dismissView?.let { safeRemoveView(it) }
        dismissView = null
    }

    private fun removeAllOverlays() {
        snapAnimator?.cancel()
        hidePill()
        hideDismissTarget()
        bubbleView?.let { safeRemoveView(it) }
        bubbleView = null
        bubbleIcon = null
        bubbleProgress = null
        bubbleParams = null
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.parent != null) windowManager.updateViewLayout(view, params)
        } catch (_: IllegalArgumentException) {
            // View already detached during shutdown or rotation
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            if (view.parent != null) windowManager.removeView(view)
        } catch (_: IllegalArgumentException) {
            // View already detached
        }
    }

    private fun encodeBitmapToJpegBase64(source: Bitmap): String {
        val maxSide = max(source.width, source.height)
        val bitmapToCompress = if (maxSide > MAX_UPLOAD_DIMENSION) {
            val scale = MAX_UPLOAD_DIMENSION.toFloat() / maxSide.toFloat()
            val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, targetW, targetH, true)
        } else {
            source
        }

        val out = ByteArrayOutputStream()
        try {
            bitmapToCompress.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        } finally {
            if (bitmapToCompress !== source) {
                bitmapToCompress.recycle()
            }
        }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun screenSize(): Pair<Int, Int> {
        val bounds = windowManager.currentWindowMetrics.bounds
        return bounds.width() to bounds.height()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val BUBBLE_SIZE_DP = 56
        private const val EDGE_MARGIN_DP = 10
        private const val TOP_SAFE_DP = 36
        private const val BOTTOM_SAFE_DP = 48
        private const val DISMISS_SIZE_DP = 52
        private const val DISMISS_BOTTOM_MARGIN_DP = 56
        private const val DISMISS_HIT_RADIUS_DP = 76
        private const val CAPTURE_HIDE_DELAY_MS = 120L
        private const val MAX_UPLOAD_DIMENSION = 1280
        private const val JPEG_QUALITY = 75
        private const val CODE_SECURE_WINDOW = 6

        @Volatile
        private var instance: ScreenBubbleService? = null

        var stateListener: (() -> Unit)? = null

        fun isServiceRunning(): Boolean = instance != null

        fun isBubbleVisible(): Boolean = instance?.bubbleView != null

        fun setBubbleVisible(visible: Boolean): Boolean {
            val service = instance ?: return false
            if (visible) service.showBubble() else service.hideBubble()
            return true
        }
    }
}
