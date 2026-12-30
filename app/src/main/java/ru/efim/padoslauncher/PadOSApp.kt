package ru.efim.padoslauncher

import android.app.Application
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class PadOSApp : Application() {
    val icons by lazy {
        IconCache(
            this,
            resources.getDimensionPixelSize(R.dimen.icon_bitmap),
            resources.getDimensionPixelSize(R.dimen.icon_shadow),
            resources.getDimensionPixelSize(R.dimen.icon_safe_pad),
        )
    }
    val weather by lazy { WeatherRepo(this) }
    val layoutPrefs by lazy { LayoutPrefs(this) }
    val dateNotes by lazy { DateNotes(this) }
    val tasks by lazy { Tasks(this) }
    val appRepo by lazy { AppRepository(this) }
    val recents by lazy { RecentApps(this, layoutPrefs) }
    val notify by lazy { NotifyHub(this) }
    val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /**
     * The last loaded app list and «Недавние», kept across activity re-creations: after a rotation the grid
     * and the dock are on screen from the first frame. null until the first load of the process.
     */
    var appList: List<AppInfo>? = null
    var recentList: List<String> = emptyList()

    /** Blurred system wallpaper, kept across activity re-creations; [systemId] tells when it is outdated. */
    private var system: Backdrop? = null
    private var systemId = Int.MIN_VALUE

    /** Small unblurred wallpaper picture for «Оформление» (~25 KB), kept per [thumbId]. */
    private var thumb: Bitmap? = null
    private var thumbId = Int.MIN_VALUE

    /** Called on the main thread whenever the glass backdrop changed (the activity redraws its glass). */
    var onBackdropChanged: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        LockController.start(this)
        StandByController.start(this)
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                systemId = Int.MIN_VALUE
                thumb = null
                thumbId = Int.MIN_VALUE
                if (WallPreset.byId(layoutPrefs.wallpaper) == null) loadBackdrop()
            }
        }, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED))
    }

    /** Sets [Backdrop.current] for the chosen wallpaper and the current screen size. */
    fun loadBackdrop(done: (() -> Unit)? = null) {
        val preset = WallPreset.byId(layoutPrefs.wallpaper)
        if (preset != null) {
            system = null
            systemId = Int.MIN_VALUE
            publish(Backdrop.forPreset(preset))
            done?.invoke()
            return
        }
        val id = wallpaperId()
        system?.takeIf { id == systemId && id != Int.MIN_VALUE }?.let {
            if (Backdrop.current !== it) publish(it)
            done?.invoke()
            return
        }
        io.execute {
            val b = Backdrop.loadSystem(this)
            main.post {
                if (WallPreset.byId(layoutPrefs.wallpaper) != null) {
                    done?.invoke()
                    return@post
                }
                system = b
                systemId = if (b != null) id else Int.MIN_VALUE
                publish(b)
                done?.invoke()
            }
        }
    }

    /** Delivers the system wallpaper thumbnail on the main thread; decoded once per wallpaper id. */
    fun systemThumb(done: (Bitmap?) -> Unit) {
        val id = wallpaperId()
        thumb?.takeIf { id == thumbId && id != Int.MIN_VALUE }?.let {
            done(it)
            return
        }
        io.execute {
            val bmp = Backdrop.decodeSystem(this, sample = 16, blur = false)?.first
            main.post {
                if (bmp != null) {
                    thumb = bmp
                    thumbId = id
                }
                done(bmp)
            }
        }
    }

    private fun publish(b: Backdrop?) {
        Backdrop.set(b)
        onBackdropChanged?.invoke()
    }

    private fun wallpaperId(): Int = try {
        WallpaperManager.getInstance(this).getWallpaperId(WallpaperManager.FLAG_SYSTEM)
    } catch (e: Exception) {
        Int.MIN_VALUE
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> icons.clear()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> icons.trimHalf()
        }
    }
}
