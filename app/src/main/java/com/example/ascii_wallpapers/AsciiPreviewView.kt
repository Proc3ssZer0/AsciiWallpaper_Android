package com.example.ascii_wallpapers

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.preference.PreferenceManager

/**
 * Небольшой живой предпросмотр обоев. Рисует ту же фигуру тем же рендерером,
 * что и сервис, но с ограничением до 60 FPS и уменьшенной плотностью.
 */
class AsciiPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    private val paint = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = true
        isSubpixelText = true
    }

    private var shape = AppPrefs.DEFAULT_SHAPE
    private var speedMultiplier = 1f
    private var densityMultiplier = 1f
    private var shapeColor = ColorPalette.DEFAULT_SHAPE
    private var backgroundColor = ColorPalette.DEFAULT_BACKGROUND
    private var targetFps = 30
    private var renderStyle = RenderStyle.ASCII

    private var angleA = 0.0
    private var angleB = 0.0
    private var lastFrameNanos = 0L
    private var running = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return

            if (lastFrameNanos == 0L) {
                lastFrameNanos = frameTimeNanos
            } else {
                val elapsed = frameTimeNanos - lastFrameNanos
                val frameDelay = 1_000_000_000L / targetFps
                if (elapsed >= frameDelay) {
                    val dt = (elapsed / 1_000_000_000.0).coerceAtMost(0.1)
                    lastFrameNanos = frameTimeNanos
                    angleA += 1.5 * speedMultiplier * dt
                    angleB += 0.9 * speedMultiplier * dt
                    invalidate()
                }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun reload() {
        shape = prefs.getString(AppPrefs.SHAPE, AppPrefs.DEFAULT_SHAPE) ?: AppPrefs.DEFAULT_SHAPE
        speedMultiplier = (prefs.getInt(AppPrefs.SPEED, AppPrefs.DEFAULT_SPEED) / 50f)
            .coerceAtLeast(0.1f)
        densityMultiplier = (prefs.getInt(AppPrefs.DENSITY, AppPrefs.DEFAULT_DENSITY) / 10f)
            .coerceIn(0.5f, 2f)
        shapeColor = AppPrefs.shapeColor(prefs)
        backgroundColor = AppPrefs.backgroundColor(prefs)
        targetFps = prefs.getInt(AppPrefs.FPS, AppPrefs.DEFAULT_FPS).coerceIn(15, 60)
        renderStyle = AppPrefs.renderStyle(prefs)
        invalidate()
    }

    fun start() {
        reload()
        if (running) return
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return

        canvas.drawColor(backgroundColor)
        paint.color = shapeColor
        // Размер подгоняем под ширину карточки, чтобы фигура выглядела как на экране
        paint.textSize = (width / 34f).coerceIn(6f, 40f)

        when (shape) {
            "sphere" -> AsciiRenderer.renderSphere(canvas, paint, angleA, angleB, densityMultiplier, renderStyle)
            "cube" -> AsciiRenderer.renderCube(canvas, paint, angleA, angleB, densityMultiplier, renderStyle)
            "dna" -> AsciiRenderer.renderDna(canvas, paint, angleA, angleB, densityMultiplier, renderStyle)
            "tree" -> AsciiRenderer.renderTree(canvas, paint, angleA, angleB, densityMultiplier, renderStyle)
            else -> AsciiRenderer.renderTorus(canvas, paint, angleA, angleB, densityMultiplier, renderStyle)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) start()
        } else {
            stop()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) start()
        } else {
            stop()
        }
    }
}
