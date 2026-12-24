package com.neomusic.qq

import com.neomusic.qq.data.qq.Album
import com.neomusic.qq.data.qq.ArtistAlbumSync
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.ui.FavoriteAlbums
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FavoriteAlbumsTest {

    @Before
    fun setUp() {
        FavoriteAlbums.resetForTest()
    }

    @Test
    fun `toggles album favorite and persists json round-trip`() {
        val album = Album(
            id = 1001L,
            mid = "000ALBUM1",
            title = "叶惠美",
            artist = "周杰伦",
            artwork = "https://example.invalid/alb.jpg",
            publishDate = "2003-07-31",
        )

        assertTrue(FavoriteAlbums.toggleAlbum(album))
        assertTrue(FavoriteAlbums.isAlbumFavorite("000ALBUM1"))
        assertEquals(1, FavoriteAlbums.albumsState.value.size)

        val json = FavoriteAlbums.serializeAlbumsToJson()
        FavoriteAlbums.resetForTest()
        FavoriteAlbums.loadAlbumsFromJson(json)
        FavoriteAlbums.mergeRemoteAlbums(emptyList())

        assertTrue(json.contains("000ALBUM1"))
        assertTrue(json.contains("叶惠美"))

        assertTrue(FavoriteAlbums.isAlbumFavorite("000ALBUM1"))
        // Unfavorite records removal tombstone so remote sync won't resurrect it
        assertFalse(FavoriteAlbums.toggleAlbum(album))
        assertFalse(FavoriteAlbums.isAlbumFavorite("000ALBUM1"))
        FavoriteAlbums.mergeRemoteAlbums(listOf(album))
        assertFalse(FavoriteAlbums.isAlbumFavorite("000ALBUM1"))
    }

    @Test
    fun `computes non-constant g_tk from music key and parses followed artists`() {
        val cred = QQCredential(
            uin = "123456",
            musicKey = "Q_H_L_63k3TestKey123",
            cookie = "uin=123456; qm_keyst=Q_H_L_63k3TestKey123",
        )
        val gtk = ArtistAlbumSync.computeGTk(cred)
        assertTrue(gtk != 5381 && gtk > 0)

        val sample = Json.parseToJsonElement(
            """
            {
              "code": 0,
              "list": [
                {"singer_id": 4558, "singer_mid": "0025NhlN2yWrP4", "singer_name": "周杰伦"},
                {"singer_id": 4558, "singer_mid": "0025NhlN2yWrP4", "singer_name": "周杰伦"},
                {"singer_id": 159, "singer_mid": "001BLpXF2DyJe2", "singer_name": "林俊杰"}
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val artists = ArtistAlbumSync.parseFollowedArtistsJson(sample)
        assertEquals(2, artists.size)
        assertEquals("0025NhlN2yWrP4", artists[0].mid)
        assertEquals("周杰伦", artists[0].name)
        assertEquals("001BLpXF2DyJe2", artists[1].mid)
    }

    @Test
    fun `merges remote followed artists without duplicates`() {
        val a1 = ArtistRef(id = 1L, mid = "M1", name = "RADWIMPS")
        val a2 = ArtistRef(id = 2L, mid = "M2", name = "Aimer")
        FavoriteAlbums.mergeRemoteArtists(listOf(a1, a2, a1), clearOverrideForMid = null)
        val json = FavoriteAlbums.serializeArtistsToJson()
        assertTrue(json.contains("RADWIMPS"))
        assertTrue(json.contains("Aimer"))
    }

    @Test
    fun `updates playlist and favorites cover artwork immediately on add`() {
        val liked = com.neomusic.qq.data.qq.Playlist(
            id = 100L,
            title = "我喜欢",
            artwork = "https://example.invalid/old_liked.jpg",
            trackCount = 12,
            isFavorites = true,
            dirid = 201L,
        )
        val custom = com.neomusic.qq.data.qq.Playlist(
            id = 200L,
            title = "深夜电台",
            artwork = "https://example.invalid/old_custom.jpg",
            trackCount = 5,
            dirid = 9L,
        )
        val newCover = "https://example.invalid/latest_single.jpg"
        val updatedCustom = com.neomusic.qq.ui.PlaylistCoverSync.updatePlaylistsWithCover(
            playlists = listOf(liked, custom),
            target = custom,
            newCover = newCover,
            newTrackCount = null,
            deltaIfUnknown = 1,
        )
        assertEquals("https://example.invalid/old_liked.jpg", updatedCustom[0].artwork)
        assertEquals(newCover, updatedCustom[1].artwork)
        assertEquals(6, updatedCustom[1].trackCount)

        val updatedLiked = com.neomusic.qq.ui.PlaylistCoverSync.updatePlaylistsWithCover(
            playlists = listOf(liked, custom),
            target = liked,
            newCover = newCover,
            newTrackCount = 13,
            deltaIfUnknown = 1,
        )
        assertEquals(newCover, updatedLiked[0].artwork)
        assertEquals(13, updatedLiked[0].trackCount)
        assertTrue(com.neomusic.qq.ui.PlaylistCoverSync.isFavoritesPlaylist(liked))
    }

    @Test
    fun `prevents currently playing non-radio song from polluting radio cover`() {
        val radioSong = com.neomusic.qq.data.qq.Song(
            id = 5001L,
            mid = "RADIO_MID_1",
            title = "电台曲目",
            artists = listOf(ArtistRef(1L, "S1", "歌手A")),
        )
        val normalSong = com.neomusic.qq.data.qq.Song(
            id = 9001L,
            mid = "NORMAL_MID_1",
            title = "普通播放曲目",
            artists = listOf(ArtistRef(2L, "S2", "歌手B")),
        )
        com.neomusic.qq.ui.PlaylistCoverSync.recordGuardedRadioSongs(listOf(radioSong), replace = true)
        assertTrue(com.neomusic.qq.ui.PlaylistCoverSync.isGuardedRadioSong(radioSong))
        assertFalse(com.neomusic.qq.ui.PlaylistCoverSync.isGuardedRadioSong(normalSong))
    }

    @Test
    fun `parses GetFollowSingerList RPC response for followed artists`() {
        val sample = Json.parseToJsonElement(
            """
            {
              "List": [
                {"Id": 4558, "Mid": "0025NhlN2yWrP4", "Name": "周杰伦", "Pic": "https://example.invalid/jay.jpg"},
                {"Id": 159, "Mid": "001BLpXF2DyJe2", "Name": "林俊杰"}
              ]
            }
            """.trimIndent(),
        ).jsonObject
        val artists = ArtistAlbumSync.parseFollowedArtistsJson(sample)
        assertEquals(2, artists.size)
        assertEquals("0025NhlN2yWrP4", artists[0].mid)
        assertEquals("周杰伦", artists[0].name)
        assertEquals("https://example.invalid/jay.jpg", artists[0].artwork)
        assertEquals("001BLpXF2DyJe2", artists[1].mid)
    }

    @Test
    fun `parses collected playlists from both GetPlaylistFavInfo_v2 v_list and legacy cdlist`() {
        val modern = Json.parseToJsonElement(
            """
            {
              "v_list": [
                {"tid": 8801, "name": "夜跑清单", "nickname": "KtFAX", "logo": "https://example.invalid/p1.jpg", "songnum": 32},
                {"dirId": 8802, "dirName": "ACG 精选", "creatorName": "UserB", "bigpicUrl": "https://example.invalid/p2.jpg", "songNum": 18}
              ],
              "hasmore": 0
            }
            """.trimIndent(),
        ).jsonObject
        val modernList = ArtistAlbumSync.parseCollectedPlaylistsJson(modern)
        assertEquals(2, modernList.size)
        assertEquals(8801L, modernList[0].id)
        assertEquals("夜跑清单", modernList[0].title)
        assertEquals(32, modernList[0].trackCount)
        assertTrue(modernList[0].isSubscribed)
        assertEquals(8802L, modernList[1].id)
        assertEquals("ACG 精选", modernList[1].title)

        val legacy = Json.parseToJsonElement(
            """
            {
              "cdlist": [
                {"dissid": "9901", "dissname": "古典合集", "nickname": "Tester", "logo": "https://example.invalid/p3.jpg", "songnum": 45}
              ]
            }
            """.trimIndent(),
        ).jsonObject
        val legacyList = ArtistAlbumSync.parseCollectedPlaylistsJson(legacy)
        assertEquals(1, legacyList.size)
        assertEquals(9901L, legacyList[0].id)
        assertEquals("古典合集", legacyList[0].title)
        assertEquals(45, legacyList[0].trackCount)
    }

    @Test
    fun `extracts encrypt_uin from profile homepage response`() {
        val raw = """{"code":0,"data":{"creator":{"nick":"Kt","encrypt_uin":"ow4z7KCloK4A"}}}"""
        assertEquals("ow4z7KCloK4A", ArtistAlbumSync.extractEncryptUinFromText(raw))
    }

    @Test
    fun `flags throttled CDN throughput below watchdog threshold`() {
        assertTrue(com.neomusic.qq.data.qq.FastAudioDataSource.isSlowThroughput(32L * 1024L))
        assertTrue(com.neomusic.qq.data.qq.FastAudioDataSource.isSlowThroughput(95L * 1024L))
        assertFalse(com.neomusic.qq.data.qq.FastAudioDataSource.isSlowThroughput(96L * 1024L))
        assertFalse(com.neomusic.qq.data.qq.FastAudioDataSource.isSlowThroughput(1_500L * 1024L))
    }

    @Test
    fun `parses GetFollowSingerList uppercase MID and nested Singer objects`() {
        val upper = Json.parseToJsonElement(
            """
            {
              "List": [
                {"ID": 4558, "MID": "0025NhlN2yWrP4", "Name": "周杰伦", "Avatar": "https://example.invalid/j.jpg"},
                {"Singer": {"SingerID": 159, "SingerMID": "001BLpXF2DyJe2", "SingerName": "林俊杰"}}
              ]
            }
            """.trimIndent(),
        ).jsonObject
        val artists = ArtistAlbumSync.parseFollowedArtistsJson(upper)
        assertEquals(2, artists.size)
        assertEquals("0025NhlN2yWrP4", artists[0].mid)
        assertEquals("周杰伦", artists[0].name)
        assertEquals("https://example.invalid/j.jpg", artists[0].artwork)
        assertEquals("001BLpXF2DyJe2", artists[1].mid)
        assertEquals("林俊杰", artists[1].name)

        val customWrapper = Json.parseToJsonElement(
            """
            {
              "data": {
                "FollowSingerVec": [
                  {"singer_mid": "003DBAjk2MMfhR", "singer_name": "陈奕迅"}
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject
        val fallbackArtists = ArtistAlbumSync.parseFollowedArtistsJson(customWrapper)
        assertEquals(1, fallbackArtists.size)
        assertEquals("003DBAjk2MMfhR", fallbackArtists[0].mid)
        assertEquals("陈奕迅", fallbackArtists[0].name)
    }
}
