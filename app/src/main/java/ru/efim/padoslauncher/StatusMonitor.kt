package ru.efim.padoslauncher

import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.TelephonyManager

/**
 * Feeds [StatusIconsView] from system events only: broadcasts, a VPN network callback, a settings observer,
 * an audio-device callback and the telephony listener. Nothing polls or runs on a timer. [start] reads the
 * current state once and [stop] unregisters everything (call from onResume/onPause).
 */
class StatusMonitor(private val context: Context, private val onChange: (Set<StatusIcon>) -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val bluetooth: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val resolver = context.contentResolver

    private var vpn = false
    private var btOn = false
    private var btDevice = false
    private var vibrate = false
    private var silent = false
    private var dnd = false
    private var alarm = false
    private var airplane = false
    private var headphones = false
    private var rotationLocked = false
    private var simError = false
    private var running = false
    private var last: Set<StatusIcon>? = null

    private val events = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> readBluetooth()
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> readBluetoothDevices()
                AudioManager.RINGER_MODE_CHANGED_ACTION -> readRinger()
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> readDnd()
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> readAlarm()
                Intent.ACTION_AIRPLANE_MODE_CHANGED -> readAirplane()
            }
            publish()
        }
    }

    /** Every live VPN network the system reports; the icon shows while the set is not empty. */
    private val vpnNetworks = HashSet<Network>()

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post {
                if (!running) return@post
                vpnNetworks.add(network)
                vpn = vpnNetworks.isNotEmpty()
                publish()
            }
        }

        override fun onLost(network: Network) {
            main.post {
                if (!running) return@post
                vpnNetworks.remove(network)
                vpn = vpnNetworks.isNotEmpty()
                publish()
            }
        }
    }

    private val rotationObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            readRotation()
            publish()
        }
    }

    private val audioCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            readHeadphones()
            publish()
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            readHeadphones()
            publish()
        }
    }

    private val phoneListener = object : PhoneStateListener() {
        override fun onServiceStateChanged(serviceState: ServiceState?) {
            readSim()
            publish()
        }
    }

    fun start() {
        if (running) return
        running = true
        readAll()
        publish()
        context.registerReceiver(events, IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        })
        connectivity?.registerNetworkCallback(
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build(),
            vpnCallback,
        )
        resolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, rotationObserver,
        )
        audio?.registerAudioDeviceCallback(audioCallback, main)
        // Without READ_PHONE_STATE the system may refuse the listener; then the SIM icon simply stays off.
        runCatching { telephony?.listen(phoneListener, PhoneStateListener.LISTEN_SERVICE_STATE) }
    }

    fun stop() {
        if (!running) return
        running = false
        context.unregisterReceiver(events)
        runCatching { connectivity?.unregisterNetworkCallback(vpnCallback) }
        vpnNetworks.clear()
        vpn = false
        resolver.unregisterContentObserver(rotationObserver)
        audio?.unregisterAudioDeviceCallback(audioCallback)
        runCatching { telephony?.listen(phoneListener, PhoneStateListener.LISTEN_NONE) }
    }

    private fun readAll() {
        readBluetooth()
        readBluetoothDevices()
        readRinger()
        readDnd()
        readAlarm()
        readAirplane()
        readHeadphones()
        readRotation()
        readSim()
        readVpn()
    }

    private fun readVpn() {
        vpnNetworks.clear()
        val cm = connectivity
        if (cm != null) {
            for (n in cm.allNetworks) {
                if (cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                    vpnNetworks += n
                }
            }
        }
        vpn = vpnNetworks.isNotEmpty()
    }

    private fun readBluetooth() {
        btOn = bluetooth?.isEnabled == true
        if (!btOn) btDevice = false
    }

    /** A connected Bluetooth audio or input profile means a device is attached. */
    private fun readBluetoothDevices() {
        val adapter = bluetooth ?: return
        btDevice = adapter.isEnabled && (
            adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED ||
                adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
            )
    }

    private fun readRinger() {
        val mode = audio?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        vibrate = mode == AudioManager.RINGER_MODE_VIBRATE
        silent = mode == AudioManager.RINGER_MODE_SILENT
    }

    private fun readDnd() {
        dnd = notifications?.currentInterruptionFilter?.let { it != NotificationManager.INTERRUPTION_FILTER_ALL } ?: false
    }

    private fun readAlarm() {
        alarm = alarms?.nextAlarmClock != null
    }

    private fun readAirplane() {
        airplane = Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    }

    private fun readHeadphones() {
        val devices = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: return
        headphones = devices.any { it.type in HEADPHONE_TYPES }
    }

    private fun readRotation() {
        rotationLocked = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0
    }

    private fun readSim() {
        val state = telephony?.simState ?: TelephonyManager.SIM_STATE_UNKNOWN
        simError = state == TelephonyManager.SIM_STATE_CARD_IO_ERROR ||
            state == TelephonyManager.SIM_STATE_CARD_RESTRICTED ||
            state == TelephonyManager.SIM_STATE_PERM_DISABLED
    }

    private fun publish() {
        if (!running) return
        val now = buildSet {
            if (simError) add(StatusIcon.SIM_ERROR)
            if (airplane) add(StatusIcon.AIRPLANE)
            if (dnd) add(StatusIcon.DND)
            if (silent) add(StatusIcon.SILENT)
            if (vibrate) add(StatusIcon.VIBRATE)
            if (alarm) add(StatusIcon.ALARM)
            if (rotationLocked) add(StatusIcon.ROTATION_LOCK)
            if (headphones) add(StatusIcon.HEADPHONES)
            if (btOn) add(if (btDevice) StatusIcon.BLUETOOTH_DEVICE else StatusIcon.BLUETOOTH)
            if (vpn) add(StatusIcon.VPN)
        }
        if (now == last) return
        last = now
        onChange(now)
    }

    private companion object {
        val HEADPHONE_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )
    }
}
