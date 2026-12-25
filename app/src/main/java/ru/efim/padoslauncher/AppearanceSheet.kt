package ru.efim.padoslauncher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * «Оформление»: wallpaper gallery, accent, dark icons, glass level and the evening tone.
 * Everything applies live: the accent blends over 200 ms, a new icon style crossfades the icons in place.
 */
class AppearanceSheet(
    activity: Activity,
    root: View,
    private val prefs: LayoutPrefs,
    private val icons: IconCache,
    private val resolve: (String) -> AppInfo?,
    private val systemThumb: ((Bitmap?) -> Unit) -> Unit,
    private val host: SheetHost,
    onClosed: () -> Unit,
) : GlassSheet(activity, root, onClosed) {

    private val walls: LinearLayout = root.findViewById(R.id.look_walls)
    private val accents: LinearLayout = root.findViewById(R.id.look_accents)
    private val preview: LinearLayout = root.findViewById(R.id.look_icon_preview)
    private val warm: IosSwitch = root.findViewById(R.id.look_warm)
    private val glassSegs: List<TextView> = listOf(
        root.findViewById(R.id.glass_darker),
        root.findViewById(R.id.glass_standard),
        root.findViewById(R.id.glass_lighter),
    )
    private val iconSegs: List<TextView> = listOf(
        root.findViewById(R.id.icons_off),
        root.findViewById(R.id.icons_soft),
        root.findViewById(R.id.icons_tinted),
    )

    private var accentShown = -1
    private var wallRing: GradientDrawable? = null

    init {
        warm.onChange = host::onWarmToneChanged
        glassSegs.forEachIndexed { level, tv ->
            tv.setOnClickListener {
                if (level != prefs.glassLevel) {
                    Haptics.tick(activity)
                    host.onGlassChanged(level)
                    showSegs(glassSegs, level)
                }
            }
        }
        iconSegs.forEachIndexed { style, tv ->
            tv.setOnClickListener {
                if (style != prefs.iconStyle) {
                    Haptics.tick(activity)
                    host.onIconStyleChanged(style)
                    showSegs(iconSegs, style)
                }
            }
        }
    }

    override fun refreshAccent() {
        super.refreshAccent()
        if (accentShown != Accent.index) buildAccents()
        wallRing?.setStroke(dp(2.5f), Accent.color)
    }

    override fun bind() {
        warm.setChecked(prefs.warmTone, animate = false)
        showSegs(glassSegs, prefs.glassLevel)
        showSegs(iconSegs, prefs.iconStyle)
        buildWallpapers()
        buildAccents()
        buildIconPreview()
    }

    private fun buildAccents() {
        accents.removeAllViews()
        accentShown = Accent.index
        Accent.OPTIONS.forEachIndexed { i, opt ->
            val selected = i == Accent.index
            val ring = FrameLayout(activity).apply {
                background = if (selected) GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dp(2.5f), 0xFFFFFFFF.toInt())
                } else null
            }
            ring.addView(View(activity).apply { background = Accent.oval(opt.color) },
                FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.CENTER))
            val cell = column(ring, dp(40f), dp(40f), activity.getString(opt.name), selected)
            cell.setOnClickListener {
                if (i != Accent.index) {
                    Haptics.tick(activity)
                    host.onAccentChanged(i)
                }
            }
            accents.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** The apps with the brightest plates, rendered in the current icon style. */
    private fun buildIconPreview() {
        preview.removeAllViews()
        PREVIEW_PKGS.mapNotNull(resolve).take(5).forEach { info ->
            val iv = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            icons.load(info, iv)
            preview.addView(iv, LinearLayout.LayoutParams(dp(46f), dp(46f)).apply {
                marginStart = dp(14f)
                marginEnd = dp(14f)
            })
        }
    }

    private fun buildWallpapers() {
        walls.removeAllViews()
        wallRing = null
        val current = prefs.wallpaper
        walls.addView(thumb(WallPreset.SYSTEM, activity.getString(R.string.wall_system), current == WallPreset.SYSTEM) { iv ->
            iv.setImageDrawable(WallPresetDrawable(WallPreset.ALL.last()))
            // A cached thumb arrives synchronously, before the view is attached.
            systemThumb { bmp -> if (bmp != null) iv.setImageBitmap(bmp) }
        })
        WallPreset.ALL.forEach { p ->
            walls.addView(thumb(p.id, activity.getString(p.name), current == p.id) { it.setImageDrawable(WallPresetDrawable(p)) })
        }
    }

    private fun thumb(id: String, name: String, selected: Boolean, fill: (ImageView) -> Unit): View {
        val radius = dp(10f).toFloat()
        val iv = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
            clipToOutline = true
        }
        fill(iv)
        val ring = FrameLayout(activity).apply {
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
            if (selected) background = GradientDrawable().apply {
                cornerRadius = radius + dp(3f)
                setStroke(dp(2.5f), Accent.color)
            }.also { wallRing = it }
        }
        ring.addView(iv, FrameLayout.LayoutParams(dp(74f), dp(48f)))
        val cell = column(ring, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, name, selected)
        cell.setPadding(dp(2f), 0, dp(2f), 0)
        cell.setOnClickListener {
            if (id != prefs.wallpaper) {
                Haptics.tick(activity)
                host.onWallpaperChanged(id)
                buildWallpapers()
            }
        }
        return cell
    }

    private fun column(top: View, w: Int, h: Int, label: String, selected: Boolean) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isClickable = true
        addView(top, LinearLayout.LayoutParams(w, h))
        addView(TextView(activity).apply {
            text = label
            gravity = Gravity.CENTER_HORIZONTAL
            textSize = 12.5f
            setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xB3FFFFFF.toInt())
            if (selected) typeface = activity.resources.getFont(R.font.inter_medium)
            setPadding(0, dp(4f), 0, 0)
            isSingleLine = true
        })
    }

    private companion object {
        val PREVIEW_PKGS = listOf(
            "com.google.android.apps.docs.editors.docs",
            "ru.litres.android",
            "com.yandex.browser",
            "com.android.vending",
            "com.google.android.youtube",
            "com.pinterest",
        )
    }
}
