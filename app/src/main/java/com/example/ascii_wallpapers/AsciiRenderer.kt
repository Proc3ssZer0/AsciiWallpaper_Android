package com.example.ascii_wallpapers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.util.Arrays

/**
 * ASCII-рендерер: заполняет сетку символов и рисует её на canvas.
 *
 * Держит мутабельное состояние (буферы, тригонометрические таблицы, битмапы
 * ДНК, состояние дождя), поэтому это класс, а не синглтон: у каждого
 * потребителя (обои, предпросмотр) должен быть свой экземпляр. Не потокобезопасен —
 * использовать из одного потока (обычно main).
 */
class AsciiRenderer {
    companion object {
        // Плотность: 1.0 — базовый размер символа, больше — символов больше и они мельче.
        const val MIN_DENSITY = 0.5f
        const val MAX_DENSITY = 3f

        // Период для взятия по модулю накопленных углов анимации (сервис обоев и
        // предпросмотр). Просто 2π здесь НЕ подходит: рендереры умножают угол на
        // нецелые множители (DNA_SPIN_SCALE = 0.235 = 47/200; у ёлки — 0.9, 2.4, 3.1),
        // и при переносе угла через 2π эффективный поворот скачком смещается —
        // получается видимое «мерцание» раз в несколько секунд. При периоде 2π·200
        // каждый такой множитель на стыке даёт целое число оборотов
        // (например, 0.235·400π = 47·2π), поэтому sin/cos непрерывны, а углы
        // при этом остаются ограниченными. Если добавите новый множитель —
        // он должен быть кратен 1/200.
        val ANGLE_WRAP_PERIOD = 2.0 * Math.PI * 200

        // --- ДНК: константы сцены ---
        private const val DNA_CAMERA_DISTANCE = 7f
        private const val DNA_HEIGHT = 5.05f
        private const val DNA_RADIUS = 0.725f
        private const val DNA_TURNS = 4.6f
        private const val DNA_BACKBONE_SEGMENTS = 190
        private const val DNA_RUNG_COUNT = 42
        private const val DNA_DIAGONAL_DEGREES = -33f
        private const val DNA_DIAGONAL_ZOOM = 1.22f
        private const val DNA_DEPTH_FLOOR = 0.78f
        // Референс крутит спираль на ~12°/с при своей базовой скорости. У нас
        // angleB на базовой скорости — 0.9 рад/с, поэтому масштабируем вращение,
        // чтобы ДНК не «мельтешила» и читалась так же плавно.
        private const val DNA_SPIN_SCALE = 0.235f
        private const val DNA_BACKBONE_CORE_WIDTH = 0.78f
        private const val DNA_BACKBONE_GLOW_WIDTH = 1.75f
        private const val DNA_RUNG_CORE_WIDTH = 0.48f
        private const val DNA_RUNG_GLOW_WIDTH = 1.15f
        private const val DNA_RUNG_BRIGHTNESS = 0.66f
        private const val DNA_SAMPLES_PER_CELL = 3
        // Ограничиваем размер offscreen-сцены, как в референсе: при высокой
        // плотности сетки лишние пиксели почти не видны, но заметно бьют по FPS.
        private const val DNA_MAX_SCENE_WIDTH = 560
        private const val DNA_MAX_SCENE_HEIGHT = 1800
    }

    private val shades = charArrayOf('.', ',', '-', '~', ':', ';', '=', '!', '*', '#', '$', '@')

    // --- Переиспользуемые буферы (не выделяем память каждый кадр) ---
    private var charBuffer = CharArray(0)
    private var depthBuffer = FloatArray(0)
    private var runBuffer = CharArray(256)

    // Буферы точек для стиля DOTS: 8 размеров, координаты копятся отдельно.
    private val dotBuffers = Array(8) { FloatArray(0) }
    private val dotCounts = IntArray(8)

    // --- ДНК: гладкая 3D-сцена, отрисованная в маленький Bitmap и затем
    // отфильтрованная в сетку символов/точек (подход как в референсе).
    // Константы сцены (DNA_*) — в companion object выше. ---
    private val DNA_DEG_TO_RAD = (Math.PI / 180.0).toFloat()
    // LUT «яркость пикселя -> символ»: заменяет Math.sqrt на каждую ячейку
    // сетки таблицей из 256 значений, пересчитанной один раз при старте.
    private val dnaShadeLut = CharArray(256) { lum ->
        if (lum < 8) {
            ' '
        } else {
            val maxIndex = shades.size - 1
            val normalized = Math.sqrt(lum / 255.0)
            shades[(normalized * maxIndex).toInt().coerceIn(0, maxIndex)]
        }
    }

    private class DnaGeometry(
        val starts: FloatArray,
        val ends: FloatArray,
        val rung: BooleanArray,
        val count: Int
    )

    private val dnaGeometry = buildDnaGeometry()
    private val dnaStartX = FloatArray(dnaGeometry.count)
    private val dnaStartY = FloatArray(dnaGeometry.count)
    private val dnaEndX = FloatArray(dnaGeometry.count)
    private val dnaEndY = FloatArray(dnaGeometry.count)
    private val dnaDepths = FloatArray(dnaGeometry.count)
    private val dnaVisible = BooleanArray(dnaGeometry.count)
    private val dnaOrder = IntArray(dnaGeometry.count) { it }

