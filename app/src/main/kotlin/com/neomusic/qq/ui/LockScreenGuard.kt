package com.neomusic.qq.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import androidx.media3.exoplayer.ExoPlayer

/**
 * Protects background / screen-off track transitions with a short capped PARTIAL_WAKE_LOCK (15s max).
 */
object LockScreenGuard {
    private const val WAKE_LOCK_TIMEOUT_MS = 15_000L

    @Volatile
    private var powerManager: PowerManager? = null

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    fun init(context: Context) {
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerManager = pm
        if (pm != null && wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KtMusic:TrackTransition").apply {
                setReferenceCounted(false)
            }
        }
    }

    fun isScreenOff(): Boolean = powerManager?.isInteractive == false

    @SuppressLint("WakelockTimeout")
    fun acquireTransitionWakeLock() {
        runCatching {
            val wl = wakeLock ?: return
            if (!wl.isHeld) wl.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    fun onTrackReady(player: ExoPlayer) {
        runCatching {
            val wl = wakeLock
            if (wl != null && wl.isHeld && player.isPlaying) {
                wl.release()
            }
        }
    }
}
