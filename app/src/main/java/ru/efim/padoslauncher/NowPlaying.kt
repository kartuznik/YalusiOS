package ru.efim.padoslauncher

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.min

/**
 * The active media session for the Control Center's player. Sessions are only visible to an enabled
 * notification listener ([component]). Subscribed only while the panel is open ([start] / [stop]);
 * the artwork is kept as one 96×96 copy, the session's own bitmap is not held.
 */
class NowPlaying(context: Context, private val component: ComponentName, private val onChange: () -> Unit) {

    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    var controller: MediaController? = null
        private set

    private var artKey: String? = null
    private var art: Bitmap? = null

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = onChange()
        override fun onMetadataChanged(metadata: MediaMetadata?) = onChange()
        override fun onSessionDestroyed() = pick(null)
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    /** False without notification access: then the panel falls back to media keys. */
    fun start(): Boolean = try {
        sessions.addOnActiveSessionsChangedListener(sessionsListener, component, main)
        pick(sessions.getActiveSessions(component))
        true
    } catch (e: SecurityException) {
        pick(null)
        false
    }

    fun stop() {
        try {
            sessions.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        controller?.unregisterCallback(callback)
        controller = null
    }

    /** A playing session wins; otherwise the most recent one (the list is ordered by priority). */
    private fun pick(list: List<MediaController>?) {
        val next = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (next?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = next
            next?.registerCallback(callback, main)
        }
        onChange()
    }

    val title: String? get() = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)

    val artist: String?
        get() = controller?.metadata?.let {
            it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        }

    val isPlaying: Boolean get() = controller?.playbackState?.state == PlaybackState.STATE_PLAYING

    /** 0…1, or null when the session reports no duration. */
    val progress: Float?
        get() {
            val c = controller ?: return null
            val duration = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            val state = c.playbackState ?: return null
            if (duration <= 0 || state.position < 0) return null
            var pos = state.position
            if (state.state == PlaybackState.STATE_PLAYING) {
                pos += ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
            }
            return (pos.toFloat() / duration).coerceIn(0f, 1f)
        }

    /** Centre-cropped to [ART_PX]; decoded once per track. */
    fun artwork(): Bitmap? {
        val meta = controller?.metadata ?: return null
        val key = "${title}\u0000${artist}"
        if (key == artKey) return art
        val src = meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        artKey = key
        art = src?.let(::cropScaled)
        return art
    }

    fun previous() = controller?.transportControls?.skipToPrevious()
    fun next() = controller?.transportControls?.skipToNext()

    fun toggle() {
        val c = controller ?: return
        if (isPlaying) c.transportControls.pause() else c.transportControls.play()
    }

    private fun cropScaled(src: Bitmap): Bitmap? = try {
        val side = min(src.width, src.height)
        val from = Rect((src.width - side) / 2, (src.height - side) / 2, (src.width + side) / 2, (src.height + side) / 2)
        Bitmap.createBitmap(ART_PX, ART_PX, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(src, from, Rect(0, 0, ART_PX, ART_PX), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val ART_PX = 96
    }
}
