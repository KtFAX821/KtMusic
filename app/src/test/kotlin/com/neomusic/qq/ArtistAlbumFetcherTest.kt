package com.neomusic.qq

import com.neomusic.qq.data.qq.Album
import com.neomusic.qq.data.qq.ArtistAlbumFetcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistAlbumFetcherTest {

    private fun fakeAlbum(idx: Int) = Album(
        id = idx.toLong(),
        mid = "ALBUM_%04d".format(idx),
        title = "Album $idx",
        artist = "Artist",
        artwork = null,
        publishDate = "2025-01-01",
        trackCount = 10,
    )

    @Test
    fun `paginates all pages beyond 20 using adaptive cursor`() = runBlocking {
        // Simulate server capping page size at 30 even when num=80 is requested, total=75
        val all = (1..75).map { fakeAlbum(it) }
        val requestedBegins = mutableListOf<Int>()

        val result = ArtistAlbumFetcher.fetchAllPages { begin, _ ->
            requestedBegins += begin
            val slice = all.drop(begin).take(30)
            ArtistAlbumFetcher.AlbumPage(albums = slice, rawCount = slice.size, total = 75)
        }

        assertEquals(75, result.albums.size)
        assertEquals(75, result.reportedTotal)
        assertEquals(listOf(0, 30, 60), requestedBegins)
        assertEquals("ALBUM_0001", result.albums.first().mid)
        assertEquals("ALBUM_0075", result.albums.last().mid)
    }

    @Test
    fun `stops immediately when server repeats same page`() = runBlocking {
        val page1 = (1..20).map { fakeAlbum(it) }
        var calls = 0

        val result = ArtistAlbumFetcher.fetchAllPages { _, _ ->
            calls++
            ArtistAlbumFetcher.AlbumPage(albums = page1, rawCount = 20, total = 100)
        }

        assertEquals(20, result.albums.size)
        assertEquals(2, calls)
    }

    @Test
    fun `preserves already fetched pages if later page throws`() = runBlocking {
        val all = (1..60).map { fakeAlbum(it) }
        val result = ArtistAlbumFetcher.fetchAllPages { begin, _ ->
            if (begin >= 30) throw RuntimeException("network blip")
            val slice = all.drop(begin).take(30)
            ArtistAlbumFetcher.AlbumPage(albums = slice, rawCount = slice.size, total = 60)
        }

        assertEquals(30, result.albums.size)
        assertEquals(60, result.reportedTotal)
    }

    @Test
    fun `parses both MusicHall albumList and legacy list schemas`() {
        val musicHallJson = Json.parseToJsonElement(
            """
            {
              "singerAlbum": {
                "data": {
                  "total": 42,
                  "albumList": [
                    {
                      "albumID": 101,
                      "albumMid": "001ABC",
                      "albumName": "Modern EP",
                      "singerName": "Singer A",
                      "publishDate": "2026-05-01",
                      "totalNum": 6
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val p1 = ArtistAlbumFetcher.parseAlbumPage(musicHallJson)
        assertEquals(42, p1.total)
        assertEquals(1, p1.rawCount)
        assertEquals("001ABC", p1.albums.single().mid)
        assertEquals("Modern EP", p1.albums.single().title)
        assertEquals(6, p1.albums.single().trackCount)

        val legacyJson = Json.parseToJsonElement(
            """
            {
              "singerAlbum": {
                "data": {
                  "total": 18,
                  "list": [
                    {
                      "album_id": 202,
                      "album_mid": "002XYZ",
                      "album_name": "Classic LP",
                      "singer_name": "Singer B",
                      "pub_time": "2018-09-10",
                      "song_count": 12
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val p2 = ArtistAlbumFetcher.parseAlbumPage(legacyJson)
        assertEquals(18, p2.total)
        assertEquals("002XYZ", p2.albums.single().mid)
        assertEquals("Classic LP", p2.albums.single().title)
        assertEquals(12, p2.albums.single().trackCount)
    }

    @Test
    fun `mergeUnique preserves order and deduplicates by mid`() {
        val primary = listOf(fakeAlbum(1), fakeAlbum(2))
        val fallback = listOf(fakeAlbum(2), fakeAlbum(3), fakeAlbum(1), fakeAlbum(4))
        val merged = ArtistAlbumFetcher.mergeUnique(primary, fallback)
        assertEquals(listOf("ALBUM_0001", "ALBUM_0002", "ALBUM_0003", "ALBUM_0004"), merged.map { it.mid })
        assertTrue(merged.size == 4)
    }
}
