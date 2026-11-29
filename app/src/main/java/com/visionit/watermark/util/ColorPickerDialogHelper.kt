package com.visionit.watermark.util

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

object ColorPickerDialogHelper {

    private val PRESET_COLORS = intArrayOf(
        Color.parseColor("#FFFFFF"), Color.parseColor("#000000"), Color.parseColor("#FF3B30"),
        Color.parseColor("#FF9500"), Color.parseColor("#FFD600"), Color.parseColor("#34C759"),
        Color.parseColor("#00E5FF"), Color.parseColor("#007AFF"), Color.parseColor("#5856D6"),
        Color.parseColor("#AF52DE"), Color.parseColor("#FF2D55"), Color.parseColor("#FF6B81"),
        Color.parseColor("#2ED573"), Color.parseColor("#1E90FF"), Color.parseColor("#FFA502"),
        Color.parseColor("#ECCC68"), Color.parseColor("#A4B0BE"), Color.parseColor("#2F3542")
    )

    fun show(context: Context, initialColor: Int, onColorPicked: (Int) -> Unit) {
        val density = context.resources.displayMetrics.density
        var r = Color.red(initialColor)
        var g = Color.green(initialColor)
        var b = Color.blue(initialColor)

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (18 * density).toInt(), (20 * density).toInt(), (8 * density).toInt())
        }

        // Live preview banner
        val previewBox = TextView(context).apply {
            text = "Sample Text Preview"
            textSize = 16f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(Color.parseColor("#101A2E"))
                setStroke((1 * density).toInt(), Color.parseColor("#334E7A"))
            }
            setTextColor(Color.rgb(r, g, b))
        }
        rootLayout.addView(previewBox)

        // 18 Swatch Grid (6 columns x 3 rows)
        val grid = GridLayout(context).apply {
            columnCount = 6
            rowCount = 3
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * density).toInt() }
            layoutParams = lp
        }

        lateinit var seekR: SeekBar
        lateinit var seekG: SeekBar
        lateinit var seekB: SeekBar

        fun updatePreview() {
            previewBox.setTextColor(Color.rgb(r, g, b))
        }

        PRESET_COLORS.forEach { c ->
            val dot = View(context).apply {
                val sz = (36 * density).toInt()
                val lp = GridLayout.LayoutParams().apply {
                    width = sz; height = sz
                    val m = (5 * density).toInt()
                    setMargins(m, m, m, m)
                }
                layoutParams = lp
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    setStroke((1.5f * density).toInt(), Color.parseColor("#66FFFFFF"))
                }
                setOnClickListener {
                    r = Color.red(c); g = Color.green(c); b = Color.blue(c)
                    seekR.progress = r; seekG.progress = g; seekB.progress = b
                    updatePreview()
                }
            }
            grid.addView(dot)
        }
        rootLayout.addView(grid)

        fun makeSliderRow(label: String, initial: Int, onChange: (Int) -> Unit): SeekBar {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * density).toInt() }
                layoutParams = lp
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 12f
                width = (22 * density).toInt()
            }
            val sb = SeekBar(context).apply {
                max = 255
                progress = initial
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) { onChange(p); updatePreview() }
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) = Unit
                    override fun onStopTrackingTouch(s: SeekBar?) = Unit
                })
            }
            row.addView(tv)
            row.addView(sb)
            rootLayout.addView(row)
            return sb
        }

        seekR = makeSliderRow("R", r) { r = it }
        seekG = makeSliderRow("G", g) { g = it }
        seekB = makeSliderRow("B", b) { b = it }

        AlertDialog.Builder(context)
            .setTitle("Pick Any Color")
            .setView(rootLayout)
            .setPositiveButton("Apply") { _, _ ->
                onColorPicked(Color.rgb(r, g, b))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
