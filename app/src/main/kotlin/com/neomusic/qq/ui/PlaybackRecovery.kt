package com.neomusic.qq.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.neomusic.qq.data.qq.CdnRacer

interface RetryScheduler {
    fun post(action: Runnable)
    fun postDelayed(delayMs: Long, action: Runnable)
    fun remove(action: Runnable)
}

class MainHandlerScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : RetryScheduler {
    override fun post(action: Runnable) { handler.post(action) }
    override fun postDelayed(delayMs: Long, action: Runnable) { handler.postDelayed(action, delayMs) }
    override fun remove(action: Runnable) { handler.removeCallbacks(action) }
}

/**
 * Pure state machine for playback recovery:
 * - Handles 2008 cache corruption with immediate CDN switch + resume.
 * - Suspends while offline and auto-resumes when network becomes available.
 * - Retries online errors with 1s / 3s / 6s backoff (max 3 retries), marking failed CDN host.
 * - On STATE_READY, resets retry count and returns pending seek position to restore.
 */
class PlaybackRecoveryController(
    private val scheduler: RetryScheduler = MainHandlerScheduler(),
    private val onMarkHostFailed: (String) -> Unit = { CdnRacer.markFailed(it) },
    private val onRecordError: () -> Unit = { PlaybackMetrics.recordError() },
) {
    companion object {
        const val ERROR_CODE_CACHE_OUT_OF_RANGE = 2008
        val RETRY_DELAYS_MS = longArrayOf(1000L, 3000L, 6000L)
    }

    @Volatile
    var isOnline: Boolean = true
        private set

    var retryCount: Int = 0
        private set

    var pendingResumePosMs: Long = -1L
        private set

    var waitingForNetwork: Boolean = false
        private set

    private var pendingTask: Runnable? = null
    private var retryCallback: ((resumePosMs: Long, switchCdn: Boolean) -> Unit)? = null

    fun setRetryCallback(cb: (resumePosMs: Long, switchCdn: Boolean) -> Unit) {
        retryCallback = cb
    }

    fun onNetworkAvailable() {
        isOnline = true
        if (waitingForNetwork) {
            waitingForNetwork = false
            val pos = pendingResumePosMs
            val cb = retryCallback ?: return
            scheduler.post(Runnable { cb(pos, true) })
        }
    }

    fun onNetworkLost(hasOtherActiveNetwork: Boolean) {
        isOnline = hasOtherActiveNetwork
    }

    fun onNetworkCapabilities(hasInternet: Boolean) {
        isOnline = hasInternet
    }

    /**
     * Call when player transitions to [Player.STATE_READY].
     * Returns the saved position (> 0) to seek back to, or -1L if no seek is needed.
     */
    fun onReadyState(): Long {
        retryCount = 0
        waitingForNetwork = false
        pendingTask?.let(scheduler::remove)
        pendingTask = null
        val target = pendingResumePosMs
        pendingResumePosMs = -1L
        return if (target > 0L) target else -1L
    }

    /**
     * Handles a playback failure. Returns true if recovery is scheduled/waiting, false if retries exhausted.
     */
    fun handleError(
        errorCode: Int,
        currentPositionMs: Long,
        currentHost: String?,
        onRetry: (resumePosMs: Long, switchCdn: Boolean) -> Unit,
    ): Boolean {
        retryCallback = onRetry
        onRecordError()
        val pos = maxOf(0L, currentPositionMs)
        pendingResumePosMs = pos
        if (!currentHost.isNullOrBlank()) {
            onMarkHostFailed(currentHost)
        }

        if (errorCode == ERROR_CODE_CACHE_OUT_OF_RANGE) {
            scheduler.post(Runnable { onRetry(pos, true) })
            return true
        }

        if (!isOnline) {
            waitingForNetwork = true
            return true
        }

        if (retryCount >= RETRY_DELAYS_MS.size) {
            retryCount = 0
            return false
        }

        val delayMs = RETRY_DELAYS_MS[retryCount++]
        pendingTask?.let(scheduler::remove)
        val task = Runnable { onRetry(pos, true) }
        pendingTask = task
        scheduler.postDelayed(delayMs, task)
        return true
    }
}

object PlaybackRecovery {
    private val controller = PlaybackRecoveryController()
    private var attachedCallback: ConnectivityManager.NetworkCallback? = null

    val isOnline: Boolean get() = controller.isOnline

    fun attach(
        context: Context,
        onRetryRequested: (resumePosMs: Long, switchCdn: Boolean) -> Unit,
    ) {
        controller.setRetryCallback(onRetryRequested)
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        if (attachedCallback != null) return

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = controller.onNetworkAvailable()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                controller.onNetworkCapabilities(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            override fun onLost(network: Network) = controller.onNetworkLost(cm.activeNetwork != null)
        }
        attachedCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    fun onPlayerState(player: ExoPlayer, state: Int) {
        if (state == Player.STATE_READY) {
            val seekPos = controller.onReadyState()
            if (seekPos > 0L) runCatching { player.seekTo(seekPos) }
            PlaybackMetrics.markFirstAudioReady()
            LockScreenGuard.onTrackReady(player)
        }
    }

    fun onPlaybackError(
        player: ExoPlayer,
        error: PlaybackException,
        currentHost: String?,
        onRetryRequested: (resumePosMs: Long, switchCdn: Boolean) -> Unit,
    ): Boolean = controller.handleError(error.errorCode, player.currentPosition, currentHost, onRetryRequested)
}
