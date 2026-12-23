package com.neomusic.qq.data.qq

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 歌手专辑全量分页拉取器：
 * 1. 优先使用新版 MusicHall RPC (`music.musichallAlbum.AlbumListServer` / `GetAlbumList`)，
 *    按 `num = 80` 自适应翻页（游标按实际返回条数 `begin += rawCount` 递增，兼容服务端任意单页上限）。
 * 2. 若主接口返回为空或条数低于其声明的 `total`，自动回退/补全旧版 `music.web_singer_info_svr` /
 *    `get_singer_album` 的分页结果，并按 `album.mid` 去重保序。
 * 3. 单页异常仅中断后续翻页，保留已拉取的全部专辑，避免整栏空白。
 */
object ArtistAlbumFetcher {
    internal const val PAGE_SIZE = 80
    internal const val MAX_PAGES = 15
    private const val MIN_FULL_PAGE_HINT = 20

    internal data class AlbumPage(
        val albums: List<Album>,
        val rawCount: Int,
        val total: Int?,
    )

    internal data class PaginatedResult(
        val albums: List<Album>,
        val reportedTotal: Int?,
    )

    @JvmStatic
    suspend fun fetchAlbums(
        discovery: QQMusicDiscovery,
        http: QQHttp,
        musicuUrl: String,
        mid: String,
        page: Int,
        cred: QQCredential?,
    ): List<Album> {
        if (mid.isBlank()) return emptyList()
        if (page > 1) {
            val offset = (page - 1) * PAGE_SIZE
            val primary = runCatching {
                fetchMusicHallPage(discovery, http, musicuUrl, mid, offset, PAGE_SIZE, cred)
            }.getOrNull()
            if (primary != null && primary.albums.isNotEmpty()) return primary.albums
            return runCatching {
                fetchLegacyPage(discovery, http, musicuUrl, mid, offset, PAGE_SIZE, cred).albums
            }.getOrDefault(emptyList())
        }

        val primary = fetchAllPages { begin, num ->
            fetchMusicHallPage(discovery, http, musicuUrl, mid, begin, num, cred)
        }
        val needFallback = primary.albums.isEmpty() ||
            (primary.reportedTotal != null && primary.reportedTotal > primary.albums.size)
        if (!needFallback) return primary.albums

        val legacy = fetchAllPages { begin, num ->
            fetchLegacyPage(discovery, http, musicuUrl, mid, begin, num, cred)
        }
        return mergeUnique(primary.albums, legacy.albums)
    }

    internal suspend fun fetchAllPages(
        maxPages: Int = MAX_PAGES,
        pageSize: Int = PAGE_SIZE,
        fetchPage: suspend (begin: Int, num: Int) -> AlbumPage,
    ): PaginatedResult {
        val seen = LinkedHashMap<String, Album>()
        var begin = 0
        var pages = 0
        var reportedTotal: Int? = null

        while (pages < maxPages) {
            val page = runCatching { fetchPage(begin, pageSize) }.getOrNull() ?: break
            if (page.total != null && page.total > 0) {
                reportedTotal = maxOf(reportedTotal ?: 0, page.total)
            }
            if (page.rawCount <= 0) break

            var added = 0
            for (album in page.albums) {
                if (album.mid.isNotBlank() && album.mid !in seen) {
                    seen[album.mid] = album
                    added++
                }
            }

            begin += page.rawCount
            pages++

            if (added == 0) break
            if (reportedTotal != null && begin >= reportedTotal) break
            if (reportedTotal == null && page.rawCount < MIN_FULL_PAGE_HINT) break
        }
        return PaginatedResult(seen.values.toList(), reportedTotal)
    }

    internal fun mergeUnique(primary: List<Album>, fallback: List<Album>): List<Album> {
        if (fallback.isEmpty()) return primary
        if (primary.isEmpty()) return fallback
        val seen = LinkedHashMap<String, Album>(primary.size + fallback.size)
        for (a in primary) {
            if (a.mid.isNotBlank()) seen.putIfAbsent(a.mid, a)
        }
        for (a in fallback) {
            if (a.mid.isNotBlank()) seen.putIfAbsent(a.mid, a)
        }
        return seen.values.toList()
    }

    private suspend fun fetchMusicHallPage(
        discovery: QQMusicDiscovery,
        http: QQHttp,
        musicuUrl: String,
        mid: String,
        begin: Int,
        num: Int,
        cred: QQCredential?,
    ): AlbumPage {
        val payload = discovery.musicuEnvelope(
            "singerAlbum",
            "music.musichallAlbum.AlbumListServer",
            "GetAlbumList",
            buildJsonObject {
                put("singerMid", mid)
                put("order", 1)
                put("begin", begin)
                put("num", num)
            },
            cred,
        )
        val body = http.postJson(musicuUrl, payload, cred)
        return parseAlbumPage(body)
    }

    private suspend fun fetchLegacyPage(
        discovery: QQMusicDiscovery,
        http: QQHttp,
        musicuUrl: String,
        mid: String,
        begin: Int,
        num: Int,
        cred: QQCredential?,
    ): AlbumPage {
        val payload = discovery.musicuEnvelope(
            "singerAlbum",
            "music.web_singer_info_svr",
            "get_singer_album",
            buildJsonObject {
                put("singermid", mid)
                put("order", "time")
                put("begin", begin)
                put("num", num)
                put("exstatus", 1)
            },
            cred,
        )
        val body = http.postJson(musicuUrl, payload, cred)
        return parseAlbumPage(body)
    }

    internal fun parseAlbumPage(body: JsonElement): AlbumPage {
        val data = body.obj()?.obj("singerAlbum")?.obj("data") ?: return AlbumPage(emptyList(), 0, null)
        val rows = (data.arr("albumList") ?: data.arr("list"))?.objects().orEmpty()
        val total = data.int("total") ?: data.int("totalNum")
        val albums = rows.mapNotNull { parseAlbumRow(it) }
        return AlbumPage(albums = albums, rawCount = rows.size, total = total)
    }

    internal fun parseAlbumRow(row: JsonObject): Album? {
        val target = row.obj("album") ?: row
        val albumMid = (target.str("albumMid")
            ?: target.str("albumMID")
            ?: target.str("album_mid")
            ?: target.str("mid"))
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val artistName = target.str("singerName")
            ?: target.str("singer_name")
            ?: target.arr("singers")?.objects()?.firstOrNull()?.str("name")
            ?: row.str("singerName")
            ?: row.str("singer_name")
            ?: ""
        return Album(
            id = target.long("albumID")
                ?: target.long("albumId")
                ?: target.long("album_id")
                ?: target.long("id")
                ?: 0L,
            mid = albumMid,
            title = target.str("albumName")
                ?: target.str("album_name")
                ?: target.str("name")
                ?: "",
            artist = artistName,
            artwork = albumArtwork(albumMid),
            publishDate = target.str("publishDate")
                ?: target.str("publish_date")
                ?: target.str("pub_time")
                ?: target.str("pubTime"),
            trackCount = target.int("totalNum")
                ?: target.int("song_count")
                ?: target.int("songnum")
                ?: target.int("songCount")
                ?: 0,
        )
    }
}
