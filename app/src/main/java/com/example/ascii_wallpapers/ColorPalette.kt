package com.example.ascii_wallpapers

import java.util.Locale

/** Палитра приложения: цвета по умолчанию и быстрые пресеты для пикера. */
object ColorPalette {
    val DEFAULT_SHAPE = 0xFF00FF41.toInt()
    val DEFAULT_BACKGROUND = 0xFF000000.toInt()

    /** Неоновые цвета для самой фигуры. */
    val SHAPE_PRESETS = intArrayOf(
        0xFF00FF41.toInt(), // Matrix green
        0xFFFFBF00.toInt(), // Amber
        0xFF00E5FF.toInt(), // Cyan
        0xFFFF4FD8.toInt(), // Magenta
        0xFFFFFFFF.toInt(), // White
        0xFFFF6B35.toInt()  // Orange
    )

    /** Тёмные фоны, на которых ASCII читается лучше всего. */
    val BACKGROUND_PRESETS = intArrayOf(
        0xFF000000.toInt(), // Black
        0xFF07130B.toInt(), // Dark matrix
        0xFF0B1024.toInt(), // Midnight
        0xFF160A14.toInt(), // Plum
        0xFF101010.toInt(), // Charcoal
        0xFF001820.toInt()  // Deep teal
    )

    fun hex(color: Int): String =
        String.format(Locale.US, "#%06X", color and 0xFFFFFF)
}
