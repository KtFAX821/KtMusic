package com.neomusic.qq.ui

import android.app.KeyguardManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * 锁屏 / 息屏切歌保活守卫：
 * 1. 同时检测息屏（!PowerManager.isInteractive）与锁屏（KeyguardManager.isKeyguardLocked），
 *    解决锁屏亮屏状态下点击下一首时被误判为前台、淡入协程被冻结导致音量停在 0 或切歌卡死的问题。
 * 2. 切歌过渡期同时持有 PARTIAL_WAKE_LOCK（30s 上限）与 WifiLock，防止系统 Doze / 后台冻结
 *    中断 QQ 音乐音源解析（api.streamUrl）与音频流建连。
 * 3. 新曲进入 STATE_READY 后自动恢复满音量、确保 playWhenReady 并释放过渡锁。
 */
object LockScreenGuard {
    private const val TRANSITION_LOCK_TIMEOUT_MS = 30_000L

    @Volatile
    @JvmField
    var sPowerManager: PowerManager? = null

    @Volatile
    @JvmField
    var sKeyguardManager: KeyguardManager? = null

    @Volatile
    @JvmField
    var sWakeLock: PowerManager.WakeLock? = null

    @Volatile
    @JvmField
    var sWifiLock: WifiManager.WifiLock? = null

    @JvmStatic
    fun init(context: Context?) {
        if (context == null) return
        runCatching {
            val appCtx = context.applicationContext ?: context
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                sPowerManager = pm
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KtMusic:TrackSwitch")
                wl.setReferenceCounted(false)
                sWakeLock = wl
            }
            sKeyguardManager = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                val wifiLock = wm.createWifiLock(mode, "KtMusic:TrackSwitchWifi")
                wifiLock.setReferenceCounted(false)
                sWifiLock = wifiLock
            }
        }
    }

    @JvmStatic
    fun acquireTransitionWakeLock() {
        runCatching {
            sWakeLock?.acquire(TRANSITION_LOCK_TIMEOUT_MS)
        }
        runCatching {
            val wl = sWifiLock
            if (wl != null && !wl.isHeld) {
                wl.acquire()
            }
        }
    }

    /**
     * 息屏或处于锁屏界面（Keyguard 锁定）均返回 true，
     * 避免锁屏亮屏切歌时走易被冻结的 16ms 淡入动画协程。
     */
    @JvmStatic
    fun isScreenOff(): Boolean {
        val nonInteractive = runCatching {
            val pm = sPowerManager
            pm != null && !pm.isInteractive
        }.getOrDefault(false)
        if (nonInteractive) return true

        val keyguardLocked = runCatching {
            val km = sKeyguardManager
            km != null && km.isKeyguardLocked
        }.getOrDefault(false)
        return keyguardLocked
    }

    @JvmStatic
    fun onTrackReady(player: ExoPlayer?) {
        runCatching {
            if (player != null) {
                if (isScreenOff() || player.volume < 0.05f) {
                    player.volume = 1.0f
                }
                if (player.playWhenReady && !player.isPlaying && player.playbackState == Player.STATE_READY) {
                    player.play()
                }
            }
        }
        releaseLocks()
    }

    @JvmStatic
    fun releaseLocks() {
        runCatching {
            val wl = sWakeLock
            if (wl != null && wl.isHeld) wl.release()
        }
        runCatching {
            val wfl = sWifiLock
            if (wfl != null && wfl.isHeld) wfl.release()
        }
    }
}
