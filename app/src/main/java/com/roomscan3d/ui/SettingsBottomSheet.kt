package com.roomscan3d.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.slider.Slider
import com.roomscan3d.R
import com.roomscan3d.ScanSettings

/** Bottom sheet for live scan-quality settings. */
class SettingsBottomSheet : BottomSheetDialogFragment() {

    var onChanged: (() -> Unit)? = null

    override fun getTheme(): Int = R.style.Theme_RoomScan3D_BottomSheetDialog

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.bottom_sheet_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val settings = ScanSettings(requireContext())

        val group = view.findViewById<MaterialButtonToggleGroup>(R.id.qualityGroup)
        val hint = view.findViewById<TextView>(R.id.qualityHint)
        val maxSlider = view.findViewById<Slider>(R.id.maxRangeSlider)
        val maxValue = view.findViewById<TextView>(R.id.maxRangeValue)
        val sizeSlider = view.findViewById<Slider>(R.id.pointSizeSlider)
        val sizeValue = view.findViewById<TextView>(R.id.pointSizeValue)

        // Initialize from saved settings.
        group.check(
            when (settings.quality) {
                ScanSettings.Quality.FAST -> R.id.qFast
                ScanSettings.Quality.BALANCED -> R.id.qBalanced
                ScanSettings.Quality.HIGH -> R.id.qHigh
            }
        )
        hint.text = hintFor(settings.quality)
        maxSlider.value = settings.maxDepthM.coerceIn(1f, 8f)
        maxValue.text = formatMeters(maxSlider.value)
        sizeSlider.value = settings.pointSize.coerceIn(2f, 14f)
        sizeValue.text = settings.pointSize.toInt().toString()

        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val q = when (checkedId) {
                R.id.qFast -> ScanSettings.Quality.FAST
                R.id.qHigh -> ScanSettings.Quality.HIGH
                else -> ScanSettings.Quality.BALANCED
            }
            settings.quality = q
            hint.text = hintFor(q)
            onChanged?.invoke()
        }

        maxSlider.addOnChangeListener { _, value, _ ->
            settings.maxDepthM = value
            maxValue.text = formatMeters(value)
            onChanged?.invoke()
        }

        sizeSlider.addOnChangeListener { _, value, _ ->
            settings.pointSize = value
            sizeValue.text = value.toInt().toString()
            onChanged?.invoke()
        }

        view.findViewById<MaterialButton>(R.id.doneButton).setOnClickListener { dismiss() }
    }

    private fun hintFor(q: ScanSettings.Quality): String = when (q) {
        ScanSettings.Quality.FAST -> "2 cm detail · fastest, best for large rooms"
        ScanSettings.Quality.BALANCED -> "1 cm detail · balanced speed (recommended)"
        ScanSettings.Quality.HIGH -> "0.5 cm detail · slowest, best for small scenes"
    }

    private fun formatMeters(v: Float) = String.format(java.util.Locale.US, "%.1f m", v)
}
