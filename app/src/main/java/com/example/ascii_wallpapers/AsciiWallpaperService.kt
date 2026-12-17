package com.example.ascii_wallpapers

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import androidx.preference.PreferenceManager

class AsciiWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = AsciiEngine()

    inner class AsciiEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        // У рендерера своё мутабельное состояние (буферы, таблицы, дождь),
        // поэтому у движка обоев собственный экземпляр.
        private val renderer = AsciiRenderer()
        private val paint = Paint().apply {
            color = Color.GREEN
            textSize = 24f
            typeface = Typeface.MONOSPACE
            isAntiAlias = true
            // Дробные позиции символов: ровная сетка и без дрейфа при пакетной отрисовке
            isSubpixelText = true
        }

        private var visible = false
        private var shapeType = "torus"
        private var angleA = 0.0
        private var angleB = 0.0
        private var speedMultiplier = 1.0f
        private var densityMultiplier = 1.0f // Новая переменная
        private var targetFps = 30
        private var frameDelayMs = 1000L / 30
        private var lastFrameNanos = 0L
        private var backgroundColor = ColorPalette.DEFAULT_BACKGROUND
        private var renderStyle = RenderStyle.ASCII

        private val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(this@AsciiWallpaperService)

        private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            loadSettings()
        }

        private val drawRunnable = object : Runnable {
            override fun run() {
                val startNanos = System.nanoTime()
                drawFrame()
                if (visible) {
                    // Вычитаем время отрисовки, чтобы выдержать заданный FPS
                    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                    handler.postDelayed(this, (frameDelayMs - elapsedMs).coerceAtLeast(1L))
                }
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            if (visible) {
                loadSettings()
                lastFrameNanos = 0L
                prefs.registerOnSharedPreferenceChangeListener(prefListener)
                handler.post(drawRunnable)
            } else {
                prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
                handler.removeCallbacks(drawRunnable)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            visible = false
            handler.removeCallbacks(drawRunnable)
        }

        private fun loadSettings() {
            // 1. Фигура
            shapeType = prefs.getString(AppPrefs.SHAPE, AppPrefs.DEFAULT_SHAPE) ?: AppPrefs.DEFAULT_SHAPE

            // 2. Скорость
            val speedVal = prefs.getInt(AppPrefs.SPEED, AppPrefs.DEFAULT_SPEED)
            speedMultiplier = (speedVal / 50f).coerceAtLeast(0.1f)

            // 3. Цвет фигуры и фона (поддерживается старый ключ "color")
            paint.color = AppPrefs.shapeColor(prefs)
            backgroundColor = AppPrefs.backgroundColor(prefs)

            // 3.1 Стиль отрисовки: ASCII или точки
            renderStyle = AppPrefs.renderStyle(prefs)

            // 4. Размер символов
            val sizeVal = prefs.getInt(AppPrefs.SIZE, AppPrefs.DEFAULT_SIZE)
            paint.textSize = sizeVal.toFloat()

            // 5. Плотность сетки (10 по умолчанию = 1.0f); кламп в поддерживаемый
            // диапазон делает AppPrefs.density — тот же источник, что у предпросмотра
            densityMultiplier = AppPrefs.density(prefs)

            // 6. Частота кадров
            val fpsVal = prefs.getInt(AppPrefs.FPS, AppPrefs.DEFAULT_FPS).coerceIn(10, 120)
            targetFps = fpsVal
            frameDelayMs = (1000L / fpsVal).coerceAtLeast(1L)
        }

        private fun drawFrame() {
            val now = System.nanoTime()
            // Время с прошлого кадра — скорость анимации не зависит от FPS
            val deltaSeconds = if (lastFrameNanos == 0L) {
                1f / targetFps
            } else {
                ((now - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
            }
            lastFrameNanos = now

            val holder = surfaceHolder
            var canvas: Canvas? = null
            try {
                canvas = lockCanvasCompat(holder)
                canvas?.let {
                    it.drawColor(backgroundColor)

                    // Передаем densityMultiplier в рендерер
                    when (shapeType) {
                        "sphere" -> renderer.renderSphere(it, paint, angleA, angleB, densityMultiplier, renderStyle)
                        "cube" -> renderer.renderCube(it, paint, angleA, angleB, densityMultiplier, renderStyle)
                        "dna" -> renderer.renderDna(it, paint, angleA, angleB, densityMultiplier, renderStyle)
                        "tree" -> renderer.renderTree(it, paint, angleA, angleB, densityMultiplier, renderStyle)
                        "matrix" -> renderer.renderMatrix(it, paint, angleA, angleB, densityMultiplier, renderStyle, speedMultiplier)
                        else -> renderer.renderTorus(it, paint, angleA, angleB, densityMultiplier, renderStyle)
                    }
                }
            } finally {
                canvas?.let { holder.unlockCanvasAndPost(it) }
            }

            // 0.05 и 0.03 на кадр при 30 FPS -> 1.5 и 0.9 рад/с.
            // Углы берём по модулю ANGLE_WRAP_PERIOD, чтобы не расти бесконечно.
            // Это не просто 2π — см. комментарий в AsciiRenderer (внутренние
            // нецелые множители рендереров иначе давали бы скачок анимации).
            angleA = (angleA + 1.5 * speedMultiplier * deltaSeconds) % AsciiRenderer.ANGLE_WRAP_PERIOD
            angleB = (angleB + 0.9 * speedMultiplier * deltaSeconds) % AsciiRenderer.ANGLE_WRAP_PERIOD
        }

        /**
         * Пытается получить аппаратно-ускоренный canvas: текст и примитивы
         * исполняются через GPU, без софтверного копирования кадра. Если
         * устройство или текущее состояние поверхности его не поддерживает —
         * тихо откатываемся к обычному lockCanvas.
         */
        private fun lockCanvasCompat(holder: SurfaceHolder): Canvas? =
            try {
                holder.lockHardwareCanvas()
            } catch (e: RuntimeException) {
                holder.lockCanvas()
            }
    }
}