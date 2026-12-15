package cz.jonas.bakaplus

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos

class SplashSpinnerSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : SurfaceView(context, attrs, defStyleAttr), SurfaceHolder.Callback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    private val strokePx = 2.6f * density
    private val insetPx = 5f * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        color = 0x24FFFFFF
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = strokePx
        color = Color.WHITE
    }

    private val arcBounds = RectF()
    private val startTimeMs = SystemClock.uptimeMillis()

    @Volatile
    private var surfaceActive = false

    @Volatile
    private var stopRequested = false

    @Volatile
    private var fadeStartMs = -1L

    @Volatile
    private var fadeDurationMs = 100L

    @Volatile
    private var fadeFinishedCallback: (() -> Unit)? = null

    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null
    private var choreographer: Choreographer? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!surfaceActive || stopRequested) return
            val shouldContinue = drawFrame()
            if (shouldContinue && surfaceActive && !stopRequested) {
                choreographer?.postFrameCallback(this)
            }
        }
    }

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.OPAQUE)
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (stopRequested) return
        surfaceActive = true
        val thread = HandlerThread("SplashSpinnerThread", Process.THREAD_PRIORITY_DISPLAY)
        thread.start()
        renderThread = thread
        val handler = Handler(thread.looper)
        renderHandler = handler
        handler.post {
            if (!surfaceActive || stopRequested) return@post
            val c = Choreographer.getInstance()
            choreographer = c
            c.postFrameCallback(frameCallback)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // Bounds computed cleanly in drawFrame from canvas dimensions
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceActive = false
        val handler = renderHandler
        val thread = renderThread
        renderHandler = null
        renderThread = null

        if (handler != null) {
            val latch = CountDownLatch(1)
            val posted = handler.post {
                try {
                    choreographer?.removeFrameCallback(frameCallback)
                } catch (_: Exception) {}
                choreographer = null
                latch.countDown()
            }
            if (posted) {
                try {
                    latch.await(200L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {}
            }
        }
        thread?.quitSafely()
        dispatchFadeCallback()
    }

    private fun drawFrame(): Boolean {
        val currentHolder = holder
        if (!surfaceActive || !currentHolder.surface.isValid) return false

        val canvas: Canvas = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                currentHolder.lockHardwareCanvas()
            } else {
                currentHolder.lockCanvas()
            }
        } catch (_: Exception) {
            try {
                currentHolder.lockCanvas()
            } catch (_: Exception) {
                return false
            }
        } ?: return false

        var finishedFade = false
        try {
            canvas.drawColor(Color.BLACK)

            val now = SystemClock.uptimeMillis()
            var fadeAlpha = 1f
            val fStart = fadeStartMs
            if (fStart >= 0L) {
                val elapsed = (now - fStart).coerceAtLeast(0L)
                val progress = if (fadeDurationMs <= 0L) 1f else (elapsed.toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
                fadeAlpha = 1f - progress
                if (progress >= 1f) {
                    finishedFade = true
                }
            }

            if (fadeAlpha > 0.01f) {
                val w = canvas.width.toFloat()
                val h = canvas.height.toFloat()
                val size = minOf(w, h)
                val left = (w - size) * 0.5f + insetPx
                val top = (h - size) * 0.5f + insetPx
                val right = left + size - insetPx * 2f
                val bottom = top + size - insetPx * 2f
                arcBounds.set(left, top, right, bottom)

                trackPaint.alpha = (0x24 * fadeAlpha).toInt().coerceIn(0, 255)
                arcPaint.alpha = (0xFF * fadeAlpha).toInt().coerceIn(0, 255)

                val totalElapsed = (now - startTimeMs).coerceAtLeast(0L)
                val rotation = ((totalElapsed % 1000L) / 1000f) * 360f
                val phase = ((totalElapsed % 1700L) / 1700f) * (2.0 * PI)
                val breath = ((1.0 - cos(phase)) * 0.5).toFloat()
                val sweep = 48f + breath * (235f - 48f)

                canvas.drawOval(arcBounds, trackPaint)
                canvas.drawArc(arcBounds, rotation - 90f, sweep, false, arcPaint)
            }
        } finally {
            try {
                currentHolder.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {}
        }

        if (finishedFade) {
            stopRequested = true
            surfaceActive = false
            choreographer = null
            dispatchFadeCallback()
            renderThread?.quitSafely()
            renderThread = null
            renderHandler = null
            return false
        }
        return true
    }

    private fun dispatchFadeCallback() {
        val cb = fadeFinishedCallback ?: return
        fadeFinishedCallback = null
        mainHandler.post(cb)
    }

    fun fadeOutAndStop(durationMs: Long = 100L, onFinished: () -> Unit) {
        if (stopRequested || !surfaceActive) {
            stopImmediately()
            mainHandler.post(onFinished)
            return
        }
        fadeDurationMs = durationMs
        fadeFinishedCallback = onFinished
        fadeStartMs = SystemClock.uptimeMillis()
        mainHandler.postDelayed({
            if (fadeFinishedCallback != null) {
                stopImmediately()
                dispatchFadeCallback()
            }
        }, durationMs + 90L)
    }

    fun stopImmediately() {
        stopRequested = true
        surfaceActive = false
        val handler = renderHandler
        val thread = renderThread
        renderHandler = null
        renderThread = null
        handler?.post {
            try {
                choreographer?.removeFrameCallback(frameCallback)
            } catch (_: Exception) {}
            choreographer = null
        }
        thread?.quitSafely()
    }
}
