package com.example.ascii_wallpapers

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors

class MainActivity : AppCompatActivity() {

    private lateinit var preview: AsciiPreviewView
    private lateinit var previewChip: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        preview = findViewById(R.id.previewView)
        previewChip = findViewById(R.id.previewChip)

        val btnApply = findViewById<MaterialButton>(R.id.btnApply)
        val btnSettings = findViewById<MaterialButton>(R.id.btnSettings)
        val previewCard = findViewById<android.view.View>(R.id.previewCard)

        // Кнопка "Установить обои"
        btnApply.setOnClickListener {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            intent.putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this, AsciiWallpaperService::class.java)
            )
            startActivity(intent)
        }

        // Предпросмотр и кнопка "Настроить" ведут в настройки
        val openSettings = {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        previewCard.setOnClickListener { openSettings() }
        btnSettings.setOnClickListener { openSettings() }
    }

    override fun onResume() {
        super.onResume()
        preview.start()
        updateChip()
    }

    override fun onPause() {
        preview.stop()
        super.onPause()
    }

    private fun updateChip() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val shape = when (prefs.getString(AppPrefs.SHAPE, AppPrefs.DEFAULT_SHAPE)) {
            "sphere" -> "Сфера"
            "cube" -> "Куб"
            "dna" -> "ДНК"
            "tree" -> "Ёлка"
            "matrix" -> "Дождь"
            else -> "Тор"
        }
        val color = AppPrefs.shapeColor(prefs)
        val style = when (AppPrefs.renderStyle(prefs)) {
            RenderStyle.DOTS -> "точки"
            RenderStyle.ASCII -> "ASCII"
        }
        previewChip.text = "$shape · ${ColorPalette.hex(color)} · $style"
    }
}
