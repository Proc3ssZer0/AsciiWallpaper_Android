package com.example.ascii_wallpapers

import android.content.SharedPreferences
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.DynamicColors
import com.google.android.material.slider.Slider
import java.util.Locale
import kotlin.math.roundToInt

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences

    private lateinit var toggleShape: MaterialButtonToggleGroup
    private lateinit var toggleStyle: MaterialButtonToggleGroup
    private lateinit var sliderSpeed: Slider
    private lateinit var sliderSize: Slider
    private lateinit var sliderDensity: Slider
    private lateinit var sliderFps: Slider

    private lateinit var tvSpeed: TextView
    private lateinit var tvSize: TextView
    private lateinit var tvDensity: TextView
    private lateinit var tvFps: TextView

    private lateinit var shapeSwatch: MaterialCardView
    private lateinit var bgSwatch: MaterialCardView
    private lateinit var shapeHex: TextView
    private lateinit var bgHex: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = PreferenceManager.getDefaultSharedPreferences(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }

        toggleShape = findViewById(R.id.toggleShape)
        toggleStyle = findViewById(R.id.toggleStyle)
        sliderSpeed = findViewById(R.id.sliderSpeed)
        sliderSize = findViewById(R.id.sliderSize)
        sliderDensity = findViewById(R.id.sliderDensity)
        sliderFps = findViewById(R.id.sliderFps)

        tvSpeed = findViewById(R.id.tvSpeed)
        tvSize = findViewById(R.id.tvSize)
        tvDensity = findViewById(R.id.tvDensity)
        tvFps = findViewById(R.id.tvFps)

        shapeSwatch = findViewById(R.id.shapeSwatch)
        bgSwatch = findViewById(R.id.bgSwatch)
        shapeHex = findViewById(R.id.shapeHex)
        bgHex = findViewById(R.id.bgHex)

        applyPrefsToUi()
        bindShapeToggle()
        bindStyleToggle()
        bindSliders()
        bindColorButtons()
        bindResetButton()
    }

    private fun applyPrefsToUi() {
        val shape = prefs.getString(AppPrefs.SHAPE, AppPrefs.DEFAULT_SHAPE)
        when (shape) {
            "sphere" -> toggleShape.check(R.id.btnSphere)
            "cube" -> toggleShape.check(R.id.btnCube)
            "dna" -> toggleShape.check(R.id.btnDna)
            "tree" -> toggleShape.check(R.id.btnTree)
            "matrix" -> toggleShape.check(R.id.btnMatrix)
            else -> toggleShape.check(R.id.btnTorus)
        }

        when (AppPrefs.renderStyle(prefs)) {
            RenderStyle.DOTS -> toggleStyle.check(R.id.btnStyleDots)
            RenderStyle.ASCII -> toggleStyle.check(R.id.btnStyleAscii)
        }

        sliderSpeed.value = prefs.getInt(AppPrefs.SPEED, AppPrefs.DEFAULT_SPEED)
            .toFloat().coerceIn(10f, 100f)
        sliderSize.value = prefs.getInt(AppPrefs.SIZE, AppPrefs.DEFAULT_SIZE)
            .toFloat().coerceIn(10f, 60f)
        sliderDensity.value = prefs.getInt(AppPrefs.DENSITY, AppPrefs.DEFAULT_DENSITY)
            .toFloat().coerceIn(5f, 30f)

        val savedFps = prefs.getInt(AppPrefs.FPS, AppPrefs.DEFAULT_FPS).coerceIn(10, 120)
        sliderFps.value = (((savedFps - 10f) / 5f).roundToInt() * 5f + 10f)
            .coerceIn(10f, 120f)

        updateAllLabels()
        refreshColors()
    }

    private fun updateAllLabels() {
        tvSpeed.text = String.format(Locale.US, "%.1f×", sliderSpeed.value / 50f)
        tvSize.text = "${sliderSize.value.roundToInt()} px"
        tvDensity.text = String.format(Locale.US, "%.1f×", sliderDensity.value / 10f)
        tvFps.text = "${sliderFps.value.roundToInt()} FPS"
    }

    private fun refreshColors() {
        val shapeColor = AppPrefs.shapeColor(prefs)
        val bgColor = AppPrefs.backgroundColor(prefs)

        shapeSwatch.setCardBackgroundColor(shapeColor)
        bgSwatch.setCardBackgroundColor(bgColor)
        shapeHex.text = ColorPalette.hex(shapeColor)
        bgHex.text = ColorPalette.hex(bgColor)
    }

    private fun bindShapeToggle() {
        toggleShape.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val shape = when (checkedId) {
                R.id.btnSphere -> "sphere"
                R.id.btnCube -> "cube"
                R.id.btnDna -> "dna"
                R.id.btnTree -> "tree"
                R.id.btnMatrix -> "matrix"
                else -> "torus"
            }
            prefs.edit().putString(AppPrefs.SHAPE, shape).apply()
        }
    }

    private fun bindStyleToggle() {
        toggleStyle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val style = if (checkedId == R.id.btnStyleDots) {
                AppPrefs.STYLE_DOTS
            } else {
                AppPrefs.STYLE_ASCII
            }
            prefs.edit().putString(AppPrefs.RENDER_STYLE, style).apply()
        }
    }

    private fun bindSliders() {
        sliderSpeed.addOnChangeListener { _, value, _ ->
            prefs.edit().putInt(AppPrefs.SPEED, value.roundToInt()).apply()
            tvSpeed.text = String.format(Locale.US, "%.1f×", value / 50f)
        }

        sliderSize.addOnChangeListener { _, value, _ ->
            prefs.edit().putInt(AppPrefs.SIZE, value.roundToInt()).apply()
            tvSize.text = "${value.roundToInt()} px"
        }

        sliderDensity.addOnChangeListener { _, value, _ ->
            prefs.edit().putInt(AppPrefs.DENSITY, value.roundToInt()).apply()
            tvDensity.text = String.format(Locale.US, "%.1f×", value / 10f)
        }

        sliderFps.addOnChangeListener { _, value, _ ->
            prefs.edit().putInt(AppPrefs.FPS, value.roundToInt()).apply()
            tvFps.text = "${value.roundToInt()} FPS"
        }
    }

    private fun bindColorButtons() {
        findViewById<MaterialButton>(R.id.btnShapeColor).setOnClickListener {
            val shapeColor = AppPrefs.shapeColor(prefs)
            ColorPickerSheet.show(
                activity = this,
                title = "Цвет фигуры",
                initialColor = shapeColor,
                otherBackgroundColor = AppPrefs.backgroundColor(prefs),
                otherShapeColor = shapeColor,
                editingShapeColor = true
            ) { color ->
                prefs.edit().putInt(AppPrefs.SHAPE_COLOR, color).apply()
                refreshColors()
            }
        }

        findViewById<MaterialButton>(R.id.btnBgColor).setOnClickListener {
            val bgColor = AppPrefs.backgroundColor(prefs)
            ColorPickerSheet.show(
                activity = this,
                title = "Цвет фона",
                initialColor = bgColor,
                otherBackgroundColor = bgColor,
                otherShapeColor = AppPrefs.shapeColor(prefs),
                editingShapeColor = false
            ) { color ->
                prefs.edit().putInt(AppPrefs.BACKGROUND_COLOR, color).apply()
                refreshColors()
            }
        }
    }

    private fun bindResetButton() {
        findViewById<MaterialButton>(R.id.btnReset).setOnClickListener {
            prefs.edit()
                .putString(AppPrefs.SHAPE, AppPrefs.DEFAULT_SHAPE)
                .putInt(AppPrefs.SPEED, AppPrefs.DEFAULT_SPEED)
                .putInt(AppPrefs.SIZE, AppPrefs.DEFAULT_SIZE)
                .putInt(AppPrefs.DENSITY, AppPrefs.DEFAULT_DENSITY)
                .putInt(AppPrefs.FPS, AppPrefs.DEFAULT_FPS)
                .putInt(AppPrefs.SHAPE_COLOR, ColorPalette.DEFAULT_SHAPE)
                .putInt(AppPrefs.BACKGROUND_COLOR, ColorPalette.DEFAULT_BACKGROUND)
                .putString(AppPrefs.RENDER_STYLE, AppPrefs.STYLE_ASCII)
                .apply()

            applyPrefsToUi()
        }
    }
}
