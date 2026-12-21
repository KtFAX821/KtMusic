package com.neomusic.qq.data.qq

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 搜索、歌手、专辑、榜单与歌单广场适配层（已脱敏）。
 *
 * 实际请求网关地址与封面资源根地址均通过 [MusicSourceConfig] 注入。
 */
class QQMusicDiscovery(private val api: QQMusicApi) {
    private val http get() = api.http

    suspend fun search(query: String, kind: SearchKind, page: Int, cred: QQCredential?): SearchResult {
        android.util.Log.d("QQSearch", "enter q=$query kind=$kind page=$page cred=${cred != null}")
        // 走 musicu（和收藏、播放同一套 comm/cookie）。老的 search_for_qq_cp 在浏览器 UA 下
        // 经常回 500，而且它属于网页接口，服务端分流不同。musicu 失败才回落老接口。
        val viaMusicu = runCatching { searchViaMusicu(query, kind, page, cred) }
            .onFailure { android.util.Log.w("QQSearch", "musicu 失败：${it.message}") }
            .getOrNull()
        if (viaMusicu != null && viaMusicu.items.isNotEmpty()) return viaMusicu
        return if (kind == SearchKind.PLAYLIST) searchPlaylists(query, page, cred)
        else searchTracks(query, kind, page, cred)
    }

