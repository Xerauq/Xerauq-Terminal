package com.xerauq.xerauqterminal

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import kotlin.math.roundToInt


internal class GlassLocalBackdrop(
    private val host: View,
    private val secure: Boolean,
    private val cornerDp: Float = 28f,
    private val dimAlpha: Int = 41
) : View(host.context) {
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(secure)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val target = RectF()
    private val location = IntArray(2)

    private data class Frame(val bitmap: Bitmap, val x: Int, val y: Int, val width: Int, val height: Int)

    private var source: Frame? = null
    private var blurred: Frame? = null
    private var capturing = false
    private var busy = false
    private var released = false
    private var radius = 0
    private var renderedRadius = -1
    private var tint = 255
    private var tintColor = Color.rgb(25, 28, 34)
    private var snapshotTheme: TerminalTheme? = null
    private var generation = 0L
    private var refreshPending = false
    private var refreshTask: Runnable? = null
    private var commitObserver: ViewTreeObserver? = null
    private var commitCallback: Runnable? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
    }

    fun update(radiusPx: Int, tintAlpha: Int, color: Int, theme: TerminalTheme) {
        if (released) return
        radius = radiusPx.coerceIn(0, 150)
        tint = tintAlpha.coerceIn(0, 255)
        tintColor = color
        val previousTheme = snapshotTheme
        snapshotTheme = theme

        if (previousTheme != null && previousTheme != theme) refreshSnapshot()
        ready = radius > 0 && blurred != null && !failed
        invalidate()
        ensureBackdrop()
    }

    private fun ensureBackdrop() {
        if (released || radius == 0 || failed || refreshPending) return
        if (source == null) {
            if (!capturing) capture()
        } else {
            scheduleBlur()
        }
    }

    private fun cancelRefresh() {
        refreshTask?.let { main.removeCallbacks(it) }
        refreshTask = null
        if (Build.VERSION.SDK_INT >= 29) {
            val observer = commitObserver
            val callback = commitCallback
            if (observer != null && observer.isAlive && callback != null) {
                observer.unregisterFrameCommitCallback(callback)
            }
        }
        commitObserver = null
        commitCallback = null
    }

    private fun refreshSnapshot() {
        cancelRefresh()
        val token = ++generation
        source = null
        renderedRadius = -1
        capturing = false
        failed = secure

        if (secure || radius == 0) blurred = null
        ready = radius > 0 && blurred != null && !failed
        invalidate()
        if (secure) return
        refreshPending = true
        val root = host.rootView
        val finish = Runnable {
            if (!released && token == generation && refreshPending) {
                cancelRefresh()
                refreshPending = false
                ensureBackdrop()
            }
        }
        refreshTask = finish

        main.postDelayed(finish, 200L)
        root.postOnAnimation {
            if (!released && token == generation && refreshPending) {
                val observer = root.viewTreeObserver
                if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated && observer.isAlive) {
                    val callback = Runnable { main.post(finish) }
                    commitObserver = observer
                    commitCallback = callback
                    observer.registerFrameCommitCallback(callback)
                } else {
                    root.postOnAnimation { main.post(finish) }
                }
                root.invalidate()
            }
        }
    }

    private fun capture() {
        if (secure || released) return
        val token = generation
        val root = host.rootView
        val activity = host.context.findActivity() ?: root.context.findActivity()
        val hostWindow = activity?.window?.takeIf { it.decorView === root }
        val flags = (root.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
        if (flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
            (hostWindow?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0
        ) {
            failCapture()
            return
        }
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0 || !root.isAttachedToWindow) {
            failCapture()
            return
        }
        val pos = IntArray(2)
        root.getLocationOnScreen(pos)

        val scale = minOf(1f, 640f / maxOf(w, h))
        val bitmap = Bitmap.createBitmap(
            (w * scale).roundToInt().coerceAtLeast(1),
            (h * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888
        )
        val frame = Frame(bitmap, pos[0], pos[1], w, h)
        capturing = true
        if (Build.VERSION.SDK_INT >= 26 && hostWindow != null) {
            val inWindow = IntArray(2)
            root.getLocationInWindow(inWindow)
            val rect = Rect(inWindow[0], inWindow[1], inWindow[0] + w, inWindow[1] + h)
            try {
                PixelCopy.request(hostWindow, rect, bitmap, { result ->
                    if (!released && token == generation) {
                        if (result == PixelCopy.SUCCESS) accept(frame)
                        else if (result == PixelCopy.ERROR_SOURCE_INVALID) {
                            // A protected or invalid source must not be captured by another route.
                            failCapture()
                        } else drawHost(root, frame)
                    }
                }, main)
                return
            } catch (_: IllegalArgumentException) {
                // No usable surface yet; ordinary view drawing may still work.
            } catch (_: SecurityException) {
                failCapture()
                return
            }
        }
        drawHost(root, frame)
    }

    private fun failCapture() {
        capturing = false
        failed = true
        source = null
        blurred = null
        ready = false
        invalidate()
    }

    private fun drawHost(root: View, frame: Frame) {
        if (released) return
        val bitmap = frame.bitmap
        try {
            bitmap.eraseColor(tintColor or (0xFF shl 24))
            val canvas = Canvas(bitmap)
            canvas.scale(bitmap.width.toFloat() / frame.width, bitmap.height.toFloat() / frame.height)
            root.draw(canvas)
            accept(frame)
        } catch (_: RuntimeException) {
            failCapture()
        }
    }

    private fun accept(frame: Frame) {
        if (released) return
        capturing = false
        source = frame
        scheduleBlur()
    }

    private fun scheduleBlur() {
        val frame = source ?: return
        val original = frame.bitmap
        val requested = radius
        if (released || busy || failed || refreshPending || requested == 0 || requested == renderedRadius) return
        val token = generation
        busy = true
        val scaledRadius = requested * original.width.toFloat() / frame.width
        worker.execute {
            val result = runCatching {
                val pixels = IntArray(original.width * original.height)
                original.getPixels(pixels, 0, original.width, 0, 0, original.width, original.height)
                val output = GlassBoxBlur.blur(pixels, original.width, original.height, scaledRadius)
                Bitmap.createBitmap(output, original.width, original.height, Bitmap.Config.ARGB_8888)
            }
            main.post {
                if (!released) {
                    busy = false

                    if (token != generation) {
                        ensureBackdrop()
                        return@post
                    }
                    result.onSuccess {
                        blurred = frame.copy(bitmap = it)
                        renderedRadius = requested
                        ready = radius > 0
                        invalidate()
                        scheduleBlur()
                    }.onFailure { failCapture() }
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val frame = blurred ?: return
        if (radius == 0 || !ready) return
        getLocationOnScreen(location)
        val x = (frame.x - location[0]).toFloat()
        val y = (frame.y - location[1]).toFloat()
        target.set(x, y, x + frame.width, y + frame.height)
        val r = cornerDp * resources.displayMetrics.density
        clip.reset()
        clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW)
        val saved = canvas.save()
        canvas.clipPath(clip)

        val mix = GlassStrength.snapshotAlpha(radius)

        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), mix)
        canvas.drawBitmap(frame.bitmap, null, target, paint)
        if (dimAlpha > 0) canvas.drawColor(Color.argb(dimAlpha, 0, 0, 0))
        canvas.restoreToCount(layer)
        canvas.drawColor((tintColor and 0x00FFFFFF) or (tint shl 24))
        canvas.restoreToCount(saved)
    }

    fun release() {
        released = true
        generation++
        refreshPending = false
        cancelRefresh()
        worker.shutdownNow()
        source = null
        blurred = null
        ready = false
    }
}

private fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        val next = context.baseContext
        if (next === context) break
        context = next
    }
    return context as? Activity
}
