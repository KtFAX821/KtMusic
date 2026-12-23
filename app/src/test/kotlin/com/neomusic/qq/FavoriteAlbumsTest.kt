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
}
