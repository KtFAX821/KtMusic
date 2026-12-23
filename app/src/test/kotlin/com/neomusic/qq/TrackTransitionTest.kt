package com.neomusic.qq

import com.neomusic.qq.ui.TrackTransitionConfig
import com.neomusic.qq.ui.computeTrackDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackTransitionTest {

    @Test
    fun matchesSilky460msSpecParameters() {
        assertEquals(460, TrackTransitionConfig.DURATION_MS)
        assertEquals(330, TrackTransitionConfig.EXIT_DURATION_MS)
        assertEquals(0.36f, TrackTransitionConfig.SLIDE_FRACTION, 0.0001f)
        assertEquals(0.87f, TrackTransitionConfig.EXIT_SCALE, 0.0001f)
        assertEquals(0.90f, TrackTransitionConfig.ENTER_SCALE, 0.0001f)
        assertEquals(45, TrackTransitionConfig.TEXT_DELAY_MS)
    }

    @Test
    fun computesForwardAndBackwardDirectionsIncludingWrapAround() {
        assertEquals(1, computeTrackDirection(prevIndex = 0, nextIndex = 1, queueSize = 5))
        assertEquals(-1, computeTrackDirection(prevIndex = 3, nextIndex = 2, queueSize = 5))
        // Queue wrap-around: last -> first is next (+1), first -> last is previous (-1)
        assertEquals(1, computeTrackDirection(prevIndex = 4, nextIndex = 0, queueSize = 5))
        assertEquals(-1, computeTrackDirection(prevIndex = 0, nextIndex = 4, queueSize = 5))
        // Fallback / invalid indices default to forward (+1)
        assertEquals(1, computeTrackDirection(prevIndex = -1, nextIndex = 0, queueSize = 5))
        assertEquals(1, computeTrackDirection(prevIndex = 2, nextIndex = 2, queueSize = 5))
    }
}
