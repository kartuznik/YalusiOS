package ru.efim.padoslauncher

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Root of the notification centre. Its full-screen glass is a view of its own under everything else, past the
 * insets, kept as a ready layer: rows that move over it don't make the GPU blend all of its passes again.
 */
class GlassFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val glass = View(context).apply {
        background = GlassDrawable.panel(context, 0f)
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    init {
        // The glass lies under the bars too.
        clipToPadding = false
        addView(glass, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** The insets come as padding; the glass goes under them. */
    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        super.setPadding(left, top, right, bottom)
        val lp = glass.layoutParams as LayoutParams
        lp.setMargins(-left, -top, -right, -bottom)
        glass.layoutParams = lp
    }
}
