package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackResumeStoreTest {

    private fun fakeSong(i: Int) = Song(
        id = 1000L + i,
        mid = "MID_$i",
        title = "Song $i",
        artists = listOf(ArtistRef(id = i.toLong(), mid = "AMID_$i", name = "Artist $i")),
        albumId = 2000L + i,
        albumMid = "ALB_$i",
        albumName = "Album $i",
        durationMs = 240_000L,
        mediaMid = "MMID_$i",
    )

    @Test
    fun serializeAndDeserializePreservesQueueIndexAndPosition() {
        val snap = PlaybackResumeSnapshot(
            queue = listOf(fakeSong(1), fakeSong(2), fakeSong(3)),
            currentIndex = 1,
            songMid = "MID_2",
            positionMs = 125_400L,
            durationMs = 240_000L,
            savedAtMs = 1_766_800_000_000L,
        )
        val raw = PlaybackResumeStore.serialize(snap)
        val restored = PlaybackResumeStore.deserialize(raw)
        assertNotNull(restored)
        assertEquals(3, restored!!.queue.size)
        assertEquals(1, restored.currentIndex)
        assertEquals("MID_2", restored.songMid)
        assertEquals(125_400L, restored.positionMs)
        assertEquals("Song 2", restored.queue[1].title)
        assertEquals("Artist 2", restored.queue[1].artist)
        assertEquals("ALB_2", restored.queue[1].albumMid)
    }

    @Test
    fun sliceQueueWindowCentersAroundCurrentTrackForHugePlaylists() {
        val huge = (0 until 300).map { fakeSong(it) }
        val (window, newIdx) = PlaybackResumeStore.sliceQueueWindow(huge, 180, maxSize = 120)
        assertEquals(120, window.size)
        assertEquals("MID_180", window[newIdx].mid)

        val (tailWin, tailIdx) = PlaybackResumeStore.sliceQueueWindow(huge, 295, maxSize = 120)
        assertEquals(120, tailWin.size)
        assertEquals("MID_295", tailWin[tailIdx].mid)
    }

    @Test
    fun clampResumePositionIgnoresTooEarlyAndNearEnd() {
        assertEquals(0L, PlaybackResumeStore.clampResumePosition(800L, 240_000L))
        assertEquals(95_000L, PlaybackResumeStore.clampResumePosition(95_000L, 240_000L))
        assertEquals(0L, PlaybackResumeStore.clampResumePosition(239_000L, 240_000L))
        assertNull(PlaybackResumeStore.deserialize("not-json"))
    }
}
