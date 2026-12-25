package ru.efim.padoslauncher

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** «Часы и приветствие»: clock face, greeting on/off and the name after the greeting. All applied live. */
class ClockSheet(
    activity: Activity,
    root: View,
    private val prefs: LayoutPrefs,
    private val host: SheetHost,
    onClosed: () -> Unit,
) : GlassSheet(activity, root, onClosed) {

    private val tiles: LinearLayout = root.findViewById(R.id.clock_tiles)
    private val greeting: IosSwitch = root.findViewById(R.id.clock_greeting)
    private val name: EditText = root.findViewById(R.id.clock_name)

    init {
        Accent.input(name)
        greeting.onChange = { on ->
            prefs.greeting = on
            host.onGreetingChanged()
        }
        name.doAfterTextChanged {
            if (!isOpen) return@doAfterTextChanged
            prefs.greetingName = it?.toString().orEmpty()
            host.onGreetingChanged()
        }
        name.setOnEditorActionListener { v, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            hideKeyboard(v)
            v.clearFocus()
            true
        }
    }

    override fun bind() {
        greeting.setChecked(prefs.greeting, animate = false)
        name.setText(prefs.greetingName)
        buildTiles()
    }

    override fun onClosing() {
        hideKeyboard(name)
        name.clearFocus()
    }

    private fun buildTiles() {
        tiles.removeAllViews()
        val now = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        for (style in LayoutPrefs.CLOCK_THIN..LayoutPrefs.CLOCK_CLASSIC) {
            val selected = style == prefs.clockStyle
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
                if (style != prefs.clockStyle) {
                    Haptics.tick(activity)
                    host.onClockStyleChanged(style)
                    buildTiles()
                }
            }
            tiles.addView(tile, LinearLayout.LayoutParams(0, dp(88f), 1f).apply {
                marginStart = dp(4f)
                marginEnd = dp(4f)
            })
        }
    }

    private fun hideKeyboard(v: View) =
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
}
