package com.example.ascii_wallpapers

import android.app.Activity
import android.graphics.Color
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.slider.Slider
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Нижний лист с нормальной регулировкой цвета: HSV-ползунки, пресеты
 * и живой предпросмотр комбинации «фон + символы».
 */
object ColorPickerSheet {

    fun show(
        activity: Activity,
        title: String,
        initialColor: Int,
        otherBackgroundColor: Int,
        otherShapeColor: Int,
        editingShapeColor: Boolean,
        onColorPicked: (Int) -> Unit
    ) {
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_color_picker, null)
        dialog.setContentView(view)

        val previewCard = view.findViewById<MaterialCardView>(R.id.pickerPreviewCard)
        val previewText = view.findViewById<TextView>(R.id.pickerPreviewText)
        val hexText = view.findViewById<TextView>(R.id.pickerHex)
        val presetRow = view.findViewById<LinearLayout>(R.id.pickerPresets)

        val hueSlider = view.findViewById<Slider>(R.id.sliderHue)
        val saturationSlider = view.findViewById<Slider>(R.id.sliderSaturation)
        val brightnessSlider = view.findViewById<Slider>(R.id.sliderBrightness)

        val hueValue = view.findViewById<TextView>(R.id.tvHueValue)
        val saturationValue = view.findViewById<TextView>(R.id.tvSaturationValue)
        val brightnessValue = view.findViewById<TextView>(R.id.tvBrightnessValue)

        view.findViewById<TextView>(R.id.pickerTitle).text = title

        val density = activity.resources.displayMetrics.density
        val hsv = FloatArray(3)
        Color.colorToHSV(initialColor, hsv)

        var chosen = initialColor
        var syncing = false
        val presetCards = mutableListOf<MaterialCardView>()
        val selectedStrokeColor = MaterialColors.getColor(
            view,
            com.google.android.material.R.attr.colorOnSurface
        )

        fun applyColor(color: Int) {
            chosen = color or 0xFF000000.toInt()
            val previewBackground = if (editingShapeColor) otherBackgroundColor else chosen
            val previewForeground = if (editingShapeColor) chosen else otherShapeColor

            previewCard.setCardBackgroundColor(previewBackground)
            previewText.setTextColor(previewForeground)
            hexText.text = ColorPalette.hex(chosen)

            for (card in presetCards) {
                val presetColor = card.tag as Int
                card.strokeWidth = if (presetColor == chosen) (3 * density).roundToInt() else 0
            }
        }

        fun colorFromSliders(): Int {
            hsv[0] = hueSlider.value
            hsv[1] = saturationSlider.value / 100f
            hsv[2] = brightnessSlider.value / 100f
            return Color.HSVToColor(hsv)
        }

        fun updateLabels() {
            hueValue.text = String.format(Locale.US, "%d°", hueSlider.value.roundToInt())
            saturationValue.text = String.format(Locale.US, "%d%%", saturationSlider.value.roundToInt())
            brightnessValue.text = String.format(Locale.US, "%d%%", brightnessSlider.value.roundToInt())
        }

        fun updateFromSliders() {
            applyColor(colorFromSliders())
            updateLabels()
        }

        // Slider принимает только значения, кратные stepSize, иначе бросает исключение.
        fun snap(slider: Slider, raw: Float): Float {
            val step = slider.stepSize
            val from = slider.valueFrom
            val aligned = if (step > 0f) {
                from + Math.round((raw - from) / step) * step
            } else {
                raw
            }
            return aligned.coerceIn(from, slider.valueTo)
        }

        fun syncSliders(color: Int) {
            val temp = FloatArray(3)
            Color.colorToHSV(color, temp)
            syncing = true
            hueSlider.value = snap(hueSlider, temp[0])
            saturationSlider.value = snap(saturationSlider, temp[1] * 100f)
            brightnessSlider.value = snap(brightnessSlider, temp[2] * 100f)
            syncing = false
            applyColor(color)
            updateLabels()
        }

        // Быстрые пресеты в виде круглых кнопок
        val presets = if (editingShapeColor) {
            ColorPalette.SHAPE_PRESETS
        } else {
            ColorPalette.BACKGROUND_PRESETS
        }
        val presetSize = (38 * density).roundToInt()
        val presetMargin = (8 * density).roundToInt()
        for (color in presets) {
            val card = MaterialCardView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(presetSize, presetSize).apply {
                    marginEnd = presetMargin
                }
                radius = presetSize / 2f
                cardElevation = 0f
                setStrokeColor(selectedStrokeColor)
                setCardBackgroundColor(color)
                tag = color
                setOnClickListener { syncSliders(color) }
            }
            presetRow.addView(card)
            presetCards.add(card)
        }

        // Начальные значения ползунков (до подписки на изменения)
        hueSlider.value = snap(hueSlider, hsv[0])
        saturationSlider.value = snap(saturationSlider, hsv[1] * 100f)
        brightnessSlider.value = snap(brightnessSlider, hsv[2] * 100f)
        updateLabels()
        applyColor(initialColor)

        val listener = Slider.OnChangeListener { _, _, _ ->
            if (!syncing) updateFromSliders()
        }
        hueSlider.addOnChangeListener(listener)
        saturationSlider.addOnChangeListener(listener)
        brightnessSlider.addOnChangeListener(listener)

        view.findViewById<MaterialButton>(R.id.btnPickerCancel).setOnClickListener {
            dialog.dismiss()
        }
        view.findViewById<MaterialButton>(R.id.btnPickerDone).setOnClickListener {
            onColorPicked(chosen)
            dialog.dismiss()
        }

        dialog.show()
    }
}