    /** musicu 版搜索：`music.search.SearchCgiService / DoSearchForQQMusicDesktop`。 */
    private suspend fun searchViaMusicu(
        query: String,
        kind: SearchKind,
        page: Int,
        cred: QQCredential?,
    ): SearchResult? {
        if (cred == null) return null
        val type = when (kind) {
            SearchKind.SONG, SearchKind.COMBINED -> 0
            SearchKind.SINGER -> 1
            SearchKind.ALBUM -> 2
            SearchKind.PLAYLIST -> 3
        }
        // searchid 是一次性搜索会话 id（服务端不发它就按空结果回），remoteplace 指定搜索入口。
        fun build(method: String): String = buildJsonObject {
            put("comm", musicuWriteComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.search.SearchCgiService")
                put("method", method)
                put("param", buildJsonObject {
                    put("query", query)
                    put("num_per_page", 20)
                    put("page_num", page)
                    put("search_type", type)
                    put("grp", 1)
                })
            })
        }.toString()
        // 两个方法名都试：DoSearchForQQMusicDesktop 在新版客户端里被换成了 Search。
        var body = http.postJson(QQMusicApi.MUSICU, build("DoSearchForQQMusicDesktop"), musicuWriteCred(cred))
        var count = body.obj()?.obj("req_0")?.obj("data")?.obj("body")
            ?.obj("song")?.arr("list")?.size ?: 0
        if (count == 0) {
            val retry = runCatching { http.postJson(QQMusicApi.MUSICU, build("Search"), musicuWriteCred(cred)) }.getOrNull()
            if (retry != null) { body = retry; count = 0 }
        }
        android.util.Log.d("QQSearch", "raw=${body.toString().take(320)}")
        val data = body.obj()?.obj("req_0")?.obj("data")?.obj("body") ?: return null
        val items = when (kind) {
            SearchKind.SONG, SearchKind.COMBINED ->
                data.obj("song")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                    val mid = row.str("mid") ?: return@mapNotNull null
                    SearchItem(
                        kind = SearchKind.SONG,
                        id = row.long("id") ?: 0,
                        mid = mid,
                        title = row.str("name") ?: row.str("title").orEmpty(),
                        subtitle = row.arr("singer")?.objects().orEmpty()
                            .mapNotNull { it.str("name") }.joinToString(" / "),
                        artwork = albumArtwork(row.obj("album")?.str("mid")),
                    )
                }
            SearchKind.SINGER ->
                data.obj("singer")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                    val mid = row.str("mid") ?: row.str("singerMid") ?: return@mapNotNull null
                    SearchItem(
                        kind = SearchKind.SINGER,
                        id = row.long("id") ?: 0,
                        mid = mid,
                        title = row.str("name") ?: row.str("title").orEmpty(),
                        subtitle = "歌手",
                        artwork = artistArtwork(mid),
                    )
                }
            SearchKind.ALBUM ->
                data.obj("album")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                    val mid = row.str("mid") ?: return@mapNotNull null
                    SearchItem(
                        kind = SearchKind.ALBUM,
                        id = row.long("id") ?: 0,
                        mid = mid,
                        title = row.str("name") ?: row.str("title").orEmpty(),
                        subtitle = row.str("singerName").orEmpty(),
                        artwork = albumArtwork(mid),
                    )
                }
            SearchKind.PLAYLIST ->
                data.obj("songlist")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                    val id = row.long("dissid") ?: row.long("id") ?: return@mapNotNull null
                    SearchItem(
                        kind = SearchKind.PLAYLIST,
                        id = id,
                        mid = row.str("dissid"),
                        title = row.str("dissname") ?: row.str("name").orEmpty(),
                        subtitle = row.obj("creator")?.str("name").orEmpty(),
                        artwork = (row.str("imgurl") ?: row.str("logo"))?.let(::normalizeArtwork),
                    )
                }
        }
        android.util.Log.d("QQSearch", "musicu type=$type page=$page n=${items.size}")
        if (items.isEmpty()) return null
        return SearchResult(items, page, items.size >= 20)
    }

    private suspend fun searchTracks(query: String, kind: SearchKind, page: Int,
                                     cred: QQCredential?): SearchResult {
        val params = listOf(
            "format" to "json", "n" to "20", "p" to page.toString(), "w" to query,
            "cr" to "1", "g_tk" to "5381", "t" to kind.t.toString(),
        )
        // 这个 CGI 在 GET 下常被风控回 500；同一地址改 POST 表单往往正常，
        // 所以先 GET，失败（500/网络错）再 POST 一次。
        val body = try {
            http.getJson("${QQMusicApi.API}/soso/fcgi-bin/search_for_qq_cp", params, cred)
        } catch (error: Exception) {
            android.util.Log.w("QQSearch", "legacy GET 失败：${error.message}，改用 POST")
            http.postForm("${QQMusicApi.API}/soso/fcgi-bin/search_for_qq_cp", params, cred)
        }
        api.ensureSuccess(body)
        val data = body.obj()?.obj("data") ?: return SearchResult(emptyList(), page, false)
        val items: List<SearchItem> = when (kind) {
            SearchKind.SINGER -> data.obj("singer")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                val mid = row.str("singerMID") ?: return@mapNotNull null
                SearchItem(
                    kind = SearchKind.SINGER,
                    id = row.long("singerID") ?: 0,
                    mid = mid,
                    title = row.str("singerName").orEmpty(),
                    subtitle = "歌手 · ${row.int("songNum") ?: 0} 首",
                    // 这个接口给的字段名是全大写 singerMID，之前写成 singerMid 取到 null，才全是灰块。
                    artwork = artistArtwork(mid),
                )
            }
            SearchKind.ALBUM -> data.obj("album")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                val mid = row.str("albumMID") ?: return@mapNotNull null
                SearchItem(
                    kind = SearchKind.ALBUM,
                    id = row.long("albumID") ?: 0,
                    mid = mid,
                    title = row.str("albumName").orEmpty(),
                    subtitle = row.str("singerName").orEmpty(),
                    artwork = albumArtwork(mid),
                )
            }
            else -> data.obj("song")?.arr("list")?.objects().orEmpty().mapNotNull { row ->
                val song = parseSong(row) ?: return@mapNotNull null
                SearchItem(
                    kind = SearchKind.SONG,
                    id = song.id,
                    mid = song.mid,
                    title = song.title,
                    subtitle = song.artist,
                    artwork = song.artwork,
                    song = song,
                )
            }
        }
        return SearchResult(items, page, items.size >= 20)
    }

    private suspend fun searchPlaylists(query: String, page: Int, cred: QQCredential?): SearchResult {
        val body = http.getJson(
            "${QQMusicApi.API}/soso/fcgi-bin/client_music_search_songlist",
            listOf(
                "remoteplace" to "txt.yqq.playlist",
                "page_no" to (page - 1).toString(),
                "num_per_page" to "20",
                "query" to query,
            ),
            cred,
        )
        val data = body.obj()?.obj("data") ?: return SearchResult(emptyList(), page, false)
        val rows = data.arr("list")?.objects().orEmpty()
        val items = rows.mapNotNull { row ->
            val playlist = parsePlaylist(row, row.obj("creator")?.str("name").orEmpty(), false)
                ?: return@mapNotNull null
            SearchItem(
                kind = SearchKind.PLAYLIST,
                id = playlist.id,
                mid = null,
                title = playlist.title,
                subtitle = playlist.creator,
                artwork = playlist.artwork,
            )
        }
        return SearchResult(items, page, items.size >= 20)
    }

    suspend fun suggestions(query: String, cred: QQCredential?): List<SearchItem> {
        if (query.isBlank()) return emptyList()
        val body = http.getJson(
            "${QQMusicApi.API}/splcloud/fcgi-bin/smartbox_new.fcg",
            listOf("format" to "json", "key" to query),
            cred,
        )
        val data = body.obj()?.obj("data") ?: return emptyList()
        val songs = data.obj("song")?.arr("itemlist")?.objects().orEmpty().mapNotNull { row ->
            SearchItem(
                kind = SearchKind.SONG,
                id = row.long("id") ?: 0,
                mid = row.str("mid"),
                title = row.str("name").orEmpty(),
                subtitle = row.str("singer").orEmpty(),
            )
        }
        val singers = data.obj("singer")?.arr("itemlist")?.objects().orEmpty().mapNotNull { row ->
            SearchItem(
                kind = SearchKind.SINGER,
                id = row.long("id") ?: 0,
                mid = row.str("mid"),
                title = row.str("name").orEmpty(),
                subtitle = "歌手",
                // 之前把 smartbox 的 pic 字段当成 mid 传进去，pic 通常是空的，于是全部是灰块。
                artwork = artistArtwork(row.str("mid")),
            )
        }
        val albums = data.obj("album")?.arr("itemlist")?.objects().orEmpty().mapNotNull { row ->
            SearchItem(
                kind = SearchKind.ALBUM,
                id = row.long("id") ?: 0,
                mid = row.str("mid"),
                title = row.str("name").orEmpty(),
                subtitle = row.str("singer").orEmpty(),
                artwork = albumArtwork(row.str("mid")),
            )
        }
        return (songs.take(4) + singers.take(2) + albums.take(2))
    }

    suspend fun hotKeywords(cred: QQCredential?): List<String> {
        val body = runCatching {
            http.getJson("${QQMusicApi.API}/splcloud/fcgi-bin/gethotkey.fcg", emptyList(), cred)
        }.getOrNull() ?: return emptyList()
        return body.obj()?.obj("data")?.arr("hotkey")?.objects().orEmpty()
            .mapNotNull { it.str("k")?.takeIf { key -> key.isNotBlank() } }
    }

    suspend fun categories(cred: QQCredential?): List<Category> {
        val body = runCatching {
            http.getJson(
                "${QQMusicApi.API}/splcloud/fcgi-bin/fcg_get_diss_tag_conf.fcg",
                listOf("format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8"),
                cred,
            )
        }.getOrNull() ?: return emptyList()
        val groups = body.obj()?.obj("data")?.arr("categories")?.objects().orEmpty()
        return groups.flatMap { group ->
            val name = group.str("categoryGroupName").orEmpty()
            group.arr("items")?.objects().orEmpty().mapNotNull { item ->
                val id = item.int("categoryId") ?: return@mapNotNull null
                Category(id, item.str("categoryName").orEmpty(), name)
            }
        }
    }

    suspend fun categoryPlaylists(categoryId: Int, page: Int, cred: QQCredential?): List<Playlist> {
        val start = (page - 1) * 20
        val body = http.getJson(
            "${QQMusicApi.API}/splcloud/fcgi-bin/fcg_get_diss_by_tag.fcg",
            listOf(
                "picmid" to "1", "rnd" to "0.5", "g_tk" to "5381", "loginUin" to "0",
                "hostUin" to "0", "format" to "json", "inCharset" to "utf8",
                "outCharset" to "utf-8", "notice" to "0", "platform" to "yqq.json",
                "needNewCode" to "0", "categoryId" to categoryId.toString(),
                "sortId" to "5", "sin" to start.toString(), "ein" to (start + 19).toString(),
            ),
            cred,
        )
        return body.obj()?.obj("data")?.arr("list")?.objects().orEmpty()
            .mapNotNull { parsePlaylist(it, it.obj("creator")?.str("name").orEmpty(), false) }
    }

    suspend fun hotPlaylists(cred: QQCredential?): List<Playlist> {
        val body = runCatching {
            http.postJson(QQMusicApi.MUSICU, musicuEnvelope(
                "recomPlaylist", "playlist.HotRecommendServer", "get_hot_recommend",
                buildJsonObject {
                    put("async", 1)
                    put("cmd", 2)
                },
                cred,
            ), cred)
        }.getOrNull() ?: return emptyList()
        val rows = body.obj()?.obj("recomPlaylist")?.obj("data")?.arr("v_hot")?.objects().orEmpty()
        return rows.mapNotNull { row ->
            val id = row.long("content_id") ?: row.long("id") ?: return@mapNotNull null
            // 热推歌单的 `rcmdcontent` 常为空，真正的名字在 `title`；
            // `creator` 是账号 uin（纯数字），不适合作为副标题，改用播放量。
            val title = row.str("title")?.takeIf { it.isNotBlank() }
                ?: row.str("rcmdcontent")?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            Playlist(
                id = id,
                title = title,
                artwork = QQMusicApi.absoluteUrl(row.str("cover")),
                playCount = row.long("listen_num") ?: 0,
            )
        }
    }

    suspend fun toplists(cred: QQCredential?): List<TopList> {
        val body = runCatching {
            http.postJson(QQMusicApi.MUSICU, musicuEnvelope(
                "topList", "musicToplist.ToplistInfoServer", "GetAll",
                buildJsonObject { }, cred,
            ), cred)
        }.getOrNull() ?: return emptyList()
        val groups = body.obj()?.obj("topList")?.obj("data")?.arr("group")?.objects().orEmpty()
        return groups.flatMap { group ->
            group.arr("toplist")?.objects().orEmpty().mapNotNull { row ->
                val id = row.int("topId") ?: return@mapNotNull null
                TopList(
                    id = id,
                    title = row.str("title").orEmpty(),
                    subtitle = row.str("titleSub")?.takeIf { it.isNotBlank() }
                        ?: row.str("titleDetail").orEmpty(),
                    cover = QQMusicApi.absoluteUrl(row.str("headPicUrl") ?: row.str("frontPicUrl")),
                    updateTime = row.str("updateTime"),
                    trackCount = row.int("totalNum") ?: 0,
                )
            }
        }
    }

    suspend fun toplistSongs(topId: Int, cred: QQCredential?): List<Song> {
        val body = http.getJson(
            "${QQMusicApi.API}/v8/fcg-bin/fcg_v8_toplist_cp.fcg",
            listOf("topid" to topId.toString(), "format" to "json", "page" to "detail",
                "tpl" to "3", "type" to "top"),
            cred,
        )
        val rows = body.obj()?.arr("songlist")?.objects().orEmpty()
        return rows.mapNotNull { row -> parseSong(row.obj("data") ?: row) }
    }

    /** 新歌榜（topid 27）。QQ 音乐的「新歌速递」与首页新歌块共用这一份数据。 */
    suspend fun newSongs(cred: QQCredential?, limit: Int = 12): List<Song> =
        toplistSongs(27, cred).take(limit)

    suspend fun artist(mid: String, cred: QQCredential?): SingerDetail {
        val body = http.getJson(
            "${QQMusicApi.API}/v8/fcg-bin/fcg_v8_singer_detail_cp.fcg",
            listOf("format" to "json", "singermid" to mid),
            cred,
        )
        val info = body.obj()?.obj("getSingerInfo") ?: throw QQMusicException.Malformed()
        val artist = ArtistRef(
            id = info.long("Fsinger_id") ?: 0,
            mid = info.str("Fsinger_mid") ?: mid,
            name = info.str("Fsinger_name").orEmpty(),
            artwork = artistArtwork(mid),
        )
        val songs = body.obj()?.arr("getSongInfo")?.objects().orEmpty().mapNotNull { parseSong(it) }
        return SingerDetail(
            artist = artist,
            biography = body.obj()?.str("singerBrief").orEmpty(),
            songs = songs,
            albumCount = body.obj()?.int("total_album") ?: 0,
        )
    }

    suspend fun artistSongs(mid: String, page: Int, cred: QQCredential?): List<Song> {
        val body = http.postJson(QQMusicApi.MUSICU, musicuEnvelope(
            "singer", "music.web_singer_info_svr", "get_singer_detail_info",
            buildJsonObject {
                put("sort", 5)
                put("singermid", mid)
                put("sin", (page - 1) * 30)
                put("num", 30)
            },
            cred,
        ), cred)
        val rows = body.obj()?.obj("singer")?.obj("data")?.arr("songlist")?.objects().orEmpty()
        return rows.mapNotNull { parseSong(it) }
    }

    suspend fun artistAlbums(mid: String, page: Int, cred: QQCredential?): List<Album> {
        val body = http.postJson(QQMusicApi.MUSICU, musicuEnvelope(
            "singerAlbum", "music.web_singer_info_svr", "get_singer_album",
            buildJsonObject {
                put("singermid", mid)
                put("order", "time")
                put("begin", (page - 1) * 20)
                put("num", 20)
                put("exstatus", 1)
            },
            cred,
        ), cred)
        val rows = body.obj()?.obj("singerAlbum")?.obj("data")?.arr("list")?.objects().orEmpty()
        return rows.mapNotNull { row ->
            val albumMid = row.str("albumMID") ?: row.str("album_mid") ?: return@mapNotNull null
            Album(
                id = row.long("albumID") ?: row.long("album_id") ?: 0,
                mid = albumMid,
                title = row.str("albumName") ?: row.str("album_name").orEmpty(),
                artist = row.str("singer_name") ?: row.str("singerName").orEmpty(),
                artwork = albumArtwork(albumMid),
                publishDate = row.str("publish_date") ?: row.str("pub_time"),
                trackCount = row.int("song_count") ?: row.int("songnum") ?: 0,
            )
        }
    }

    suspend fun album(mid: String, cred: QQCredential?): AlbumDetail {
        val body = http.getJson(
            "${QQMusicApi.API}/v8/fcg-bin/fcg_v8_album_info_cp.fcg",
            listOf("albummid" to mid, "format" to "json"),
            cred,
        )
        val data = body.obj()?.obj("data") ?: throw QQMusicException.Malformed()
        val albumMid = data.str("mid") ?: data.str("albummid") ?: mid
        val album = Album(
            id = data.long("id") ?: 0,
            mid = albumMid,
            title = data.str("name").orEmpty(),
            artist = data.str("singername").orEmpty(),
            artwork = albumArtwork(albumMid),
            publishDate = data.str("aDate"),
            trackCount = data.int("total_song_num") ?: data.arr("list")?.size ?: 0,
        )
        val songs = data.arr("list")?.objects().orEmpty().mapNotNull { parseSong(it) }
        return AlbumDetail(album, songs)
    }

    suspend fun similarArtists(mid: String, cred: QQCredential?): List<ArtistRef> {
        val body = runCatching {
            http.getJson(
                "${QQMusicApi.API}/v8/fcg-bin/fcg_v8_simsinger.fcg",
                listOf("singer_mid" to mid, "num" to "10", "utf8" to "1"),
                cred,
            )
        }.getOrNull() ?: return emptyList()
        return body.obj()?.obj("singers")?.arr("items")?.objects().orEmpty().mapNotNull { row ->
            val singerMid = row.str("singer_mid") ?: return@mapNotNull null
            ArtistRef(
                id = row.long("singer_id") ?: 0,
                mid = singerMid,
                name = row.str("singer_name").orEmpty(),
                artwork = artistArtwork(singerMid),
            )
        }
    }

    suspend fun followedArtists(cred: QQCredential): List<ArtistRef> {
        val body = http.getJson(
            "${QQMusicApi.API}/rsc/fcgi-bin/fcg_order_singer_getlist.fcg",
            listOf("utf8" to "1", "page" to "1", "perpage" to "100", "uin" to cred.uin,
                "g_tk" to "5381", "format" to "json"),
            cred,
        )
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        return body.obj()?.arr("list")?.objects().orEmpty().mapNotNull { row ->
            val singerMid = row.str("singer_mid") ?: row.str("singerMID") ?: return@mapNotNull null
            ArtistRef(
                id = row.long("singer_id") ?: row.long("singerID") ?: 0,
                mid = singerMid,
                name = row.str("singer_name") ?: row.str("singerName").orEmpty(),
                artwork = artistArtwork(singerMid),
            )
        }
    }

    suspend fun followedAlbums(cred: QQCredential): List<Album> {
        val body = http.getJson(
            "${QQMusicApi.API}/fav/fcgi-bin/fcg_get_profile_order_asset.fcg",
            listOf("ct" to "20", "cid" to "205360956", "userid" to cred.uin,
                "reqtype" to "2", "sin" to "0", "ein" to "99"),
            cred,
        )
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        return body.obj()?.obj("data")?.arr("albumlist")?.objects().orEmpty().mapNotNull { row ->
            val albumMid = row.str("albummid") ?: row.str("albumMID") ?: return@mapNotNull null
            Album(
                id = row.long("albumid") ?: row.long("albumID") ?: 0,
                mid = albumMid,
                title = row.str("albumname") ?: row.str("albumName").orEmpty(),
                artist = row.str("singername") ?: row.str("singerName").orEmpty(),
                artwork = albumArtwork(albumMid),
                publishDate = row.str("pubtime"),
            )
        }
    }

    suspend fun setArtistFollowed(mid: String, followed: Boolean, cred: QQCredential) {
        val path = if (followed) "fcg_order_singer_add.fcg" else "fcg_order_singer_del.fcg"
        val body = runCatching {
            http.getJson(
                "${QQMusicApi.API}/rsc/fcgi-bin/$path",
                listOf("g_tk" to "5381", "format" to "json", "singermid" to mid),
                cred,
            )
        }.getOrElse { throw QQMusicException.Server(0, "关注操作失败，请稍后重试。") }
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        if (code != 0) throw QQMusicException.Server(code, body.obj()?.str("msg"))
    }

    /** 构造统一 RPC 请求信封。 */
    internal fun musicuEnvelope(key: String, module: String, method: String,
                                param: kotlinx.serialization.json.JsonObject,
                                cred: QQCredential?): String = buildJsonObject {
        put("comm", api.comm(cred))
        putJsonObject(key) {
            put("module", module)
            put("method", method)
            put("param", param)
        }
    }.toString()

}

