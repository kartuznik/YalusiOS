package ru.efim.padoslauncher

import android.app.admin.DeviceAdminReceiver

/** Device admin used only to turn the screen off after a charge wake. No wipe policy. */
class LockAdminReceiver : DeviceAdminReceiver()