    private var dnaSceneBitmap: Bitmap? = null
    private var dnaSceneCanvas: Canvas? = null
    private var dnaGridBitmap: Bitmap? = null
    private var dnaGridCanvas: Canvas? = null
    private var dnaPixels = IntArray(0)
    private val dnaGridRect = Rect()
    private val dnaScenePaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        isAntiAlias = true
        isDither = true
    }
    private val dnaGridPaint = Paint().apply {
        isFilterBitmap = true
        isAntiAlias = true
        isDither = false
    }

    // --- Кэш cos/sin для колец тора и параллелей сферы ---
    // Таблицы зависят только от шага выборки (он выводится из плотности и
    // фигуры), поэтому при неизменных настройках пересчитывать их каждый
    // кадр не нужно: ключ кэша — пара (количество точек, шаг). Значения
    // хранятся во Float, потому что горячий цикл рендера работает в float.
    private var thetaCos = FloatArray(0)
    private var thetaSin = FloatArray(0)
    private var phiCos = FloatArray(0)
    private var phiSin = FloatArray(0)
    private var trigThetaCount = 0
    private var trigPhiCount = 0
    private var trigThetaStep = 0.0
    private var trigPhiStep = 0.0

    // Предповёрнутые вершины куба (заполняются в renderCube)
    private val cubeRotX = DoubleArray(8)
    private val cubeRotY = DoubleArray(8)
    private val cubeRotZ = DoubleArray(8)

    private val cubeVertices = listOf(
        Triple(-1.5, -1.5, -1.5), Triple(1.5, -1.5, -1.5),
        Triple(1.5, 1.5, -1.5), Triple(-1.5, 1.5, -1.5),
        Triple(-1.5, -1.5, 1.5), Triple(1.5, -1.5, 1.5),
        Triple(1.5, 1.5, 1.5), Triple(-1.5, 1.5, 1.5)
    )
    private val cubeEdges = listOf(
        Pair(0, 1), Pair(1, 2), Pair(2, 3), Pair(3, 0),
        Pair(4, 5), Pair(5, 6), Pair(6, 7), Pair(7, 4),
        Pair(0, 4), Pair(1, 5), Pair(2, 6), Pair(3, 7)
    )

    /**
     * Подготавливает параметры сетки.
     *
     * Плотность уменьшает размер символа (cellWidth/cellHeight), поэтому колонок и строк
     * становится больше, а сами символы — меньше. [projectionScale] компенсирует уменьшение
     * ячейки, чтобы фигура на экране оставалась того же размера.
     */
    private class Grid(
        val cols: Int,
        val rows: Int,
        val cellWidth: Float,
        val cellHeight: Float,
        val projectionScale: Float
    )

    private fun prepareGrid(canvas: Canvas, paint: Paint, density: Float): Grid? {
        val d = density.coerceIn(MIN_DENSITY, MAX_DENSITY)
        val baseTextSize = paint.textSize

        // Плотнее сетка -> мельче символ
        paint.textSize = baseTextSize / d

        val cellWidth = paint.measureText("M")
        val cellHeight = paint.textSize
        val cols = (canvas.width / cellWidth).toInt()
        val rows = (canvas.height / cellHeight).toInt()

        if (cols <= 0 || rows <= 0) {
            paint.textSize = baseTextSize
            return null
        }
        return Grid(cols, rows, cellWidth, cellHeight, d)
    }

    /** Готовит буфер символов: расширяет при необходимости и заполняет пробелами. */
    private fun prepareChars(cols: Int, rows: Int) {
        val size = cols * rows
        if (charBuffer.size < size) charBuffer = CharArray(size)
        Arrays.fill(charBuffer, 0, size, ' ')
    }

    /** Готовит z-буфер (только для 3D-фигур). */
    private fun prepareDepth(cols: Int, rows: Int) {
        val size = cols * rows
        if (depthBuffer.size < size) depthBuffer = FloatArray(size)
        Arrays.fill(depthBuffer, 0, size, 0f)
    }

    /**
     * Гарантирует таблицы cos/sin для заданных шагов. Пересчитывает их только
     * при смене плотности или фигуры (когда шаг/количество точек отличаются
     * от прошлых), поэтому кадры с одинаковыми настройками не тратят время
     * на тригонометрию.
     */
    private fun ensureTrig(thetaCount: Int, phiCount: Int, thetaStep: Double, phiStep: Double) {
        if (thetaCount == trigThetaCount && phiCount == trigPhiCount &&
            thetaStep == trigThetaStep && phiStep == trigPhiStep
        ) {
            return
        }
        if (thetaCos.size < thetaCount) {
            thetaCos = FloatArray(thetaCount)
            thetaSin = FloatArray(thetaCount)
        }
        if (phiCos.size < phiCount) {
            phiCos = FloatArray(phiCount)
            phiSin = FloatArray(phiCount)
        }
        fillTrig(thetaCos, thetaSin, thetaCount, thetaStep)
        fillTrig(phiCos, phiSin, phiCount, phiStep)
        trigThetaCount = thetaCount
        trigPhiCount = phiCount
        trigThetaStep = thetaStep
        trigPhiStep = phiStep
    }

    private fun fillTrig(cosArr: FloatArray, sinArr: FloatArray, count: Int, step: Double) {
        var angle = 0.0
        for (i in 0 until count) {
            cosArr[i] = Math.cos(angle).toFloat()
            sinArr[i] = Math.sin(angle).toFloat()
            angle += step
        }
    }

    // --- 1. ТОР (Бесконечная лента) ---
    fun renderTorus(canvas: Canvas, paint: Paint, angleA: Double, angleB: Double, density: Float, style: RenderStyle = RenderStyle.ASCII) {
        val baseTextSize = paint.textSize
        val grid = prepareGrid(canvas, paint, density) ?: return
        try {
            val cols = grid.cols
            val rows = grid.rows
            val d = grid.projectionScale
            prepareChars(cols, rows)
            prepareDepth(cols, rows)
            val chars = charBuffer
            val zBuffer = depthBuffer

            val R = 2.0f
            val r = 1.0f
            val K2 = 5.0f

            // Шаг выборки поверхности уменьшается вместе с ячейкой,
            // иначе на плотной сетке появляются "дырки".
            val thetaStep = 0.07 / d
            val phiStep = 0.02 / d
            val thetaCount = Math.ceil(2 * Math.PI / thetaStep).toInt()
            val phiCount = Math.ceil(2 * Math.PI / phiStep).toInt()
            ensureTrig(thetaCount, phiCount, thetaStep, phiStep)

            val cosA = Math.cos(angleA).toFloat()
            val sinA = Math.sin(angleA).toFloat()
            val cosB = Math.cos(angleB).toFloat()
            val sinB = Math.sin(angleB).toFloat()

            val halfCols = cols / 2.0f
            val halfRows = rows / 2.0f
            val shadesMax = shades.size - 1

            // Горячий цикл — в float-арифметике: на большинстве CPU заметно
            // дешевле double, а для сетки символов точности хватает с запасом.
            for (ti in 0 until thetaCount) {
                val cosTheta = thetaCos[ti]
                val sinTheta = thetaSin[ti]

                val circleX = R + r * cosTheta
                val circleY = r * sinTheta

                for (pi in 0 until phiCount) {
                    val cosPhi = phiCos[pi]
                    val sinPhi = phiSin[pi]

                    val x = circleX * cosPhi
                    val y = circleY
                    val z = circleX * sinPhi

                    val y1 = y * cosA - z * sinA
                    val z1 = y * sinA + z * cosA
                    val x1 = x * cosB - z1 * sinB
                    val z2 = x * sinB + z1 * cosB

                    val ooz = 1.0f / (z2 + K2)
                    val xp = (halfCols + 25f * ooz * x1 * d).toInt()
                    val yp = (halfRows - 12f * ooz * y1 * d).toInt()

                    if (xp in 0 until cols && yp in 0 until rows) {
                        val idx = yp * cols + xp
                        if (ooz > zBuffer[idx]) {
                            zBuffer[idx] = ooz
                            // Освещение считаем только для видимых точек
                            val L = cosTheta * cosPhi * sinA - cosTheta * sinPhi * cosA * sinB - sinTheta * cosA * cosB
                            val luminance = (L + 1f) / 2f
                            val shadeIndex = (luminance * shadesMax).toInt().coerceIn(0, shadesMax)
                            chars[idx] = shades[shadeIndex]
                        }
                    }
                }
            }
            drawChars(canvas, paint, cols, rows, grid.cellWidth, grid.cellHeight, style)
        } finally {
            paint.textSize = baseTextSize
        }
    }

    // --- 2. СФЕРА ---
    fun renderSphere(canvas: Canvas, paint: Paint, angleA: Double, angleB: Double, density: Float, style: RenderStyle = RenderStyle.ASCII) {
        val baseTextSize = paint.textSize
        val grid = prepareGrid(canvas, paint, density) ?: return
        try {
            val cols = grid.cols
            val rows = grid.rows
            val d = grid.projectionScale
            prepareChars(cols, rows)
            prepareDepth(cols, rows)
            val chars = charBuffer
            val zBuffer = depthBuffer

            val R = 2.0f
            val K2 = 5.0f

            val thetaStep = 0.05 / d
            val phiStep = 0.05 / d
            val thetaCount = Math.ceil(Math.PI / thetaStep).toInt()
            val phiCount = Math.ceil(2 * Math.PI / phiStep).toInt()
            ensureTrig(thetaCount, phiCount, thetaStep, phiStep)

            val cosA = Math.cos(angleA).toFloat()
            val sinA = Math.sin(angleA).toFloat()
            val cosB = Math.cos(angleB).toFloat()
            val sinB = Math.sin(angleB).toFloat()

            val halfCols = cols / 2.0f
            val halfRows = rows / 2.0f
            val shadesMax = shades.size - 1

            // Горячий цикл — в float-арифметике (см. renderTorus).
            for (ti in 0 until thetaCount) {
                val sinTheta = thetaSin[ti]
                val cosTheta = thetaCos[ti]
                val rx = R * sinTheta

                for (pi in 0 until phiCount) {
                    val cosPhi = phiCos[pi]
                    val sinPhi = phiSin[pi]

                    val x = rx * cosPhi
                    val y = R * cosTheta
                    val z = rx * sinPhi

                    val y1 = y * cosA - z * sinA
                    val z1 = y * sinA + z * cosA
                    val x1 = x * cosB - z1 * sinB
                    val z2 = x * sinB + z1 * cosB

                    val ooz = 1.0f / (z2 + K2)
                    val xp = (halfCols + 25f * ooz * x1 * d).toInt()
                    val yp = (halfRows - 12f * ooz * y1 * d).toInt()

                    if (xp in 0 until cols && yp in 0 until rows) {
                        val idx = yp * cols + xp
                        if (ooz > zBuffer[idx]) {
                            zBuffer[idx] = ooz
                            // Освещение считаем только для видимых точек
                            val L = x * sinB + y * cosA * cosB + z * sinA * cosB
                            val luminance = (L + 1f) / 2f
                            val shadeIndex = (luminance * shadesMax).toInt().coerceIn(0, shadesMax)
                            chars[idx] = shades[shadeIndex]
                        }
                    }
                }
            }
            drawChars(canvas, paint, cols, rows, grid.cellWidth, grid.cellHeight, style)
        } finally {
            paint.textSize = baseTextSize
        }
    }

    // --- 3. КУБ (ASCII-каркас: рёбра рисуются символами направления) ---
    //
    // Каждое ребро раскладывается по ячейкам сетки, а символ выбирается по тому,
    // как линия проходит через конкретную ячейку: '-' горизонталь, '|' вертикаль,
    // '/' и '\' диагонали. Поэтому рёбра читаются как непрерывные линии, а не как
    // плотное облако '#', и поворот выглядит заметно плавнее. В углах ставим '+'.
    fun renderCube(canvas: Canvas, paint: Paint, angleA: Double, angleB: Double, density: Float, style: RenderStyle = RenderStyle.ASCII) {
        val baseTextSize = paint.textSize
        val grid = prepareGrid(canvas, paint, density) ?: return
        try {
            val cols = grid.cols
            val rows = grid.rows
            val cellWidth = grid.cellWidth
            val cellHeight = grid.cellHeight
            val d = grid.projectionScale
            prepareChars(cols, rows)
            prepareDepth(cols, rows)
            val chars = charBuffer
            val zBuffer = depthBuffer

            val K2 = 5.0

            val cosA = Math.cos(angleA)
            val sinA = Math.sin(angleA)
            val cosB = Math.cos(angleB)
            val sinB = Math.sin(angleB)

            // Поворачиваем 8 вершин один раз, дальше интерполируем уже повёрнутые точки
            for (i in cubeVertices.indices) {
                val v = cubeVertices[i]
                val x = v.first
                val y = v.second
                val z = v.third

                val y1 = y * cosA - z * sinA
                val z1 = y * sinA + z * cosA
                cubeRotY[i] = y1
                cubeRotX[i] = x * cosB - z1 * sinB
                cubeRotZ[i] = x * sinB + z1 * cosB
            }

            val halfCols = cols / 2.0
            val halfRows = rows / 2.0

            for (edge in cubeEdges) {
                val i1 = edge.first
                val i2 = edge.second
                val x1s = cubeRotX[i1]
                val y1s = cubeRotY[i1]
                val z1s = cubeRotZ[i1]
                val x1e = cubeRotX[i2]
                val y1e = cubeRotY[i2]
                val z1e = cubeRotZ[i2]

                val oozS = 1.0 / (z1s + K2)
                val oozE = 1.0 / (z1e + K2)

                // Проекция ребра в координаты ячеек
                val xs = halfCols + 25.0 * oozS * x1s * d
                val ys = halfRows - 12.0 * oozS * y1s * d
                val xe = halfCols + 25.0 * oozE * x1e * d
                val ye = halfRows - 12.0 * oozE * y1e * d
                val dxc = xe - xs
                val dyc = ye - ys

                // Идём по линии по одной ячейке и выбираем символ по тому,
                // куда линия сдвинулась на этом шаге. Поэтому наклонные рёбра
                // состоят из '-'/'|' с вкраплениями '/' или '\', а не из
                // одного символа на всё ребро — линия выглядит ровнее.
                val steps = Math.ceil(Math.max(Math.abs(dxc), Math.abs(dyc)))
                    .toInt().coerceAtLeast(1)
                var prevX = Math.floor(xs).toInt()
                var prevY = Math.floor(ys).toInt()

                for (i in 1 until steps) {
                    val u = i.toDouble() / steps
                    val xi = Math.floor(xs + dxc * u).toInt()
                    val yi = Math.floor(ys + dyc * u).toInt()
                    if (xi == prevX && yi == prevY) continue

                    val changedX = xi != prevX
                    val changedY = yi != prevY
                    val lineChar = when {
                        changedX && changedY -> if (dxc * dyc > 0) '\\' else '/'
                        changedX -> '-'
                        else -> '|'
                    }
                    prevX = xi
                    prevY = yi

                    if (xi in 0 until cols && yi in 0 until rows) {
                        val idx = yi * cols + xi
                        // Обратная глубина линейна по экранной координате —
                        // этого достаточно для корректного z-теста.
                        val ooz = oozS + (oozE - oozS) * u
                        if (ooz > zBuffer[idx]) {
                            zBuffer[idx] = ooz.toFloat()
                            chars[idx] = lineChar
                        }
                    }
                }
            }

            // Углы куба отмечаем '+', чтобы каркас читался как замкнутая фигура
            for (i in cubeVertices.indices) {
                val ooz = 1.0 / (cubeRotZ[i] + K2)
                val xp = Math.floor(halfCols + 25 * ooz * cubeRotX[i] * d).toInt()
                val yp = Math.floor(halfRows - 12 * ooz * cubeRotY[i] * d).toInt()
                if (xp in 0 until cols && yp in 0 until rows) {
                    chars[yp * cols + xp] = '+'
                }
            }

            drawChars(canvas, paint, cols, rows, cellWidth, cellHeight, style)
        } finally {
            paint.textSize = baseTextSize
        }
    }

    // --- 4. ДНК (гладкая 3D-двойная спираль) ---
    // Две цепочки и перекладины строятся в 3D, сортируются по глубине и рисуются
    // линиями со свечением. Сцена растеризуется в маленький Bitmap с запасом
    // сэмплов на ячейку, затем фильтруется в сетку символов или точек.
    @Suppress("UNUSED_PARAMETER")
    fun renderDna(canvas: Canvas, paint: Paint, angleA: Double, angleB: Double, density: Float, style: RenderStyle = RenderStyle.ASCII) {
        val baseTextSize = paint.textSize
        val grid = prepareGrid(canvas, paint, density) ?: return
        try {
            val cols = grid.cols
            val rows = grid.rows
            prepareChars(cols, rows)
            renderDnaScene(cols, rows, canvas.width, canvas.height, angleB * DNA_SPIN_SCALE)
            drawChars(canvas, paint, cols, rows, grid.cellWidth, grid.cellHeight, style)
        } finally {
            paint.textSize = baseTextSize
        }
    }

    private fun renderDnaScene(cols: Int, rows: Int, viewWidth: Int, viewHeight: Int, spinDegrees: Double) {
        // Ширина сцены привязана к сетке, а высота — к реальному аспекту экрана.
        // Иначе при высоких ячейках спираль визуально растягивается по вертикали.
        val viewAspect = if (viewWidth > 0) viewHeight.toFloat() / viewWidth else 1f
        val targetWidth = (cols * DNA_SAMPLES_PER_CELL)
            .coerceIn(120, DNA_MAX_SCENE_WIDTH)
        val proportionalHeight = targetWidth * viewAspect
        // Если упираемся в предел по высоте, уменьшаем обе стороны, иначе
        // окружность на сцене превратилась бы в эллипс.
        val capScale = if (proportionalHeight > DNA_MAX_SCENE_HEIGHT) {
            DNA_MAX_SCENE_HEIGHT / proportionalHeight
        } else {
            1f
        }
        val sceneWidth = Math.round(targetWidth * capScale).coerceAtLeast(2)
        val sceneHeight = Math.round(proportionalHeight * capScale).coerceAtLeast(2)

        if (dnaSceneBitmap?.width != sceneWidth || dnaSceneBitmap?.height != sceneHeight) {
            dnaSceneBitmap?.recycle()
            val bitmap = Bitmap.createBitmap(sceneWidth, sceneHeight, Bitmap.Config.ARGB_8888)
            dnaSceneBitmap = bitmap
            dnaSceneCanvas = Canvas(bitmap)
        }
        if (dnaGridBitmap?.width != cols || dnaGridBitmap?.height != rows) {
            dnaGridBitmap?.recycle()
            val bitmap = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
            dnaGridBitmap = bitmap
            dnaGridCanvas = Canvas(bitmap)
        }
        val sceneCanvas = dnaSceneCanvas ?: return
        val sceneBitmap = dnaSceneBitmap ?: return
        val gridBitmap = dnaGridBitmap ?: return
        val gridCanvas = dnaGridCanvas ?: return

        sceneCanvas.drawColor(Color.BLACK)

        val sceneW = sceneWidth.toFloat()
        val sceneH = sceneHeight.toFloat()
        val centerX = sceneW * 0.5f
        val centerY = sceneH * 0.5f
        val diagonal = Math.hypot(sceneW.toDouble(), sceneH.toDouble()).toFloat()
        val focal = DNA_DIAGONAL_ZOOM * diagonal * DNA_CAMERA_DISTANCE / DNA_HEIGHT

        val spin = spinDegrees.toFloat()
        val spinCos = Math.cos(spin.toDouble()).toFloat()
        val spinSin = Math.sin(spin.toDouble()).toFloat()
        val tilt = DNA_DIAGONAL_DEGREES * DNA_DEG_TO_RAD
        val tiltCos = Math.cos(tilt.toDouble()).toFloat()
        val tiltSin = Math.sin(tilt.toDouble()).toFloat()

        val geometry = dnaGeometry
        val starts = geometry.starts
        val ends = geometry.ends
        var p = 0
        for (i in 0 until geometry.count) {
            val ax = starts[p]
            val ay = starts[p + 1]
            val az = starts[p + 2]
            val bx = ends[p]
            val by = ends[p + 1]
            val bz = ends[p + 2]
            p += 3

            // Вращение вокруг локальной оси Y, затем наклон всей спирали на экране.
            val arx = ax * spinCos - az * spinSin
            val arz = ax * spinSin + az * spinCos
            val brx = bx * spinCos - bz * spinSin
            val brz = bx * spinSin + bz * spinCos

            val adx = arx * tiltCos - ay * tiltSin
            val ady = arx * tiltSin + ay * tiltCos
            val bdx = brx * tiltCos - by * tiltSin
            val bdy = brx * tiltSin + by * tiltCos

            val depthA = DNA_CAMERA_DISTANCE - arz
            val depthB = DNA_CAMERA_DISTANCE - brz
            if (depthA < 0.35f || depthB < 0.35f) {
                dnaVisible[i] = false
                dnaDepths[i] = Float.MAX_VALUE
                continue
            }

            val invA = focal / depthA
            val invB = focal / depthB
            dnaStartX[i] = centerX + adx * invA
            dnaStartY[i] = centerY - ady * invA
            dnaEndX[i] = centerX + bdx * invB
            dnaEndY[i] = centerY - bdy * invB
            dnaDepths[i] = (depthA + depthB) * 0.5f
            dnaVisible[i] = true
        }

        sortDnaByDepth(0, geometry.count - 1)

        val cell = sceneW / cols.coerceAtLeast(1)
        val scenePaint = dnaScenePaint
        for (orderIndex in 0 until geometry.count) {
            val i = dnaOrder[orderIndex]
            if (!dnaVisible[i]) continue

            val isRung = geometry.rung[i]
            val depthShade = DNA_DEPTH_FLOOR + (1f - DNA_DEPTH_FLOOR) *
                ((7.58f - dnaDepths[i]) / 1.35f).coerceIn(0f, 1f)
            val shade = if (isRung) depthShade * DNA_RUNG_BRIGHTNESS else depthShade
            val coreWidth = cell * if (isRung) DNA_RUNG_CORE_WIDTH else DNA_BACKBONE_CORE_WIDTH
            val glowWidth = cell * if (isRung) DNA_RUNG_GLOW_WIDTH else DNA_BACKBONE_GLOW_WIDTH

            scenePaint.strokeWidth = glowWidth
            scenePaint.color = sceneGray(shade * 0.34f, 58)
            sceneCanvas.drawLine(dnaStartX[i], dnaStartY[i], dnaEndX[i], dnaEndY[i], scenePaint)

            scenePaint.strokeWidth = coreWidth
            scenePaint.color = sceneGray(shade)
            sceneCanvas.drawLine(dnaStartX[i], dnaStartY[i], dnaEndX[i], dnaEndY[i], scenePaint)
        }

        dnaGridRect.set(0, 0, cols, rows)
        gridCanvas.drawBitmap(sceneBitmap, null, dnaGridRect, dnaGridPaint)

        val cellCount = cols * rows
        if (dnaPixels.size < cellCount) dnaPixels = IntArray(cellCount)
        val pixels = dnaPixels
        gridBitmap.getPixels(pixels, 0, cols, 0, 0, cols, rows)

        val chars = charBuffer
        val lut = dnaShadeLut
        for (i in 0 until cellCount) {
            chars[i] = lut[(pixels[i] ushr 8) and 0xFF]
        }
    }

    private fun sceneGray(brightness: Float, alpha: Int = 255): Int {
        val value = (brightness.coerceIn(0f, 1f) * 255f).toInt()
        val a = alpha.coerceIn(0, 255)
        return (a shl 24) or (value shl 16) or (value shl 8) or value
    }

    private fun sortDnaByDepth(lo: Int, hi: Int) {
        var left = lo
        var right = hi
        if (left >= right) return

        val pivot = dnaDepths[dnaOrder[(left + right) ushr 1]]
        while (left <= right) {
            while (dnaDepths[dnaOrder[left]] < pivot) left++
            while (dnaDepths[dnaOrder[right]] > pivot) right--
            if (left <= right) {
                val tmp = dnaOrder[left]
                dnaOrder[left] = dnaOrder[right]
                dnaOrder[right] = tmp
                left++
                right--
            }
        }
        if (lo < right) sortDnaByDepth(lo, right)
        if (left < hi) sortDnaByDepth(left, hi)
    }

    private fun buildDnaGeometry(): DnaGeometry {
        val count = DNA_BACKBONE_SEGMENTS * 2 + DNA_RUNG_COUNT
        val starts = FloatArray(count * 3)
        val ends = FloatArray(count * 3)
        val rung = BooleanArray(count)
        var segment = 0

        for (strand in 0..1) {
            val strandPhase = strand * Math.PI.toFloat()
            var prevX = 0f
            var prevY = 0f
            var prevZ = 0f
            for (i in 0..DNA_BACKBONE_SEGMENTS) {
                val t = i.toFloat() / DNA_BACKBONE_SEGMENTS
                val angle = DNA_TURNS * 2f * Math.PI.toFloat() * t + strandPhase
                val x = DNA_RADIUS * Math.cos(angle.toDouble()).toFloat()
                val y = -DNA_HEIGHT * 0.5f + DNA_HEIGHT * t
                val z = DNA_RADIUS * Math.sin(angle.toDouble()).toFloat()
                if (i > 0) {
                    val offset = segment * 3
                    starts[offset] = prevX
                    starts[offset + 1] = prevY
                    starts[offset + 2] = prevZ
                    ends[offset] = x
                    ends[offset + 1] = y
                    ends[offset + 2] = z
                    segment++
                }
                prevX = x
                prevY = y
                prevZ = z
            }
        }

        for (r in 0 until DNA_RUNG_COUNT) {
            val t = (r + 0.5f) / DNA_RUNG_COUNT
            val angle = DNA_TURNS * 2f * Math.PI.toFloat() * t
            val y = -DNA_HEIGHT * 0.5f + DNA_HEIGHT * t
            val offset = segment * 3
            starts[offset] = DNA_RADIUS * Math.cos(angle.toDouble()).toFloat()
            starts[offset + 1] = y
            starts[offset + 2] = DNA_RADIUS * Math.sin(angle.toDouble()).toFloat()
            ends[offset] = DNA_RADIUS * Math.cos((angle + Math.PI).toDouble()).toFloat()
            ends[offset + 1] = y
            ends[offset + 2] = DNA_RADIUS * Math.sin((angle + Math.PI).toDouble()).toFloat()
            rung[segment] = true
            segment++
        }

        return DnaGeometry(starts, ends, rung, segment)
    }

    // --- 5. ЁЛКА (плоская новогодняя ёлка с разноцветными огнями) ---
    // 2D-силуэт из трёх ярусов: ветки покачиваются, огни мерцают разными цветами,
    // на макушке пульсирует звезда. Тело рисуется цветом фигуры, огни — отдельными цветами.
    fun renderTree(canvas: Canvas, paint: Paint, angleA: Double, angleB: Double, density: Float, style: RenderStyle = RenderStyle.ASCII) {
        val baseTextSize = paint.textSize
        val baseColor = paint.color
        val baseStyle = paint.style
        val grid = prepareGrid(canvas, paint, density) ?: return
        try {
            val cols = grid.cols
            val rows = grid.rows
            val cellWidth = grid.cellWidth
            val cellHeight = grid.cellHeight
            prepareChars(cols, rows)
            val chars = charBuffer

            val centerX = cols / 2.0
            val treeTop = rows * 0.10
            val treeHeight = rows * 0.80
            val maxHalfWidth = cols * 0.34
            val swayAmount = cols * 0.018
            val tiers = 3.0

            fun swayAt(ny: Double): Double =
                Math.sin(angleB * 0.9 + ny * 1.8) * swayAmount * (1.0 - ny * 0.7)

            // Полуширина ёлки в долях от maxHalfWidth для нормализованной высоты ny.
            fun widthProfile(ny: Double): Double {
                if (ny <= 0.0) return 0.04
                if (ny >= 0.90) return 0.05
                val t = (ny / 0.90) * tiers
                val idx = t.toInt().coerceIn(0, 2)
                val u = (t - idx).coerceIn(0.0, 1.0)
                val tierMax = (idx + 1) / tiers
                var w = (0.10 + 0.90 * u) * Math.pow(tierMax, 0.9)
                // Зубчатый край веток
                w *= 0.94 + 0.06 * Math.sin(ny * 90.0)
                return w
            }

            // Тело ёлки: построчно заполняем ячейки треугольного силуэта.
            for (row in 0 until rows) {
                val ny = (row - treeTop) / treeHeight
                if (ny < 0.0 || ny > 1.0) continue

                val trunk = ny > 0.90
                val halfWidthCells = maxHalfWidth * widthProfile(ny)
                if (halfWidthCells <= 0.0) continue

                val shift = swayAt(ny)
                val startCol = Math.floor(centerX + shift - halfWidthCells)
                    .toInt().coerceIn(0, cols - 1)
                val endCol = Math.ceil(centerX + shift + halfWidthCells)
                    .toInt().coerceIn(0, cols - 1)
                val rowStart = row * cols

                for (col in startCol..endCol) {
                    val dx = (col + 0.5 - centerX - shift) / halfWidthCells
                    if (Math.abs(dx) > 1.0) continue
                    chars[rowStart + col] = if (trunk) {
                        '|'
                    } else {
                        when {
                            Math.abs(dx) > 0.82 -> '.'
                            Math.abs(dx) > 0.48 -> ':'
                            else -> '*'
                        }
                    }
                }
            }

            paint.color = baseColor
            drawChars(canvas, paint, cols, rows, cellWidth, cellHeight, style)

            // Разноцветные огни. Позиции распределены золотым сечением,
            // поэтому каждый раз одинаковые, но выглядят «случайно».
            val lightColors = intArrayOf(
                0xFFFF3B30.toInt(), // красный
                0xFFFFD60A.toInt(), // золотой
                0xFF0A84FF.toInt(), // синий
                0xFFFF9F0A.toInt(), // оранжевый
                0xFFBF5AF2.toInt(), // фиолетовый
                0xFF64D2FF.toInt(), // голубой
                0xFFFFFFFF.toInt()  // белый
            )
            val lightCount = 30
            val baselineOffset = cellHeight * 0.8f

            for (i in 0 until lightCount) {
                val ny = 0.10 + 0.74 * (((i * 0.61803398875) + 0.13) % 1.0)
                val row = (treeTop + ny * treeHeight).toInt()
                if (row !in 0 until rows) continue

                // Ширину берём по фактической строке, чтобы огонёк не вылетел за силуэт.
                val nyRow = (row - treeTop) / treeHeight
                if (nyRow < 0.0 || nyRow > 1.0) continue
                val half = widthProfile(nyRow)
                if (half <= 0.04) continue

                val spread = (((i * 0.38196601125) + 0.27) % 1.0) * 2.0 - 1.0
                val nx = spread * half * 0.80
                val shift = swayAt(nyRow)
                val col = (centerX + shift + nx * maxHalfWidth).toInt()
                if (col !in 0 until cols) continue

                val phase = i * 1.7
                val twinkle = 0.5 + 0.5 * Math.sin(angleA * 2.4 + phase)
                val glyph = when {
                    twinkle > 0.82 -> '*'
                    twinkle > 0.62 -> 'O'
                    twinkle > 0.38 -> 'o'
                    else -> '.'
                }

                paint.color = lightColors[i % lightColors.size]
                if (style == RenderStyle.DOTS) {
                    val minDim = minOf(cellWidth, cellHeight)
                    val radius = minDim * (0.16f + 0.16f * twinkle.toFloat())
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(
                        (col + 0.5f) * cellWidth,
                        (row + 0.5f) * cellHeight,
                        radius,
                        paint
                    )
                } else {
                    canvas.drawText(
                        glyph.toString(),
                        col * cellWidth,
                        row * cellHeight + baselineOffset,
                        paint
                    )
                }
            }

            // Звезда на макушке
            val starPulse = 0.5 + 0.5 * Math.sin(angleA * 3.1)
            paint.color = if (starPulse > 0.6) {
                0xFFFFD60A.toInt()
            } else {
                0xFFFFF3B0.toInt()
            }
            if (style == RenderStyle.DOTS) {
                val minDim = minOf(cellWidth, cellHeight)
                val radius = minDim * (0.28f + 0.18f * starPulse.toFloat())
                paint.style = Paint.Style.FILL
                canvas.drawCircle(
                    (centerX * cellWidth + swayAt(0.0) * cellWidth).toFloat(),
                    (treeTop * cellHeight + cellHeight * 0.15f).toFloat(),
                    radius,
                    paint
                )
            } else {
                val starText = "*"
                paint.textSize = paint.textSize * 1.5f
                val starX = centerX * cellWidth + swayAt(0.0) * cellWidth
                val starBaseline = treeTop * cellHeight + cellHeight * 0.35f
                canvas.drawText(
                    starText,
                    (starX - paint.measureText(starText) / 2f).toFloat(),
                    starBaseline.toFloat(),
                    paint
                )
            }
        } finally {
            paint.textSize = baseTextSize
            paint.color = baseColor
            paint.style = baseStyle
        }
    }

    // --- 6. МАТРИЧНЫЙ ДОЖДЬ (цифровой дождь) ---
    // Колонки символов, падающие вниз по экрану: «голова» — самый яркий символ,
    // хвост тускнеет и содержит пробелы. В отличие от фигур дождь хранит состояние
    // (положения голов и скорости колонок) между кадрами — у экземпляра рендерера
    // свой потребитель, поэтому общего состояния ни с кем не делит.
    // Плотность символов убывает от головы к хвосту; в стиле DOTS эти же символы
    // дают и размер точки (голова — самая крупная).
    private val matrixCharset = charArrayOf(
        '@', '#', '%', '&', 'o', '+', '*', '=', '-', ':', ';', '.'
    )
    // Базовая скорость падения (ячеек/сек при плотности 1.0), длина хвоста
    // (доля высоты экрана) и то, как часто символ в ячейке меняется.
    private val matrixBaseSpeed = 9f
    private val matrixMinTail = 0.22f
    private val matrixMaxTail = 0.55f
    private val matrixCharIntervalNanos = 350_000_000L

    private var rainHeads = FloatArray(0)         // строка «головы» на колонку (в ячейках)
    private var rainSpeeds = FloatArray(0)        // множитель скорости колонки
    private var rainTailFractions = FloatArray(0) // длина хвоста колонки (доля высоты)
    private var rainLastNanos = 0L

    @Suppress("UNUSED_PARAMETER")
    fun renderMatrix(
        canvas: Canvas,
        paint: Paint,
        angleA: Double,
        angleB: Double,
        density: Float,
        style: RenderStyle = RenderStyle.ASCII,
        speed: Float = 1f
    ) {
        val baseTextSize = paint.textSize
        val grid = prepareGrid(canvas, paint, density) ?: return
        try {
            val cols = grid.cols
            val rows = grid.rows
            val d = grid.projectionScale
            prepareChars(cols, rows)
            ensureRain(cols, rows)

            val now = System.nanoTime()
            // dt зажимаем, чтобы после паузы (например, обои были скрыты)
            // дождь не «телепортировался».
            val dt = if (rainLastNanos == 0L) {
                0f
            } else {
                ((now - rainLastNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
            }
            rainLastNanos = now

            // Чем плотнее сетка, тем больше ячеек в секунду нужно, чтобы
            // визуальная скорость падения оставалась одинаковой.
            val cellsPerSec = matrixBaseSpeed * d * speed.coerceAtLeast(0f)
            val charTick = (now / matrixCharIntervalNanos).toInt()
            val chars = charBuffer

            for (x in 0 until cols) {
                var head = rainHeads[x] + rainSpeeds[x] * cellsPerSec * dt
                var tailFraction = rainTailFractions[x]

                // Если хвост полностью вышел за низ экрана, колонка «начинает
                // заново» сверху с новой скоростью и длиной хвоста.
                if (head - tailFraction * rows > rows) {
                    tailFraction = matrixMinTail + Math.random().toFloat() * (matrixMaxTail - matrixMinTail)
                    rainTailFractions[x] = tailFraction
                    rainSpeeds[x] = 0.6f + Math.random().toFloat()
                    head = -tailFraction * rows * Math.random().toFloat()
                }
                rainHeads[x] = head

                val tailCells = (tailFraction * rows).toInt().coerceAtLeast(2)
                val headRow = Math.floor(head.toDouble()).toInt()
                val firstRow = (headRow - tailCells).coerceAtLeast(0)
                val lastRow = headRow.coerceAtMost(rows - 1)

                for (y in firstRow..lastRow) {
                    val dist = headRow - y // 0 у головы, tailCells на конце хвоста
                    if (dist < 0 || dist >= tailCells) continue
                    // ~1/8 ячеек хвоста оставляем пустыми — дождь не сплошной полосой.
                    if ((matrixHash(x, y, charTick + 7) and 0x7FFFFFFF) % 8 == 0) continue
                    // Яркость падает от головы к хвосту; jitter делает хвост
                    // «зернистым», а не однотонной полосой.
                    val level = dist * (matrixCharset.size - 2) / tailCells
                    val jitter = (matrixHash(x, y, charTick) and 0x7FFFFFFF) % 3 - 1
                    val idx = (level + jitter).coerceIn(0, matrixCharset.size - 1)
                    chars[y * cols + x] = matrixCharset[idx]
                }
            }
            drawChars(canvas, paint, cols, rows, grid.cellWidth, grid.cellHeight, style)
        } finally {
            paint.textSize = baseTextSize
        }
    }

    /** Инициализирует состояние дождя, если число колонок изменилось (плотность/размер/поворот). */
    private fun ensureRain(cols: Int, rows: Int) {
        if (rainHeads.size == cols) return
        rainHeads = FloatArray(cols)
        rainSpeeds = FloatArray(cols)
        rainTailFractions = FloatArray(cols)
        rainLastNanos = 0L
        for (x in 0 until cols) {
            val tailFraction = matrixMinTail + Math.random().toFloat() * (matrixMaxTail - matrixMinTail)
            rainTailFractions[x] = tailFraction
            rainSpeeds[x] = 0.6f + Math.random().toFloat()
            // Колонки стартуют в разных точках своего цикла — где-то над экраном,
            // где-то в середине, чтобы в первом кадре не было сплошной «стены».
            rainHeads[x] = Math.random().toFloat() * (rows * 1.3f) - tailFraction * rows
        }
    }

    /** Простой детерминированный хэш: одинаковые (колонка, строка, временной срез) -> одинаковый символ. */
    private fun matrixHash(x: Int, y: Int, tick: Int): Int {
        var h = x * 374761393 + y * 668265261 + tick * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        return h xor (h ushr 16)
    }

    // --- Вспомогательная функция для отрисовки ---
    private fun drawChars(
        canvas: Canvas, paint: Paint,
        cols: Int, rows: Int, cellWidth: Float, cellHeight: Float, style: RenderStyle
    ) {
        if (style == RenderStyle.DOTS) {
            drawDots(canvas, paint, cols, rows, cellWidth, cellHeight)
            return
        }

        val chars = charBuffer
        // Центрируем символ по вертикали внутри ячейки, чтобы положение фигуры
        // не зависело от плотности сетки.
        val baselineOffset = cellHeight * 0.8f

        for (y in 0 until rows) {
            val rowStart = y * cols
            val baseline = y * cellHeight + baselineOffset
            var x = 0
            while (x < cols) {
                if (chars[rowStart + x] == ' ') {
                    x++
                    continue
                }
                // Собираем непрерывный фрагмент строки и рисуем его одним вызовом:
                // так мы не создаём String на каждый символ и делаем меньше draw-вызовов
                var runLength = 0
                while (x + runLength < cols && chars[rowStart + x + runLength] != ' ') {
                    runLength++
                }
                if (runLength > runBuffer.size) runBuffer = CharArray(runLength)
                System.arraycopy(chars, rowStart + x, runBuffer, 0, runLength)
                canvas.drawText(runBuffer, 0, runLength, x * cellWidth, baseline, paint)
                x += runLength
            }
        }
    }

    /**
     * Стиль «точки Nothing»: вместо символов рисуем круглые точки,
     * размер которых зависит от яркости ячейки (0 — маленькая, 7 — большая).
     * Точки группируются по размеру и выводятся пакетно через drawPoints.
     */
    private fun drawDots(
        canvas: Canvas, paint: Paint,
        cols: Int, rows: Int, cellWidth: Float, cellHeight: Float
    ) {
        val chars = charBuffer
        for (i in 0 until 8) dotCounts[i] = 0

        val centerXOffset = cellWidth * 0.5f
        val centerYOffset = cellHeight * 0.5f

        for (y in 0 until rows) {
            val rowStart = y * cols
            val cy = y * cellHeight + centerYOffset
            for (x in 0 until cols) {
                val ch = chars[rowStart + x]
                if (ch == ' ') continue

                val bucket = when (ch) {
                    '.', ',' -> 0
                    '-' -> 1
                    '~', ':' -> 2
                    ';' -> 3
                    '=' -> 4
                    '!', '|', 'o' -> 5
                    '*', 'O', '+' -> 6
                    else -> 7 // '#', '$', '@' и прочие плотные символы
                }

                val xPos = x * cellWidth + centerXOffset
                var arr = dotBuffers[bucket]
                var n = dotCounts[bucket]
                if (n + 2 > arr.size) {
                    val grown = FloatArray(maxOf(64, arr.size * 2, n + 2))
                    arr.copyInto(grown)
                    dotBuffers[bucket] = grown
                    arr = grown
                }
                arr[n] = xPos
                arr[n + 1] = cy
                dotCounts[bucket] = n + 2
            }
        }

        val baseStyle = paint.style
        val baseCap = paint.strokeCap
        val baseWidth = paint.strokeWidth
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.isAntiAlias = true

        val minDim = minOf(cellWidth, cellHeight)
        val diameters = floatArrayOf(
            minDim * 0.16f,
            minDim * 0.27f,
            minDim * 0.38f,
            minDim * 0.49f,
            minDim * 0.60f,
            minDim * 0.71f,
            minDim * 0.81f,
            minDim * 0.90f
        )
        for (b in 0 until 8) {
            if (dotCounts[b] == 0) continue
            paint.strokeWidth = diameters[b]
            canvas.drawPoints(dotBuffers[b], 0, dotCounts[b], paint)
        }

        paint.style = baseStyle
        paint.strokeCap = baseCap
        paint.strokeWidth = baseWidth
    }
}
