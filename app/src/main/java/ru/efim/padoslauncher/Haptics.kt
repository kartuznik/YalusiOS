package ru.efim.padoslauncher

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings

/**
 * Real vibration pulses. The framework LONG_PRESS effect on this tablet is a 1 ms waveform that
 * cannot be felt, so short one-shots are used instead (respecting the system haptics switch).
 */
object Haptics {

    fun longPress(context: Context) = pulse(context, 30)

    fun tick(context: Context) = pulse(context, 18)

    private fun pulse(context: Context, ms: Long) {
        if (Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
        val v = context.getSystemService(Vibrator::class.java) ?: return
        if (!v.hasVibrator()) return
        v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }
}
