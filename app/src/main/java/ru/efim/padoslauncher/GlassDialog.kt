package ru.efim.padoslauncher

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView

/** PadOS-style confirmation: a dark glass panel with «Отмена» and a red action, instead of the light system alert. */
object GlassDialog {

    fun confirm(activity: Activity, title: Int, message: Int, action: Int, onConfirm: () -> Unit) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = activity.layoutInflater.inflate(R.layout.dialog_glass, null)
        view.background = GlassDrawable.panel(activity, 28f)
        view.findViewById<TextView>(R.id.dialog_title).setText(title)
        view.findViewById<TextView>(R.id.dialog_message).setText(message)
        view.findViewById<TextView>(R.id.dialog_cancel).apply {
            setText(R.string.settings_cancel)
            setTextColor(Accent.link)
            setOnClickListener { dialog.dismiss() }
        }
        view.findViewById<TextView>(R.id.dialog_ok).apply {
            setText(action)
            setOnClickListener {
                dialog.dismiss()
                onConfirm()
            }
        }
        dialog.setContentView(view)
        val window = dialog.window
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.55f)
            setWindowAnimations(0)
            // Shown unfocusable with the home window's immersive flags, then focusable: a focused dialog
            // without them would bring the system status bar back over ours.
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility
        }
        dialog.show()
        window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        view.alpha = 0f
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
    }
}
