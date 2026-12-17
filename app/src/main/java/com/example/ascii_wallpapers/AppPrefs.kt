package com.example.ascii_wallpapers

import android.content.SharedPreferences
import android.graphics.Color

/**
 * Общие ключи и значения по умолчанию для настроек обоев.
 * Используется и сервисом обоев, и экраном настроек, и предпросмотром.
 */
object AppPrefs {
    const val SHAPE = "shape"
    const val SPEED = "speed"
    const val SIZE = "size"
    const val DENSITY = "density"
    const val FPS = "fps"

    const val SHAPE_COLOR = "shapeColor"
    const val BACKGROUND_COLOR = "backgroundColor"
    const val RENDER_STYLE = "renderStyle"

    const val STYLE_ASCII = "ascii"
    const val STYLE_DOTS = "dots"

    // Старый ключ с названием цвета — читаем его для совместимости,
    // если пользователь ещё не выбирал цвет через новый пикер.
    private const val LEGACY_COLOR = "color"

    const val DEFAULT_SPEED = 50
    const val DEFAULT_SIZE = 24
    const val DEFAULT_DENSITY = 10
    const val DEFAULT_FPS = 30
    const val DEFAULT_SHAPE = "torus"

    fun shapeColor(prefs: SharedPreferences): Int {
        if (prefs.contains(SHAPE_COLOR)) {
            return prefs.getInt(SHAPE_COLOR, ColorPalette.DEFAULT_SHAPE)
        }
        return when (prefs.getString(LEGACY_COLOR, "green")) {
            "amber" -> 0xFFFFBF00.toInt()
            "white" -> Color.WHITE
            else -> ColorPalette.DEFAULT_SHAPE
        }
    }

    fun backgroundColor(prefs: SharedPreferences): Int =
        prefs.getInt(BACKGROUND_COLOR, ColorPalette.DEFAULT_BACKGROUND)

    /**
     * Плотность сетки из настроек, зажатая в диапазон, который поддерживает
     * рендерер. Единый источник правды и для обоев, и для предпросмотра —
     * раньше каждый считал кламп по-своему, и при высокой плотности превью
     * показывало не то, что на реальных обоях.
     */
    fun density(prefs: SharedPreferences): Float =
        (prefs.getInt(DENSITY, DEFAULT_DENSITY) / 10f)
            .coerceIn(AsciiRenderer.MIN_DENSITY, AsciiRenderer.MAX_DENSITY)

    fun renderStyle(prefs: SharedPreferences): RenderStyle =
        if (prefs.getString(RENDER_STYLE, STYLE_ASCII) == STYLE_DOTS) {
            RenderStyle.DOTS
        } else {
            RenderStyle.ASCII
        }
}
