package ru.efim.padoslauncher

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper

/** Rear torch, without opening the camera. [on] follows the real torch, including changes from outside. */
object Torch {

    var on = false
        private set

    private var watcher: ((Boolean) -> Unit)? = null
    private var callback: CameraManager.TorchCallback? = null
    private var manager: CameraManager? = null

    fun available(context: Context): Boolean = cameraId(context) != null

    fun toggle(context: Context) {
        val id = cameraId(context) ?: return
        val next = !on
        try {
            context.getSystemService(CameraManager::class.java).setTorchMode(id, next)
            setOn(next)
        } catch (_: Exception) {
        }
    }

    fun watch(context: Context, onChange: (Boolean) -> Unit) {
        unwatch()
        watcher = onChange
        val cm = context.getSystemService(CameraManager::class.java) ?: return
        val id = cameraId(context) ?: return
        val cb = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId == id) setOn(enabled)
            }
        }
        callback = cb
        manager = cm
        cm.registerTorchCallback(cb, Handler(Looper.getMainLooper()))
        onChange(on)
    }

    fun unwatch() {
        callback?.let { manager?.unregisterTorchCallback(it) }
        callback = null
        manager = null
        watcher = null
    }

    private fun setOn(enabled: Boolean) {
        if (on == enabled) {
            watcher?.invoke(enabled)
            return
        }
        on = enabled
        watcher?.invoke(enabled)
    }

    private fun cameraId(context: Context): String? = try {
        val cm = context.getSystemService(CameraManager::class.java)
        cm.cameraIdList.firstOrNull { id ->
            val c = cm.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    } catch (_: Exception) {
        null
    }
}
