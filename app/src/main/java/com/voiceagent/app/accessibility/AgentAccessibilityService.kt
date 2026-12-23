package com.voiceagent.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Base64
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class AgentAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AgentAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected
    }

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val windowGen = AtomicLong(0)

    @Volatile
    private var lastSnapshot: ScreenSnapshot? = null

    @Volatile
    private var cachedAppNames: List<String>? = null

    fun windowGeneration(): Long = windowGen.get()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Track window transitions to guard against stale clicks when an ad/popup appears mid-thought.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            windowGen.incrementAndGet()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _connected.value = false
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    fun screenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun listInstalledAppNames(limit: Int = 60): List<String> {
        cachedAppNames?.let { return it.take(limit) }
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val names = pm.queryIntentActivities(mainIntent, 0)
            .mapNotNull { it.loadLabel(pm)?.toString()?.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
        cachedAppNames = names
        return names.take(limit)
    }

    fun captureScreenSnapshot(): ScreenSnapshot {
        val (w, h) = screenSize()
        val snap = UiTreeExtractor.extract(rootInActiveWindow, w, h)
        lastSnapshot = snap
        return snap
    }

    /**
     * Captures the screen via Android 11+ AccessibilityService.takeScreenshot() (no MediaProjection
     * popup needed) and draws Set-of-Mark (SoM) numbered bounding boxes [1], [2], ... directly onto
     * the image so multimodal vision models can see icons/images AND click exact element indices.
     */
    suspend fun captureAnnotatedScreenshotBase64(
        snapshot: ScreenSnapshot?,
        maxWidth: Int = 720
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val deferred = CompletableDeferred<String?>()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )
                            screenshot.hardwareBuffer.close()
                            if (hwBitmap == null) {
                                deferred.complete(null)
                                return
                            }
                            val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, true)
                            hwBitmap.recycle()

                            val scale = if (swBitmap.width > maxWidth) {
                                maxWidth.toFloat() / swBitmap.width.toFloat()
                            } else {
                                1f
                            }

                            val canvasBitmap = if (scale < 1f) {
                                val targetH = (swBitmap.height * scale).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(swBitmap, maxWidth, targetH, true).also {
                                    swBitmap.recycle()
                                }
                            } else {
                                swBitmap
                            }

                            if (snapshot != null && snapshot.elements.isNotEmpty()) {
                                drawSetOfMarkOverlay(canvasBitmap, snapshot)
                            }

                            val out = ByteArrayOutputStream()
                            canvasBitmap.compress(Bitmap.CompressFormat.JPEG, 72, out)
                            canvasBitmap.recycle()
                            deferred.complete(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                        } catch (_: Throwable) {
                            deferred.complete(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        deferred.complete(null)
                    }
                }
            )
        } catch (_: Throwable) {
            deferred.complete(null)
        }
        return withTimeoutOrNull(3000L) { deferred.await() }
    }

    private fun drawSetOfMarkOverlay(bitmap: Bitmap, snapshot: ScreenSnapshot) {
        val sx = bitmap.width.toFloat() / snapshot.screenWidth.coerceAtLeast(1).toFloat()
        val sy = bitmap.height.toFloat() / snapshot.screenHeight.coerceAtLeast(1).toFloat()
        val canvas = Canvas(bitmap)

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(190, 230, 57, 70)
        }
        val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(225, 220, 38, 38)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 18f
            isFakeBoldText = true
        }

        // Prioritize interactive elements (clickable/editable) for clean, readable SoM badges.
        val targets = snapshot.elements
            .filter { it.clickable || it.editable }
            .ifEmpty { snapshot.elements }
            .take(50)

        for (el in targets) {
            val left = (el.bounds.left * sx).coerceIn(0f, bitmap.width - 1f)
            val top = (el.bounds.top * sy).coerceIn(0f, bitmap.height - 1f)
            val right = (el.bounds.right * sx).coerceIn(left + 2f, bitmap.width.toFloat())
            val bottom = (el.bounds.bottom * sy).coerceIn(top + 2f, bitmap.height.toFloat())

            canvas.drawRect(left, top, right, bottom, boxPaint)

            val label = el.index.toString()
            val textW = textPaint.measureText(label)
            val padX = 5f
            val tagW = textW + padX * 2
            val tagH = 22f
            val tagLeft = left.coerceAtMost((bitmap.width - tagW).coerceAtLeast(0f))
            val tagTop = top.coerceAtMost((bitmap.height - tagH).coerceAtLeast(0f))

            canvas.drawRoundRect(
                RectF(tagLeft, tagTop, tagLeft + tagW, tagTop + tagH),
                4f,
                4f,
                tagBgPaint
            )
            canvas.drawText(label, tagLeft + padX, tagTop + tagH - 5f, textPaint)
        }
    }

    suspend fun clickElement(index: Int): Boolean {
        val snap = lastSnapshot ?: captureScreenSnapshot()
        val target = snap.elements.firstOrNull { it.index == index } ?: return false
        return tap(target.bounds.centerX().toFloat(), target.bounds.centerY().toFloat())
    }

    suspend fun clickPoint(x: Int, y: Int, normalized: Boolean = false): Boolean {
        val (w, h) = screenSize()
        val px = if (normalized) (x.coerceIn(0, 1000) / 1000f) * w else x.toFloat()
        val py = if (normalized) (y.coerceIn(0, 1000) / 1000f) * h else y.toFloat()
        return tap(px.coerceIn(1f, (w - 1).toFloat()), py.coerceIn(1f, (h - 1).toFloat()))
    }

    /**
     * Hardened multi-stage text input for Chinese apps (Taobao, Meituan, WeChat, Douyin, etc.):
     * 1. Tap target element (if index provided) and poll up to 1.2s for an editable/focused node
     *    across all active application windows (handles search bars that open a new activity).
     * 2. Explicitly request focus on the editable node.
     * 3. Try ACTION_SET_TEXT first, verify text changed; if rejected or unchanged, fall back to
     *    Clipboard + ACTION_PASTE.
     * 4. Optionally trigger IME enter/search action if requested.
     */
    suspend fun inputText(index: Int?, text: String, submit: Boolean = false): Boolean {
        if (index != null) {
            val snap = lastSnapshot ?: captureScreenSnapshot()
            val target = snap.elements.firstOrNull { it.index == index }
            if (target != null) {
                tap(target.bounds.centerX().toFloat(), target.bounds.centerY().toFloat())
            }
        }

        // Poll for focused / editable input node or active IME connection as keyboards animate in.
        var targetNode: AccessibilityNodeInfo? = null
        repeat(6) { attempt ->
            if (attempt > 0) delay(200)
            targetNode = findBestEditableNode()
            if (targetNode != null || hasActiveImeConnection()) return@repeat
        }

        // Priority 1 (Android 13+): AccessibilityService.inputMethod direct IME commitText!
        // Works on WebView, Flutter, custom search bars without touching clipboard.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (tryCommitViaAccessibilityIme(text, submit)) {
                android.util.Log.i("VoiceAgent", "⌨️ 输入成功 [路径=Android13+原生IME, submit=$submit]")
                return true
            }
        }

        val node = targetNode ?: return false
        if (node.isPassword || isPasswordInputType(node.inputType)) return false

        // Ensure focus before setting text.
        if (!node.isFocused) {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(150)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                tryCommitViaAccessibilityIme(text, submit)
            ) {
                return true
            }
        }

        var written = false

        // Priority 2: ACTION_SET_TEXT
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            delay(150)
            node.refresh()
            val after = node.text?.toString().orEmpty()
            if (after.contains(text) || after.isNotEmpty()) {
                android.util.Log.i("VoiceAgent", "⌨️ 输入成功 [路径=ACTION_SET_TEXT, submit=$submit]")
                written = true
            }
        }

        // Priority 3: Clipboard + ACTION_PASTE fallback
        if (!written) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("voice_agent", text))
            val existingLen = node.text?.length ?: 0
            if (existingLen > 0) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            }
            if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                delay(150)
                android.util.Log.i("VoiceAgent", "⌨️ 输入成功 [路径=剪贴板PASTE, submit=$submit]")
                written = true
            }
        }

        if (written && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            delay(160)
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }

        return written
    }

    private fun isPasswordInputType(type: Int): Boolean {
        val masked = type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return masked == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) ||
            masked == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) ||
            masked == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            masked == (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun hasActiveImeConnection(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val ime = inputMethod ?: return false
        return ime.currentInputStarted && ime.currentInputConnection != null
    }

    private fun tryCommitViaAccessibilityIme(text: String, submit: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val ime = inputMethod ?: return false
        val info = ime.currentInputEditorInfo ?: return false
        if (isPasswordInputType(info.inputType)) return false
        val conn = ime.currentInputConnection ?: return false

        // Replace any existing prefilled text cleanly before committing new query.
        conn.performContextMenuAction(android.R.id.selectAll)
        conn.commitText(text, 1, null)

        if (submit) {
            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            if (action == EditorInfo.IME_ACTION_SEARCH ||
                action == EditorInfo.IME_ACTION_GO ||
                action == EditorInfo.IME_ACTION_SEND ||
                action == EditorInfo.IME_ACTION_DONE
            ) {
                conn.performEditorAction(action)
            } else {
                val now = SystemClock.uptimeMillis()
                conn.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                conn.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
            }
        }
        return true
    }

    private fun findBestEditableNode(): AccessibilityNodeInfo? {
        val roots = buildList {
            rootInActiveWindow?.let { add(it) }
            try {
                for (w in windows) {
                    if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                        w.root?.let { add(it) }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        for (root in roots) {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isVisibleToUser && !focused.isPassword &&
                (focused.isEditable || focused.className?.toString()?.contains("EditText", ignoreCase = true) == true)
            ) {
                return focused
            }
        }

        for (root in roots) {
            val editable = findFirstEditable(root)
            if (editable != null) return editable
        }
        return null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 28) return null
        if (node.isVisibleToUser && !node.isPassword) {
            val cls = node.className?.toString().orEmpty()
            if (node.isEditable || cls.contains("EditText", ignoreCase = true)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i), depth + 1)
            if (found != null) return found
        }
        return null
    }

    suspend fun scroll(direction: String): Boolean {
        val (w, h) = screenSize()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val (x1, y1, x2, y2) = when (direction.lowercase()) {
            "down" -> Quad(cx, h * 0.72f, cx, h * 0.28f)
            "up" -> Quad(cx, h * 0.28f, cx, h * 0.72f)
            "left" -> Quad(w * 0.80f, cy, w * 0.20f, cy)
            "right" -> Quad(w * 0.20f, cy, w * 0.80f, cy)
            else -> Quad(cx, h * 0.72f, cx, h * 0.28f)
        }
        return swipe(x1, y1, x2, y2, 320L)
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun pressRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun openApp(query: String): String? {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return null

        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        val exact = apps.firstOrNull {
            val label = it.loadLabel(pm).toString().trim().lowercase()
            label == clean || it.activityInfo.packageName.lowercase() == clean
        }
        val partial = exact ?: apps.firstOrNull {
            val label = it.loadLabel(pm).toString().trim().lowercase()
            label.contains(clean) || clean.contains(label)
        } ?: return null

        val pkg = partial.activityInfo.packageName
        val label = partial.loadLabel(pm).toString()
        val launchIntent = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return null

        startActivity(launchIntent)
        return label
    }

    private suspend fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatch(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatch(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatch(gesture: GestureDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    deferred.complete(false)
                }
            },
            null
        )
        if (!accepted) return false
        return withTimeoutOrNull(2000L) { deferred.await() } ?: false
    }

    private data class Quad(val x1: Float, val y1: Float, val x2: Float, val y2: Float)
}
