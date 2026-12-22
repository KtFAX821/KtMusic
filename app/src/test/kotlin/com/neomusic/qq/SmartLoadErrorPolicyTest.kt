package com.neomusic.qq

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.neomusic.qq.ui.SmartLoadErrorPolicy
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class SmartLoadErrorPolicyTest {

    private fun makeInfo(ex: IOException, errorCount: Int): LoadErrorHandlingPolicy.LoadErrorInfo {
        val loadEvent = LoadEventInfo(1L, DataSpec(Uri.EMPTY), 0L)
        val mediaLoad = MediaLoadData(C.DATA_TYPE_MEDIA)
        return LoadErrorHandlingPolicy.LoadErrorInfo(loadEvent, mediaLoad, ex, errorCount)
    }

    private fun httpErr(code: Int): HttpDataSource.InvalidResponseCodeException =
        HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            emptyMap(),
            DataSpec(Uri.EMPTY),
            ByteArray(0),
        )

    @Test
    fun `5xx retries at 500ms then 1500ms then stops`() {
        val policy = SmartLoadErrorPolicy(isOnlineProvider = { true })
        assertEquals(500L, policy.getRetryDelayMsFor(makeInfo(httpErr(502), 1)))
        assertEquals(1500L, policy.getRetryDelayMsFor(makeInfo(httpErr(503), 2)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(makeInfo(httpErr(500), 3)))
    }

    @Test
    fun `401 403 404 410 fail immediately without Media3 retry`() {
        val policy = SmartLoadErrorPolicy(isOnlineProvider = { true })
        for (code in listOf(401, 403, 404, 410)) {
            assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(makeInfo(httpErr(code), 1)))
        }
    }

    @Test
    fun `generic IO retries once at 400ms when online and never when offline`() {
        val onlinePolicy = SmartLoadErrorPolicy(isOnlineProvider = { true })
        assertEquals(400L, onlinePolicy.getRetryDelayMsFor(makeInfo(IOException("reset"), 1)))
        assertEquals(C.TIME_UNSET, onlinePolicy.getRetryDelayMsFor(makeInfo(IOException("reset"), 2)))

        val offlinePolicy = SmartLoadErrorPolicy(isOnlineProvider = { false })
        assertEquals(C.TIME_UNSET, offlinePolicy.getRetryDelayMsFor(makeInfo(IOException("offline"), 1)))
    }
}
