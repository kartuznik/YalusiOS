package ru.efim.padoslauncher

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** «Ночные часы»: charger toggle, clock face and night colour. Applied live. */
class StandBySheet(
    activity: Activity,
    root: View,
    private val prefs: LayoutPrefs,
    onClosed: () -> Unit,
) : GlassSheet(activity, root, onClosed) {

    private val charge: IosSwitch = root.findViewById(R.id.standby_charge)
    private val tiles: LinearLayout = root.findViewById(R.id.standby_tiles)
    private val colors: LinearLayout = root.findViewById(R.id.standby_colors)

    init {
        charge.onChange = { on ->
            prefs.standbyCharge = on
            StandByController.onSettingChanged()
        }
    }

    override fun bind() {
        charge.setChecked(prefs.standbyCharge, animate = false)
        buildTiles()
        buildColors()
    }

    private fun buildTiles() {
        tiles.removeAllViews()
        val now = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        for (style in LayoutPrefs.CLOCK_THIN..LayoutPrefs.CLOCK_CLASSIC) {
            val selected = style == prefs.standbyStyle
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(16f).toFloat()
                    setColor(if (selected) 0x40FFFFFF else 0x1CFFFFFF)
                    if (selected) setStroke(dp(2f), Accent.color)
                }
            }
            tile.addView(TextView(activity).apply {
                text = now
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(0xFFFFFFFF.toInt())
                textSize = ClockStyle.previewSize(style)
                typeface = ClockStyle.typeface(activity, style)
                includeFontPadding = false
                fontFeatureSettings = "tnum"
            })
            tile.addView(TextView(activity).apply {
                setText(ClockStyle.name(style))
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(0xB3FFFFFF.toInt())
                textSize = 12.5f
                isSingleLine = true
                setPadding(0, dp(6f), 0, 0)
            })
            tile.setOnClickListener {
                if (style != prefs.standbyStyle) {
                    Haptics.tick(activity)
                    prefs.standbyStyle = style
                    StandByController.onSettingChanged()
                    buildTiles()
                }
            }
            tiles.addView(tile, LinearLayout.LayoutParams(0, dp(88f), 1f).apply {
                marginStart = dp(4f)
                marginEnd = dp(4f)
            })
        }
    }

    private fun buildColors() {
        colors.removeAllViews()
        for (index in StandByLook.COLORS.indices) {
            val selected = index == prefs.standbyColor
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val dot = View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(StandByLook.color(index))
                    if (selected) setStroke(dp(2f), Accent.color)
                }
            }
            cell.addView(dot, LinearLayout.LayoutParams(dp(34f), dp(34f)))
            cell.addView(TextView(activity).apply {
                setText(StandByLook.NAMES[index])
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(0xB3FFFFFF.toInt())
                textSize = 12f
                setPadding(0, dp(6f), 0, 0)
            })
            cell.setOnClickListener {
                if (index != prefs.standbyColor) {
                    Haptics.tick(activity)
                    prefs.standbyColor = index
                    StandByController.onSettingChanged()
                    buildColors()
                }
            }
            colors.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }
}