/** 歌手头像地址（由 [MusicSourceConfig.artworkBaseUrl] 拼接，未配置时返回 null）。 */
internal fun artistArtwork(mid: String?, size: Int = 300): String? {
    val base = MusicSourceConfig.artworkBaseUrl.trim().trimEnd('/')
    if (base.isEmpty()) return null
    return mid?.takeIf { it.isNotEmpty() }
        ?.let { "$base/T001R${size}x${size}M000$it.jpg" }
}

/** 专辑封面地址（由 [MusicSourceConfig.artworkBaseUrl] 拼接，未配置时返回 null）。 */
internal fun albumArtwork(mid: String?, size: Int = 500): String? {
    val base = MusicSourceConfig.artworkBaseUrl.trim().trimEnd('/')
    if (base.isEmpty()) return null
    return mid?.takeIf { it.isNotEmpty() }
        ?.let { "$base/T002R${size}x${size}M000$it.jpg" }
}

/** 搜索用的读接口 comm（ct=24 浏览器形态）。QQMusicApi 里的 comm 是实例成员，这里单独拼一份。 */
private fun searchComm(cred: QQCredential): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.buildJsonObject {
        put("ct", 24)
        put("cv", 4747474)
        put("platform", "yqq.json")
        put("format", "json")
        put("inCharset", "utf-8")
        put("outCharset", "utf-8")
        put("notice", 0)
        put("need_new_code", 1)
        put("g_tk", 5381)
        put("g_tk_new_20200303", 5381)
        put("uin", cred.uin)
        put("authst", cred.musicKey)
    }