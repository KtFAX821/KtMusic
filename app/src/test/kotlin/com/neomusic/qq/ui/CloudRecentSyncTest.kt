package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.Song
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CloudRecentSyncTest {

    @Before
    fun setUp() {
        CloudRecentSync.resetForTest()
        CloudPlayReporter.resetForTest()
        ListeningStats.resetForTest()
    }

    private fun song(id: Long, mid: String, title: String) = Song(
        id = id,
        mid = mid,
        title = title,
        artists = listOf(ArtistRef(id = 1L, mid = "ar1", name = "歌手A")),
        albumId = 10L,
        albumMid = "alb1",
        albumName = "专辑A",
        durationMs = 210_000L,
        mediaMid = mid,
    )

    @Test
    fun firstSync_importsOnlyMissingCloudSongsWithoutDuplicatingLocal() {
        val local = listOf(
            song(1L, "mid_local_1", "本地歌1"),
            song(2L, "mid_shared", "共同歌"),
        )
        val cloud = listOf(
            CloudRecentTrack(song(3L, "mid_cloud_new", "云端新歌"), listenCnt = 1, lastTimeSec = 1700000200L),
            CloudRecentTrack(song(2L, "mid_shared", "共同歌"), listenCnt = 2, lastTimeSec = 1700000100L),
        )

        val plan = CloudRecentSync.computeIncrementalMerge(
            cloudTracks = cloud,
            localSongs = local,
            lastSyncedCloudTimeSec = 0L,
        )

        assertTrue(plan.changed)
        assertEquals(listOf("mid_cloud_new"), plan.newlyAddedSongs.map { it.mid })
        assertEquals(
            listOf("mid_cloud_new", "mid_local_1", "mid_shared"),
            plan.mergedRecentList.map { it.mid },
        )
        assertEquals(1700000200L, plan.nextWatermarkSec)
    }

    @Test
    fun incrementalSync_pullsOnlyTracksNewerThanWatermark_andNeverTouchesListeningStats() {
        val local = listOf(
            song(1L, "mid_old_1", "旧歌1"),
            song(2L, "mid_old_2", "旧歌2"),
        )
        val cloud = listOf(
            CloudRecentTrack(song(4L, "mid_new_2", "刚听的歌2"), listenCnt = 1, lastTimeSec = 1700000500L),
            CloudRecentTrack(song(3L, "mid_new_1", "刚听的歌1"), listenCnt = 1, lastTimeSec = 1700000400L),
            CloudRecentTrack(song(1L, "mid_old_1", "旧歌1"), listenCnt = 3, lastTimeSec = 1700000200L),
        )

        val plan = CloudRecentSync.computeIncrementalMerge(
            cloudTracks = cloud,
            localSongs = local,
            lastSyncedCloudTimeSec = 1700000300L,
        )

        assertTrue(plan.changed)
        assertEquals(listOf("mid_new_2", "mid_new_1"), plan.newlyAddedSongs.map { it.mid })
        assertEquals(
            listOf("mid_new_2", "mid_new_1", "mid_old_1", "mid_old_2"),
            plan.mergedRecentList.map { it.mid },
        )
        assertEquals(1700000500L, plan.nextWatermarkSec)

        // 严格验证：云端最近播放同步绝不累计本地「听歌数据」
        val statsSnap = ListeningStats.buildSnapshot(StatsRange.ALL)
        assertEquals(0L, statsSnap.totalMs)
        assertEquals(0, statsSnap.totalPlays)
        assertTrue(statsSnap.topSongs.isEmpty())
    }

    @Test
    fun incrementalSync_noNewCloudTracks_returnsUnchanged() {
        val local = listOf(song(1L, "mid_a", "歌A"))
        val cloud = listOf(
            CloudRecentTrack(song(1L, "mid_a", "歌A"), listenCnt = 1, lastTimeSec = 1700000300L),
        )

        val plan = CloudRecentSync.computeIncrementalMerge(
            cloudTracks = cloud,
            localSongs = local,
            lastSyncedCloudTimeSec = 1700000300L,
            lastSyncedTopMids = setOf("mid_a"),
        )

        assertFalse(plan.changed)
        assertTrue(plan.newlyAddedSongs.isEmpty())
        assertEquals(local, plan.mergedRecentList)
    }

    @Test
    fun fetchCloudRecentTracks_parsesFullSongMetadataFromQQMusicResponse() {
        val respJson = """
            {
              "code": 0,
              "music.musicasset.PlayRecentlyRead.GetPlayRecentlyInfo": {
                "code": 0,
                "data": {
                  "code": 0,
                  "data": {
                    "songList": [
                      {
                        "lastTime": 1700000999,
                        "listenCnt": 4,
                        "track": {
                          "id": 97773,
                          "mid": "001OyHbk2MSIi4",
                          "name": "晴天",
                          "subtitle": "Live",
                          "interval": 269,
                          "file": { "media_mid": "001OyHbk2MSIi4_m" },
                          "album": { "id": 8220, "mid": "000MkMni19ClKG", "name": "叶惠美" },
                          "singer": [
                            { "id": 4558, "mid": "0025NhlN2yWrP4", "name": "周杰伦" }
                          ]
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(respJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            }
            .build()

        val cred = QQCredential("2986845860", "Q_H_L_testkey", "uin=2986845860; qm_keyst=Q_H_L_testkey")
        val result = CloudPlayReporter.fetchCloudRecentTracks(
            cred = cred,
            limit = 10,
            endpoint = "https://u6.y.qq.com/cgi-bin/musicu.fcg",
            client = mockClient,
        )
        assertTrue(result.isSuccess)
        val list = result.getOrThrow()
        assertEquals(1, list.size)
        val item = list[0]
        assertEquals(1700000999L, item.lastTimeSec)
        assertEquals(4, item.listenCnt)
        assertEquals(97773L, item.song.id)
        assertEquals("001OyHbk2MSIi4", item.song.mid)
        assertEquals("晴天", item.song.title)
        assertEquals("周杰伦", item.song.artist)
        assertEquals("000MkMni19ClKG", item.song.albumMid)
        assertEquals("叶惠美", item.song.albumName)
        assertEquals(269_000L, item.song.durationMs)
        assertEquals("001OyHbk2MSIi4_m", item.song.mediaMid)
    }
}
