package com.neomusic.qq.ui

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Classified Media3 retry policy:
 * - 5xx server errors: retry at 500ms, then 1500ms (max 2 retries).
 * - 401/403/404/410 auth/expiry errors: fail immediately so [PlaybackRecovery] refreshes URL / switches CDN.
 * - Generic IO errors: single 400ms retry when online, then hand off to upper recovery.
 */
@UnstableApi
class SmartLoadErrorPolicy(
    private val isOnlineProvider: () -> Boolean = { true },
) : DefaultLoadErrorHandlingPolicy() {

    fun computeRetryDelayMs(httpResponseCode: Int?, errorCount: Int): Long {
        if (errorCount > 2) return C.TIME_UNSET
        if (httpResponseCode != null) {
            return when {
                httpResponseCode in 500..599 -> if (errorCount == 1) 500L else 1500L
                httpResponseCode == 401 || httpResponseCode == 403 || httpResponseCode == 404 || httpResponseCode == 410 -> C.TIME_UNSET
                else -> C.TIME_UNSET
            }
        }
        if (!isOnlineProvider()) return C.TIME_UNSET
        return if (errorCount == 1) 400L else C.TIME_UNSET
    }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val code = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return computeRetryDelayMs(code, loadErrorInfo.errorCount)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = 2
}
