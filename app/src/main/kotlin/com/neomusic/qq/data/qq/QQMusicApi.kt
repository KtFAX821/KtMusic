package com.neomusic.qq.data.qq

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 音源账号 / 歌单 / 歌曲 / 播放 / 歌词协议适配层（已脱敏）。
 *
 * 所有接口根地址与备用 CDN 均由 [MusicSourceConfig] 在运行时注入，
 * 开源仓库不内置第三方平台的私有域名与端点。
 */
class QQMusicApi(
    internal val http: QQHttp = QQHttp(),
) {
    internal val guid: String = generateGuid()

    // MARK: 账号

    suspend fun profile(cred: QQCredential): Profile {
        val body = http.getJson(
            "$API/rsc/fcgi-bin/fcg_get_profile_homepage.fcg",
            listOf(
                "cid" to "205360838",
                "userid" to cred.uin,
                "reqfrom" to "1",
                "format" to "json",
            ),
            cred,
        )
        ensureSuccess(body)
        val data = body.obj()?.obj("data") ?: throw QQMusicException.Malformed()
        val creator = data.obj("creator")
        val nickname = sequenceOf(
            creator?.str("nick"),
            data.str("nick"),
            data.str("hostname"),
        ).firstOrNull { !it.isNullOrBlank() } ?: cred.uin
        val avatar = creator?.str("headpic")
            ?: creator?.str("headPic")
            ?: data.str("headpic")
            ?: data.str("headPic")
        val userID = creator?.long("uin") ?: cred.userID
        return Profile(userID = userID, nickname = nickname, avatar = absoluteUrl(avatar))
    }

    // MARK: 歌单

    /**
     * 取加密 uin（`encrypt_uin`）。
     *
     * 账号类接口（收藏歌单 `PlaylistFavRead/CgiGetPlaylistFavInfo`）要求的是这个串，
     * 而不是数字 uin。登录不一定给，所以单独查一次并落盘。
     */
    suspend fun fetchEncryptUin(cred: QQCredential): String? {
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.UserInfo.userInfoServer")
                put("method", "GetLoginUserInfo")
                put("param", buildJsonObject { put("uin", cred.uin) })
            })
        }.toString()
        val body = runCatching { http.postJson(MUSICU, payload, writeCred(cred)) }.getOrNull() ?: return null
        android.util.Log.d("QQEncryptUin", body.toString().take(300))
        val text = body.toString()
        return Regex(""""encryptUin"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
            ?: Regex(""""encrypt_uin"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
    }

    /** 收藏的歌单（新接口）：`v_list` 里每条带 dirId / dirName / bigpicUrl / songNum。 */
    suspend fun collectedPlaylistsViaFav(cred: QQCredential): List<Playlist> {
        val uin = cred.encryptUin.ifEmpty { fetchEncryptUin(cred).orEmpty() }
        if (uin.isEmpty()) {
            android.util.Log.w("QQPlaylists", "fav 拉取跳过：没有 encrypt_uin")
            return emptyList()
        }
        val result = ArrayList<Playlist>()
        var offset = 0
        while (offset < 600) {
            val payload = buildJsonObject {
                put("comm", writeComm(cred))
                put("req_0", buildJsonObject {
                    put("module", "music.musicasset.PlaylistFavRead")
                    put("method", "CgiGetPlaylistFavInfo")
                    put("param", buildJsonObject {
                        put("uin", uin)
                        put("offset", offset)
                        put("size", 100)
                    })
                })
            }.toString()
            val body = runCatching { http.postJson(MUSICU, payload, writeCred(cred)) }.getOrNull() ?: break
            val code = body.obj()?.obj("req_0")?.int("code") ?: -1
            val list = body.obj()?.obj("req_0")?.obj("data")?.arr("v_list")?.objects().orEmpty()
            android.util.Log.d("QQPlaylists", "fav offset=$offset code=$code n=${list.size} first=${list.firstOrNull()?.toString()?.take(240)}")
            if (code != 0 || list.isEmpty()) break
            list.forEach { row ->
                favPlaylistFrom(row)?.let { result += it }
            }
            if (list.size < 100) break
            offset += list.size
        }
        return result
    }
    /** 我创建的歌单 + 我收藏的歌单。 */
    suspend fun playlists(cred: QQCredential): List<Playlist> {
        val own = runCatching { createdPlaylists(cred) }.getOrDefault(emptyList())
        val fav = runCatching { collectedPlaylistsViaFav(cred) }.getOrDefault(emptyList())
        val legacy = if (fav.isEmpty()) {
            runCatching { collectedPlaylists(cred) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        android.util.Log.d(
            "QQPlaylists",
            "own=${own.size} fav=${fav.size} legacy=${legacy.size}",
        )
        val seen = HashSet<Long>()
        return (own + fav + legacy).filter { seen.add(it.id) }
    }

    suspend fun createdPlaylists(cred: QQCredential): List<Playlist> {
        val body = http.getJson(
            "$API/rsc/fcgi-bin/fcg_user_created_diss",
            listOf(
                "hostuin" to cred.uin, "sin" to "0", "size" to "200", "g_tk" to "5381",
                "loginUin" to "0", "format" to "json", "inCharset" to "utf8",
                "outCharset" to "utf-8", "notice" to "0", "platform" to "yqq.json",
                "needNewCode" to "0",
            ),
            cred,
        )
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        if (code != 0) throw QQMusicException.Server(code)
        val data = body.obj()?.obj("data") ?: return emptyList()
        val owner = data.str("hostname").orEmpty()
        return data.arr("disslist")?.objects().orEmpty()
            .mapNotNull { parsePlaylist(it, owner, subscribed = false) }
    }

    suspend fun collectedPlaylists(cred: QQCredential): List<Playlist> {
        // 「收藏的歌单」在不同时间点由不同 reqtype 提供（1/2 都见过），
        // 所以三个都试，谁返回 disslist 就用谁，并把命中情况写进日志。
        for (reqtype in listOf("2", "1", "3")) {
            val collected = collectedPlaylistsPage(cred, reqtype)
            android.util.Log.d("QQPlaylists", "collected reqtype=$reqtype n=${collected.size}")
            if (collected.isNotEmpty()) return collected
        }
        return emptyList()
    }

    private suspend fun collectedPlaylistsPage(cred: QQCredential, reqtype: String): List<Playlist> {
        val result = ArrayList<Playlist>()
        var offset = 0
        while (offset < 600) {
            val body = runCatching {
                http.getJson(
                    "$API/fav/fcgi-bin/fcg_get_profile_order_asset.fcg",
                    listOf(
                        "ct" to "20", "cid" to "205360956", "userid" to cred.uin,
                        "reqtype" to reqtype, "sin" to offset.toString(), "ein" to (offset + 19).toString(),
                        // 少了这几个，接口照样回 code=0 但列表恒为空（和 getmyfav 那次一样）。
                        "g_tk" to gTk(cred).toString(), "hostuin" to cred.uin, "loginUin" to cred.uin,
                        "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8",
                        "notice" to "0", "platform" to "yqq.json", "needNewCode" to "0",
                    ),
                    cred,
                )
            }.getOrNull() ?: return result
            val code = body.obj()?.int("code") ?: 0
            if (code == 1000) throw QQMusicException.NotLoggedIn()
            if (code != 0) break
            val data = body.obj()?.obj("data")
            val page = data?.arr("disslist")?.objects().orEmpty()
                .mapNotNull { parsePlaylist(it, "", subscribed = true) }
            if (page.isEmpty()) break
            result += page
            if (page.size < 19) break
            offset += 19
        }
        return result
    }

    /**
     * 歌单详情。`hostuin` 是歌单所有者的 QQ 号：
     * 「我喜欢」（disstid = 201）必须带上它，否则服务端只能返回空歌单。
     */
    suspend fun playlistDetail(disstid: Long, cred: QQCredential?,
                               hostuin: String? = null): PlaylistDetail {
        val host = hostuin ?: cred?.uin ?: "0"
        val body = http.getJson(
            "$API/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg",
            listOf(
                "type" to "1", "json" to "1", "utf8" to "1", "onlysong" to "0",
                "new_format" to "1", "disstid" to disstid.toString(), "format" to "json",
                "g_tk" to "5381", "loginUin" to (cred?.uin ?: "0"), "hostUin" to host,
                "hostuin" to host,
                "inCharset" to "utf8", "outCharset" to "utf-8", "notice" to "0",
                "platform" to "yqq.json", "needNewCode" to "0",
            ),
            cred,
        )
        ensureSuccess(body)
        val cd = body.obj()?.arr("cdlist")?.objects()?.firstOrNull()
            ?: throw QQMusicException.Malformed()
        val songs = cd.arr("songlist")?.objects().orEmpty().mapNotNull { parseSong(it) }
        val dirid = cd.long("dirid") ?: 0
        val playlist = Playlist(
            id = cd.long("disstid") ?: cd.long("dissid") ?: disstid,
            title = cd.str("dissname").orEmpty(),
            creator = cd.str("nickname") ?: cd.str("nick").orEmpty(),
            artwork = absoluteUrl(cd.str("logo")),
            trackCount = cd.int("songnum") ?: songs.size,
            isFavorites = dirid == 201L,
            dirid = dirid,
        )
        return PlaylistDetail(playlist, songs)
    }

    /**
     * 我喜欢。
     *
     * 两条路径：先按「歌单 201 + hostuin」一次拿全量元数据；拿不到时退回
     * `fcg_musiclist_getmyfav` 的 id/mid 列表，再逐条补详情。
     * 前者失败不代表未登录，只有 `code = 1000` 才是登录态失效。
     */
    suspend fun likedSongs(cred: QQCredential): List<Song> = likedResult(cred).songs

    /** 喜欢列表 + 失败原因。[note] 非空时表示「确实没拿到东西」，交给界面原样展示。 */
    /**
     * 按**服务端顺序**读「我喜欢」。
     *
     * Lilt 用的是 `music.srfDissInfo.DissInfo / CgiGetDiss`（dirid=201, orderlist=true），
     * 官方客户端顺序也是这个。我们之前走 `getmyfav` 只拿到 id 集合，服务端每次返回的
     * 顺序都不一样——实测同一账号连续两次的首曲分别是「天地龙鳞」和「かたわれ時」，
     * 看起来就像「我喜欢里的歌乱跳 / 卡片封面老是换」。
     */
    private suspend fun likedViaDiss(cred: QQCredential): List<Song>? {
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.srfDissInfo.DissInfo")
                put("method", "CgiGetDiss")
                put("param", buildJsonObject {
                    put("disstid", 0)
                    put("dirid", 201)
                    put("tag", 1)
                    put("song_begin", 0)
                    put("song_num", 300)
                    put("userinfo", 1)
                    put("orderlist", 1)
                })
            })
        }.toString()
        val body = runCatching { http.postJson(MUSICU, payload, writeCred(cred)) }.getOrNull() ?: return null
        val code = body.obj()?.obj("req_0")?.int("code") ?: return null
        if (code != 0) return null
        val list = body.obj()?.obj("req_0")?.obj("data")?.arr("songlist")?.objects() ?: return null
        val songs = list.mapNotNull { parseSong(it) }
        return songs.takeIf { it.isNotEmpty() }
    }
    suspend fun likedResult(cred: QQCredential): LikedResult {
        val problems = ArrayList<String>()

        runCatching { likedViaDiss(cred) }.getOrNull()?.let { ordered ->
            android.util.Log.d(
                "LikedList",
                "path=diss n=${ordered.size} first=${ordered.take(6).joinToString(" | ") { s -> s.title }}",
            )
            return LikedResult(ordered, null)
        }
        val direct = try {
            playlistDetail(201, cred, hostuin = cred.uin)
        } catch (error: Exception) {
            problems += "歌单201: ${error.javaClass.simpleName} ${error.message.orEmpty()}"
            null
        }
        direct?.songs?.takeIf { it.isNotEmpty() }?.let {
            android.util.Log.d(
                "LikedList",
                "path=201 n=${it.size} distinct=${it.map { s -> s.id }.distinct().size} " +
                    "first=${it.take(5).joinToString(" | ") { s -> s.title }}",
            )
            return LikedResult(it, null)
        }

        val entries = try {
            likedEntries(cred)
        } catch (error: Exception) {
            problems += "getmyfav: ${error.javaClass.simpleName} ${error.message.orEmpty()}"
            emptyList()
        }
        if (entries.isEmpty()) {
            if (problems.isEmpty()) problems += "歌单201 与 getmyfav 都返回空列表"
            return LikedResult(
                songs = direct?.songs.orEmpty(),
                note = problems.joinToString(" / ").trimEnd('。') +
                    "。若刚登录过，多半是登录票据已过期，请重新登录。",
            )
        }

        val songs = songs(entries, cred)
        android.util.Log.d(
            "LikedList",
            "path=getmyfav entries=${entries.size} n=${songs.size} " +
                "distinct=${songs.map { s -> s.id }.distinct().size} " +
                "first=${songs.take(5).joinToString(" | ") { s -> s.title + "@" + (s.albumMid ?: "-") }}",
        )
        val found = songs.count { !it.unavailable }
        return LikedResult(
            songs = songs,
            note = if (found == 0) "收藏里有 ${entries.size} 首，但详情全部取不到" else null,
        )
    }

    /** 「我喜欢」的歌曲 id 列表。登录态失效会抛 [QQMusicException.NotLoggedIn]。 */
    private suspend fun likedEntries(cred: QQCredential): List<Long> {
        val body = http.getJson(
            "$API/splcloud/fcgi-bin/fcg_musiclist_getmyfav.fcg",
            listOf(
                "dirid" to "201", "dirinfo" to "1", "g_tk" to "5381", "format" to "json",
                // 少了这三个，接口照样回 code=0，但 map 恒为空 —— 看起来像「你没有任何收藏」。
                "uin" to cred.uin, "loginUin" to cred.uin, "hostUin" to "0",
                "inCharset" to "utf8", "outCharset" to "utf-8", "notice" to "0",
                "platform" to "yqq.json", "needNewCode" to "0",
            ),
            cred,
        )
        val root = body.obj() ?: return emptyList()
        val code = root.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        // -1 不能当「未登录」直接吞掉：要把它作为失败原因抛出去，
        // 否则界面上只会看到「我喜欢 0 首」，完全不知道卡在哪一步。
        if (code != 0) throw QQMusicException.Server(code)

        // 实测返回是 {"code":0,"totalNum":37,"map":{"107762028":1,...},"mapmid":{...}}：
        // map 是「songid → 1」的对象，老实现按数组解析，于是永远 0 首。
        val dict = root.obj("map")
        if (dict != null) return dict.keys.mapNotNull { it.toLongOrNull() }

        val array = root.arr("map") ?: return emptyList()
        return array.mapNotNull { element ->
            if (element is kotlinx.serialization.json.JsonArray) {
                (element.firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.toLongOrNull()
            } else {
                element.obj()?.let { it.long("id") ?: it.long("songid") }
            }
        }
    }

    suspend fun likedIds(cred: QQCredential): Set<Long> = likedSongs(cred).map { it.id }.toSet()

    /**
     * 「我喜欢」可用性探测：老接口 `getmyfav` 对部分账号恒返回空，
     * 这里把几个新版 musicu 模块一次跑完，用自检面板直接看哪个能出歌。
     */
    suspend fun probeFavorites(cred: QQCredential): List<String> {
        val candidates = listOf(
            Triple("songlist.get_other_list", "music.songlist.get_other_list", "GetOtherPlaylist"),
            Triple("PlaylistDetailRead", "music.musicasset.PlaylistDetailRead", "GetPlaylistDetail"),
            Triple("songlist.get_fav_song", "music.songlist.get_fav_song", "GetFavSong"),
        )
        val out = ArrayList<String>()
        for ((label, module, method) in candidates) {
            val body = buildJsonObject {
                put("comm", comm(cred))
                put("req_0", buildJsonObject {
                    put("module", module)
                    put("method", method)
                    put("param", buildJsonObject {
                        put("uin", cred.uin)
                        put("dirid", 201)
                        put("offset", 0)
                        put("size", 100)
                        put("onlysong", 0)
                    })
                })
            }
            val line = try {
                val response = http.postJson(MUSICU, body.toString(), cred)
                val req = response.obj()?.obj("req_0")
                val code = req?.int("code") ?: -999
                val data = req?.obj("data")
                val count = data?.arr("songlist")?.size
                    ?: data?.arr("v_songlist")?.size
                    ?: data?.arr("list")?.size
                    ?: data?.arr("songs")?.size
                "· $label: code=$code 条数=${count ?: "?"}"
            } catch (error: Exception) {
                "✗ $label: ${error.message}"
            }
            out += line
        }
        out += try {
            val body = http.getJson(
                "$API/splcloud/fcgi-bin/fcg_musiclist_getmyfav.fcg",
                listOf(
                    "dirid" to "201", "dirinfo" to "1", "g_tk" to "5381", "format" to "json",
                    "uin" to cred.uin, "loginUin" to cred.uin, "hostUin" to "0",
                    "inCharset" to "utf8", "outCharset" to "utf-8", "notice" to "0",
                    "platform" to "yqq.json", "needNewCode" to "0",
                ),
                cred,
            )
            val keys = body.obj()?.keys?.joinToString(",")
            "· getmyfav keys=$keys raw=${body.toString().take(220)}"
        } catch (error: Exception) {
            "✗ getmyfav: ${error.message}"
        }
        return out
    }

    // MARK: 歌曲

    suspend fun song(id: Long, cred: QQCredential?): Song {
        val body = http.getJson(
            "$API/v8/fcg-bin/fcg_play_single_song.fcg",
            listOf("songid" to id.toString(), "format" to "json", "platform" to "yqq"),
            cred,
        )
        ensureSuccess(body)
        val list = body.obj()?.arr("data")?.objects().orEmpty()
        val item = list.firstOrNull { it.long("id") == id } ?: list.firstOrNull()
        return item?.let { parseSong(it) } ?: throw QQMusicException.Malformed()
    }

    suspend fun songByMid(mid: String, cred: QQCredential?): Song {
        val body = http.getJson(
            "$API/v8/fcg-bin/fcg_play_single_song.fcg",
            listOf("songmid" to mid, "format" to "json", "platform" to "yqq"),
            cred,
        )
        ensureSuccess(body)
        val item = body.obj()?.arr("data")?.objects()?.firstOrNull()
            ?: throw QQMusicException.Malformed()
        return parseSong(item) ?: throw QQMusicException.Malformed()
    }

    /** 逐首补详情。喜欢列表动辄几十首，串行请求会卡十几秒，这里按 6 并发取。 */
    suspend fun songs(ids: List<Long>, cred: QQCredential?): List<Song> = coroutineScope {
        val result = ArrayList<Song>(ids.size)
        for (chunk in ids.chunked(6)) {
            val batch = chunk.map { id ->
                async {
                    runCatching { song(id, cred) }.getOrNull()
                        ?: Song(id = id, mid = "", title = "歌曲不可用", unavailable = true)
                }
            }
            for (job in batch) result += job.await()
        }
        result
    }

    // MARK: 播放地址

    /** 一次 vkey 请求的结果，保留服务端实际返回的文件名，用来核对音质。 */
    internal data class VkeyAttempt(
        val requestedFile: String,
        val purl: String?,
        val host: String?,
        val result: Int,
    ) {
        val url: String? get() = if (!purl.isNullOrEmpty() && host != null) host + purl else null
    }

    internal suspend fun vkey(song: Song, quality: Quality, cred: QQCredential): VkeyAttempt? =
        vkeyFile(song, quality.filename(song.mid, song.mediaMid), cred)

    /**
     * 直接按文件名请求 vkey。QQ 的播放地址是按「文件名字符串」换的，
     * 所以想验证某个音质前缀是否存在，只要拼出文件名试一次即可。
     */
    internal suspend fun vkeyFile(song: Song, file: String, cred: QQCredential): VkeyAttempt? {
        val body = buildJsonObject {
            put("comm", comm(cred))
            put("req_0", buildJsonObject {
                put("module", "vkey.GetVkeyServer")
                put("method", "CgiGetVkey")
                put("param", buildJsonObject {
                    put("guid", guid)
                    putJsonArray("songmid") { add(JsonPrimitive(song.mid)) }
                    putJsonArray("songtype") { add(JsonPrimitive(0)) }
                    putJsonArray("filename") { add(JsonPrimitive(file)) }
                    put("uin", cred.uin)
                    put("loginflag", 1)
                    put("platform", "20")
                })
            })
        }
        val response = runCatching { http.postJson(MUSICU, body.toString(), cred) }.getOrNull()
            ?: return null
        val data = response.obj()?.obj("req_0")?.obj("data") ?: return null
        val info = data.arr("midurlinfo")?.objects()?.firstOrNull()
        val purl = info?.str("purl")
        // QQ 返回的 sip 经常是 http://，Android 默认拦截明文流量，
        // 表现就是「拿到了播放地址却一点声音都没有」。统一升级成 https。
        val host = data.strList("sip").firstOrNull { it.isNotEmpty() }
            ?.replaceFirst("http://", "https://")
        return VkeyAttempt(
            requestedFile = file,
            purl = purl,
            host = host,
            result = info?.int("result") ?: 0,
        )
    }

    /**
     * 播放地址的 CDN 主机候选列表（由 [MusicSourceConfig.cdnHostCandidates] 外部注入）。
     */
    private val cdnHostCandidates: List<String>
        get() = MusicSourceConfig.cdnHostCandidates

    @Volatile
    private var workingCdnHost: String? = null
    @Volatile
    private var forceNextCandidate = false

    /**
     * 主机可用性探测：直接尝试 TCP 连接 443，而不是只做 DNS 解析。
     * 实测存在「DNS 解析成功但连不上/被劫持」的网络，那种情况下只查 DNS 会误判为可用，
     * 结果播放器仍然抛 UnknownHostException。
     */
    private suspend fun resolves(host: String): Boolean = kotlinx.coroutines.withContext(
        kotlinx.coroutines.Dispatchers.IO,
    ) {
        runCatching {
            kotlinx.coroutines.withTimeout(1_800L) {
                java.net.Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress(host, 443), 1_500)
                }
            }
        }.isSuccess
    }

    private fun rehost(url: String, host: String): String = rewritePlayHost(url, host)

    /** 播放报解析失败时调用：丢掉缓存主机，下一轮强制换候选。 */
    fun invalidateCdnHost() {
        workingCdnHost = null
        forceNextCandidate = true
        android.util.Log.w("QQStream", "invalidate CDN host cache")
    }


    /**
     * 返回一个「主机能解析」的播放地址。
     *
     * 顺序：上次探测成功的主机 → 原始主机 → 候选列表。全部解析失败时原样返回，
     * 让播放器报错，但日志里会写清是哪个主机解析不了。
     */
    private suspend fun resolvableUrl(url: String): String {
        val original = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        workingCdnHost?.let { cached ->
            if (cached != original && resolves(cached)) return rehost(url, cached)
        }
        // 外部配置中标记为不稳定的主机优先切换至备用 CDN 候选
        val flaky = original in MusicSourceConfig.deprioritizedCdnHosts
        if (!flaky && !forceNextCandidate && original.isNotEmpty() && resolves(original)) {
            workingCdnHost = original
            return url
        }
        for (candidate in cdnHostCandidates) {
            if (candidate == original) continue
            if (resolves(candidate)) {
                workingCdnHost = candidate
                forceNextCandidate = false
                android.util.Log.d("QQStream", "host fallback $original -> $candidate")
                return rehost(url, candidate)
            }
        }
        android.util.Log.w("QQStream", "no reachable CDN host, keep $original")
        return url
    }
    suspend fun streamUrl(song: Song, quality: Quality, cred: QQCredential): StreamUrl {
        if (!cred.isValid) throw QQMusicException.NotLoggedIn()
        if (song.mid.isEmpty()) throw QQMusicException.Unavailable()
        var lastResult = 0
        for (candidate in quality.fallbacks) {
            // 单次请求可能只是网络抖动（DNS/超时），重试一次再判定这一档不可用。
            var attempt = runCatching { vkey(song, candidate, cred) }.getOrNull()
            if (attempt == null && cred.isValid) {
                kotlinx.coroutines.delay(220)
                attempt = runCatching { vkey(song, candidate, cred) }.getOrNull()
            }
            if (attempt == null) {
                android.util.Log.w("QQStream", "try=${candidate.name} 请求失败（已重试一次）")
                continue
            }
            lastResult = attempt.result
            android.util.Log.d(
                "QQStream",
                "try=${candidate.name} file=${attempt.requestedFile} result=${attempt.result} " +
                    "servedFile=${attempt.purl?.substringBefore('?')?.take(60)}",
            )
            val url = attempt.url
            if (url != null) {
                // 先确认这个 CDN 主机能解析，不行就换一个官方域名，
                // 否则播放器会直接抛 UnknownHostException（截图里的第二个错误）。
                val playable = resolvableUrl(url)
                return StreamUrl(url = playable, quality = candidate,
                    expiresAt = System.currentTimeMillis() + 240_000)
            }
        }
        // 104003 通常是「未登录 / 无该歌曲播放权限」，其它码按一般不可用处理。
        throw QQMusicException.Unavailable(
            if (lastResult == 104003) "该歌曲需要登录具备播放权限的 QQ 音乐账号。" else "",
        )
    }

    /**
     * 逐档探测真实可用音质。
     *
     * 参考实现（Rain120/qq-music-api）只认 `C400 .m4a / M500 .mp3 / M800 .mp3 / A000 .ape / F000 .flac`，
     * 没有 Hi-Res 一档。这里把候选前缀全试一遍，用「服务端下发的文件名」判断它到底认哪几档，
     * 界面只保留真正能拿到的音质。
     */
    suspend fun probeQualities(song: Song, cred: QQCredential): List<String> {
        val media = song.mediaMid?.takeIf { it.isNotEmpty() } ?: song.mid
        val candidates = listOf(
            "M500" to ".mp3",
            "M800" to ".mp3",
            "F000" to ".flac",
            "A000" to ".ape",
            "C400" to ".m4a",
            "RS01" to ".flac",
            "O801" to ".flac",
        )
        return candidates.map { (prefix, ext) ->
            val file = prefix + song.mid + media + ext
            try {
                val attempt = vkeyFile(song, file, cred)
                if (attempt == null) {
                    "✗ $prefix$ext: 请求失败"
                } else {
                    val served = attempt.purl?.substringBefore('?')
                    "· $prefix$ext: result=${attempt.result} 下发=${served ?: "无"} " +
                        "url=${attempt.url ?: "无"}"
                }
            } catch (error: Exception) {
                "✗ $prefix$ext: ${error.message}"
            }
        }
    }

    // MARK: 逐字歌词（QRC）

    /**
     * 逐字歌词。`lyric_download.fcg?lrctype=4` 返回的是「十六进制 → 按 key 还原 → zlib」的
     * QRC 正文，解开后是带词级时间轴的行；解不出来就返回空列表，由界面退回行级 LRC。
     */
    suspend fun qrcLyric(song: Song, cred: QQCredential?): List<QrcLine> {
        // 实测：这个接口只认**数字 songid**（传 songmid 会被当成未登录），且必须带
        // Referer 由 QQHttp 传输层统一配置。正文位于 <content> 的 CDATA 中。
        if (song.id <= 0) return emptyList()
        val body = runCatching {
            http.postFormText(
                "$API/qqmusic/fcgi-bin/lyric_download.fcg",
                listOf(
                    "version" to "15", "miniversion" to "82", "lrctype" to "4",
                    "musicid" to song.id.toString(),
                ),
                cred,
            )
        }.getOrNull() ?: return emptyList()
        val cdata = Regex("""<content[^>]*><!\[CDATA\[(.*?)]]></content>""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.groupValues?.get(1)
        if (cdata.isNullOrBlank()) {
            android.util.Log.w("QrcProbe", "no content cdata, len=${body.length} head=${body.take(90)}")
            return emptyList()
        }
        val payload = decodeQrcPayload(cdata)
        if (payload == null) {
            android.util.Log.w("QrcProbe", "decode failed, cdataLen=${cdata.length}")
            return emptyList()
        }
        val parsed = parseQrc(payload)
        android.util.Log.d(
            "QrcProbe",
            "ok lines=${parsed.size} words=${parsed.sumOf { it.words.size }} head=${payload.take(60)}",
        )
        return parsed
    }
    /**
     * 用歌手名反查 singermid。
     *
     * 有些歌曲对象来自老接口，`singer[].mid` 是空的；直接拿空 mid 跳歌手页会静默失败
     * （点了没反应），所以这里补一次歌手搜索兜底。
     */
    suspend fun resolveSingerMid(name: String, cred: QQCredential?): String? {
        if (name.isBlank()) return null
        val body = runCatching {
            http.getText(
                "$API/soso/fcgi-bin/client_search_cp",
                listOf(
                    "w" to name, "t" to "1", "format" to "json",
                    "p" to "1", "n" to "1", "cr" to "1", "aggr" to "1",
                ),
                cred,
            )
        }.getOrNull() ?: return null
        return Regex(""""singerMid":"([0-9A-Za-z]+)"""").find(body)?.groupValues?.get(1)
            ?: Regex(""""mid":"([0-9A-Za-z]+)"""").find(body)?.groupValues?.get(1)
    }
    /**
     * 按歌曲 mid 取这首歌的歌手引用（含 singermid）。
     *
     * `按名字搜索歌手` 那条路在公开接口上取不到 id（`client_search_cp?t=1` 返回空），
     * 但单曲详情里 `singer[].mid` 是齐的，所以用它兜底。
     */
    suspend fun singerRefsOf(songMid: String, cred: QQCredential?): List<ArtistRef> {
        if (songMid.isBlank()) return emptyList()
        val body = runCatching {
            http.getText(
                "$API/v8/fcg-bin/fcg_play_single_song.fcg",
                listOf("songmid" to songMid, "format" to "json", "platform" to "yqq", "needNewCode" to "0"),
                cred,
            )
        }.getOrNull() ?: return emptyList()
        val block = Regex(""""singer":\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
            ?: return emptyList()
        val items = Regex("""\{(.*?)}""", RegexOption.DOT_MATCHES_ALL).findAll(block)
        return items.mapNotNull { item ->
            val fields = item.groupValues[1]
            fun field(key: String): String? =
                Regex(""""$key":"?([^",}]+)"?""").find(fields)?.groupValues?.get(1)
            val name = field("name") ?: return@mapNotNull null
            val mid = field("mid")?.takeIf { it.isNotBlank() && it != "0" }
            val id = field("id")?.toLongOrNull() ?: 0L
            ArtistRef(id = id, mid = mid, name = name)
        }.toList()
    }
    // MARK: 歌词

    suspend fun lyric(mid: String, cred: QQCredential?): Lyric {
        if (mid.isEmpty()) return Lyric()
        val body = http.getJson(
            "$API/lyric/fcgi-bin/fcg_query_lyric_new.fcg",
            listOf(
                "songmid" to mid, "format" to "json", "nobase64" to "1", "g_tk" to "5381",
                "loginUin" to (cred?.uin ?: "0"), "hostUin" to "0", "inCharset" to "utf8",
                "outCharset" to "utf-8", "notice" to "0", "platform" to "yqq.json",
                "needNewCode" to "0",
            ),
            cred,
        )
        val retcode = body.obj()?.int("retcode") ?: body.obj()?.int("code") ?: 0
        if (retcode != 0) return Lyric()
        return Lyric(
            original = decodeLyric(body.obj()?.str("lyric")),
            translation = decodeLyric(body.obj()?.str("trans")),
        )
    }

    // MARK: 喜欢 / 收藏

    /**
     * 收藏 / 取消收藏单曲（写入「我喜欢」，dirId=201）。
     *
     * 旧实现走 `splcloud/fcgi-bin/fcg_music_add2songdir.fcg` 与
     * `qzone/fcgi-bin/fcg_music_delbatchsong.fcg`，实测这两个接口都已经下线：
     * 添加返回的是 `<script>...no permit...invalid request...</script>`（HTTP 200！），
     * 删除直接 404，App 里表现成 HTTP 501。因为添加那条只看 HTTP 状态就当成成功，
     * 于是出现「星星变绿了，但「我喜欢」里没有这首歌」。
     *
     * 现在统一走 musicu 的 `music.musicasset.PlaylistDetailWrite`，并且**必须**看到
     * `code == 0` 才算成功，否则抛出真实错误码，界面不会再把失败画成成功。
     */
    /**
     * 写入用的 comm。字段照 Lilt（`mygo-qyin-main/internal/qqmusic/client.go` 的 authenticatedComm）：
     * `ct=11 / cv=14090008 / v=14090008 / chid=10003505 / tmeAppID=qqmusic`，身份放在 **`qq`** 字段，
     * 而不是我们读接口习惯用的 `uin`。写接口对这套字段比读接口严格得多。
     */
    private fun writeComm(cred: QQCredential): JsonObject = buildJsonObject {
        put("ct", 11)
        put("cv", 14090008)
        put("v", 14090008)
        put("chid", "10003505")
        put("tmeAppID", "qqmusic")
        put("qq", cred.uin)
        put("authst", cred.musicKey)
        put("tmeLoginType", 1)
    }

    /**
     * 写请求必须带完整的 cookie：`uin / qqmusic_uin / qm_keyst / qqmusic_key`。
     * 抓下来的 cookie 里不一定有 `qqmusic_key`，缺它写接口会回 1101（未登录）。
     */
    private fun writeCred(cred: QQCredential): QQCredential = cred.copy(
        cookie = "uin=${cred.uin}; qqmusic_uin=${cred.uin}; " +
            "qm_keyst=${cred.musicKey}; qqmusic_key=${cred.musicKey}",
    )

    /** 服务端是否已喜欢这首（`SongFavRead/IsSongFanByMid`）。 */
    suspend fun isLiked(songMid: String, cred: QQCredential): Boolean {
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.musicasset.SongFavRead")
                put("method", "IsSongFanByMid")
                put("param", buildJsonObject {
                    putJsonArray("v_songMid") { add(JsonPrimitive(songMid)) }
                })
            })
        }.toString()
        val body = http.postJson(MUSICU, payload, writeCred(cred)).toString()
        return Regex(""""$songMid"\s*:\s*true""").containsMatchIn(body)
    }

    /**
     * 收藏 / 取消收藏单曲（写入「我喜欢」，dirId=201）。
     *
     * 参数形状照 Lilt：`param = {dirId:201, v_songInfo:[{songId, songType:0}]}`，
     * 注意是 `v_songInfo` 与**数字 songId**，不是 `songInfoList` + `mid`——
     * 后者会直接被服务端拒掉（实测 code 500026 然后 1101）。
     *
     * 返回真实的 `req_0.code`，由调用方重新查询服务端状态来判定成功与否。
     */
    suspend fun setLiked(song: Song, liked: Boolean, cred: QQCredential): Int {
        val method = if (liked) "AddSonglist" else "DelSonglist"
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.musicasset.PlaylistDetailWrite")
                put("method", method)
                put("param", buildJsonObject {
                    put("dirId", 201)
                    putJsonArray("v_songInfo") {
                        add(buildJsonObject {
                            put("songId", song.id)
                            put("songType", 0)
                        })
                    }
                })
            })
        }.toString()
        val body = http.postJson(MUSICU, payload, writeCred(cred))
        val outer = body.obj()?.int("code") ?: -1
        val inner = body.obj()?.obj("req_0")?.int("code") ?: outer
        android.util.Log.d(
            "LikeCall",
            "$method id=${song.id} mid=${song.mid} outer=$outer inner=$inner body=${body.toString().take(200)}",
        )
        return if (outer != 0) outer else inner
    }
    /** 把一首歌加进指定歌单（dirId 为歌单 id，201 是「我喜欢」）。返回 req_0.code，0 为成功。 */
    suspend fun addSongToPlaylist(song: Song, dirId: Long, cred: QQCredential): Int {
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.musicasset.PlaylistDetailWrite")
                put("method", "AddSonglist")
                put("param", buildJsonObject {
                    put("dirId", dirId)
                    putJsonArray("v_songInfo") {
                        add(buildJsonObject {
                            put("songId", song.id)
                            put("songType", 0)
                        })
                    }
                })
            })
        }.toString()
        val body = http.postJson(MUSICU, payload, writeCred(cred))
        val inner = body.obj()?.obj("req_0")?.int("code") ?: -1
        android.util.Log.d("AddToPlaylist", "dirId=$dirId song=${song.id} code=$inner")
        return inner
    }

    /** 从指定歌单移除一首歌。参数形状与添加一致，只是 method 换成 DelSonglist。 */
    suspend fun removeSongFromPlaylist(song: Song, dirId: Long, cred: QQCredential): Int {
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.musicasset.PlaylistDetailWrite")
                put("method", "DelSonglist")
                put("param", buildJsonObject {
                    put("dirId", dirId)
                    putJsonArray("v_songInfo") {
                        add(buildJsonObject {
                            put("songId", song.id)
                            put("songType", 0)
                        })
                    }
                })
            })
        }.toString()
        val body = http.postJson(MUSICU, payload, writeCred(cred))
        val inner = body.obj()?.obj("req_0")?.int("code") ?: -1
        android.util.Log.d("AddToPlaylist", "remove dirId=$dirId song=${song.id} code=$inner")
        return inner
    }
    /** 新建歌单，返回新的 dirId（失败返回 null）。 */
    suspend fun createPlaylist(name: String, cred: QQCredential): Long? {
        val payload = buildJsonObject {
            put("comm", writeComm(cred))
            put("req_0", buildJsonObject {
                put("module", "music.musicasset.PlaylistBaseWrite")
                put("method", "AddPlaylist")
                put("param", buildJsonObject { put("dirName", name) })
            })
        }.toString()
        val body = http.postJson(MUSICU, payload, writeCred(cred))
        val data = body.obj()?.obj("req_0")?.obj("data")
        val id = data?.long("dirId") ?: data?.long("tid") ?: data?.long("dissid")
        android.util.Log.d("AddToPlaylist", "create name=$name body=${body.toString().take(200)}")
        return id
    }
    suspend fun setPlaylistSubscribed(playlistId: Long, subscribed: Boolean, cred: QQCredential) {
        val fields = listOf(
            "loginUin" to cred.uin, "hostUin" to "0", "inCharset" to "GB2312",
            "outCharset" to "utf8", "platform" to "yqq", "format" to "json",
            "g_tk" to "799643780", "uin" to cred.uin, "dissid" to playlistId.toString(),
            "notice" to "0", "needNewCode" to "0", "from" to "1",
            "optype" to if (subscribed) "1" else "2", "utf8" to "1",
        )
        confirm(http.postForm("$API/folder/fcgi-bin/fcg_qm_order_diss.fcg", fields, cred))
    }

    // MARK: 每日推荐

    /** 每日推荐是「今日私享」歌单，编号只出现在网页里，登录后读取首页 HTML 取编号。 */
    suspend fun dailyPlaylistId(cred: QQCredential): Long {
        val pageUrl = MusicSourceConfig.requireEndpoint(MusicSourceConfig.dailyRecommendPageUrl, "dailyRecommendPageUrl")
        val html = http.getText(pageUrl, emptyList(), cred)
        val anchor = html.indexOf("今日私享")
        if (anchor < 0) throw QQMusicException.Unavailable("当前账号没有可用的每日推荐。")
        val tail = html.substring(anchor, minOf(html.length, anchor + 4000))
        val match = Regex("""data-rid="(\d+)"""").find(tail)
            ?: throw QQMusicException.Unavailable("当前账号没有可用的每日推荐。")
        return match.groupValues[1].toLongOrNull()
            ?: throw QQMusicException.Unavailable("当前账号没有可用的每日推荐。")
    }

    // MARK: 共享工具

    /**
     * QQ 的 `g_tk` 必须由会话里的 skey（我这里叫 musicKey）算出来，不是一个常数。
     * 之前一律写死 5381，读接口宽容所以没暴露，写接口会直接拒绝——
     * 这就是收藏返回 `req_0.code = 500026`、而界面还以为成功的原因。
     */
    internal fun gTk(cred: QQCredential?): Int {
        val key = cred?.musicKey
        if (key.isNullOrEmpty()) return 5381
        var hash = 5381
        for (c in key) hash = (hash * 33 + c.code) and 0x7fffffff
        return hash
    }

    internal fun commPublic(cred: QQCredential?): JsonObject = comm(cred)

    internal fun comm(cred: QQCredential?): JsonObject = buildJsonObject {
        put("ct", 24)
        put("cv", 4747474)
        put("platform", "yqq.json")
        put("format", "json")
        put("inCharset", "utf-8")
        put("outCharset", "utf-8")
        put("notice", 0)
        put("need_new_code", 1)
        put("g_tk", gTk(cred))
        put("g_tk_new_20200303", gTk(cred))
        put("uin", cred?.uin ?: "0")
        if (cred != null) {
            // authst 必须是会话里的 music key（cookie 名 qm_keyst）。
            // 之前直接用 cred.musicKey，写接口一直回 1101（未登录/鉴权失败），
            // 而读接口宽容所以看不出问题。这里优先取 cookie 里的 qm_keyst，并把长度打出来比对。
            val fromCookie = cred.cookie
                .split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("qm_keyst=") }
                ?.substringAfter('=')
                ?.takeIf { it.isNotEmpty() }
            val key = fromCookie ?: cred.musicKey
            put("authst", key)
            android.util.Log.d(
                "AuthKey",
                "musicKey.len=${cred.musicKey.length} cookieKey.len=${fromCookie?.length ?: -1} used=${if (fromCookie != null) "cookie" else "cred"}",
            )
        }
    }

    internal fun ensureSuccess(body: JsonElement) {
        val code = body.obj()?.int("code") ?: return
        if (code == 0) return
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        throw QQMusicException.Server(code, body.obj()?.str("msg") ?: body.obj()?.str("message"))
    }

    private suspend fun confirm(body: JsonElement) {
        val object0 = body.obj() ?: return
        val code = object0.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        if (code != 0) {
            throw QQMusicException.Server(code, object0.str("msg") ?: object0.str("message"))
        }
    }

    private fun decodeLyric(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        if (text.contains("[")) return text
        return runCatching { String(java.util.Base64.getDecoder().decode(text)) }.getOrDefault(text)
    }

    companion object {
        internal val API: String
            get() = MusicSourceConfig.requireEndpoint(MusicSourceConfig.apiBaseUrl, "apiBaseUrl")
        internal val MUSICU: String
            get() = MusicSourceConfig.requireEndpoint(MusicSourceConfig.rpcEndpointUrl, "rpcEndpointUrl")

        private fun generateGuid(): String =
            (1..10).joinToString("") { (0..9).random().toString() }

        internal fun absoluteUrl(value: String?): String? {
            if (value.isNullOrBlank()) return null
            val trimmed = value.trim()
            val normalized = when {
                trimmed.startsWith("//") -> "https:$trimmed"
                trimmed.startsWith("http://") -> "https://" + trimmed.removePrefix("http://")
                trimmed.startsWith("https://") -> trimmed
                else -> "https://$trimmed"
            }
            return normalized
        }
    }
}

data class Profile(
    val userID: Long,
    val nickname: String,
    val avatar: String?,
)

/** 「我喜欢」的结果：歌曲 + 拿不到时的原因说明。 */
data class LikedResult(val songs: List<Song>, val note: String?)

// MARK: - JSON 解析

internal fun parseSong(source: JsonObject): Song? {
    val id = source.long("id") ?: source.long("songid") ?: return null
    val mid = (source.str("mid") ?: source.str("songmid")).orEmpty()
    if (mid.isEmpty()) return null
    val artists = source.arr("singer")?.objects().orEmpty().mapNotNull { singer ->
        val name = singer.str("title") ?: singer.str("name") ?: return@mapNotNull null
        ArtistRef(
            id = singer.long("id") ?: 0,
            mid = singer.str("mid"),
            name = name,
        )
    }
    val album = source.obj("album")
    val albumMid = album?.str("mid") ?: album?.str("albummid") ?: source.str("albummid")
    val albumName = album?.str("title") ?: album?.str("name")
        ?: album?.str("albumname") ?: source.str("albumname").orEmpty()
    val albumId = album?.long("id") ?: source.long("albumid") ?: 0
    val interval = source.double("interval") ?: 0.0
    val mediaMid = source.obj("file")?.str("media_mid") ?: source.str("strMediaMid")
    val title = source.str("title")?.takeIf { it.isNotBlank() }
        ?: source.str("name")?.takeIf { it.isNotBlank() }
        ?: source.str("songname")
        ?: return null
    return Song(
        id = id,
        mid = mid,
        title = title,
        subtitle = source.str("subtitle").orEmpty(),
        artists = artists,
        albumId = albumId,
        albumMid = albumMid,
        albumName = albumName,
        durationMs = (interval * 1000).toLong(),
        mediaMid = mediaMid,
    )
}

internal fun parsePlaylist(source: JsonObject, ownerName: String, subscribed: Boolean): Playlist? {
    val id = source.long("dissid") ?: source.long("tid") ?: source.long("dirid") ?: return null
    if (id <= 0) return null
    val title = source.str("dissname") ?: source.str("diss_name")
        ?: source.str("rcmdcontent") ?: return null
    if (title.isBlank()) return null
    val dirid = source.long("dirid") ?: 0
    // 「收藏的歌单」把作者放在 creator 对象里，「我创建的歌单」用 nickname/nick，
    // 搜索接口直接给字符串；逐个取值，最后才退回调用方提供的账号名。
    val creator = source.obj("creator")?.str("name")
        ?: source.obj("creator")?.str("nick")
        ?: source.str("creator")?.takeIf { it.isNotBlank() }
        ?: source.str("nickname")
        ?: source.str("nick")
        ?: ownerName
    return Playlist(
        id = id,
        title = title,
        creator = creator.orEmpty(),
        artwork = QQMusicApi.absoluteUrl(
            source.str("logo") ?: source.str("diss_cover") ?: source.str("cover")
                ?: source.str("imgurl"),
        ),
        trackCount = source.int("song_cnt") ?: source.int("songnum")
            ?: source.int("diss_songnum") ?: source.int("listennum") ?: 0,
        isFavorites = dirid == 201L,
        isSubscribed = subscribed,
        dirid = dirid,
    )
}

internal fun parseSongs(array: JsonArray?): List<Song> =
    array?.objects().orEmpty().mapNotNull { parseSong(it) }

internal fun JsonElement.asPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

/**
 * 把播放地址的主机换成 [host]，保留 scheme、路径与查询串（vkey 在 query 里，不能动）。
 * 解析失败时原样返回，绝不抛出——这条路径在播放前调用，抛异常等于播不了。
 */
internal fun rewritePlayHost(url: String, host: String): String = runCatching {
    val parsed = java.net.URI(url)
    java.net.URI(
        parsed.scheme, parsed.userInfo, host, parsed.port, parsed.path, parsed.query, parsed.fragment,
    ).toString()
}.getOrDefault(url)

/**
 * 解析收藏歌单接口 `v_list` 里的一条。
 *
 * 字段名各版本不统一，实测返回的是 `{tid, dirId, name, songnum, logo, uin}`：
 * 数字字段可能是字符串，标题可能是 `dirName`/`dissname`/`name`，封面可能是 `logo`/`bigpicUrl`。
 * 逐候选取值，缺关键字段就丢弃这一条。
 */
internal fun favPlaylistFrom(row: kotlinx.serialization.json.JsonObject): Playlist? {
    fun longOf(vararg keys: String): Long = keys.firstNotNullOfOrNull { key ->
        row[key]?.let { element ->
            (element as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
        }
    } ?: 0L

    fun strOf(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (row[key] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf { it.isNotBlank() }
    }

    // 详情接口用 tid（dissid），加歌接口用 dirId——两个都要留着，不能混。
    val tid = longOf("tid", "dissid", "id")
    val dirId = longOf("dirId")
    val title = strOf("dirName", "dissname", "name", "title") ?: return null
    val id = if (tid > 0) tid else dirId
    if (id <= 0) return null
    return Playlist(
        id = id,
        title = title,
        creator = strOf("nick", "creator", "uin").orEmpty(),
        artwork = strOf("bigpicUrl", "picUrl", "logo", "cover", "picurl")?.let(::normalizeArtwork),
        trackCount = longOf("songNum", "songnum", "song_cnt").toInt(),
        isSubscribed = true,
        dirid = if (dirId > 0) dirId else id,
    )
}

/** 把封面地址补成 https 绝对地址（收藏歌单的 logo 常是 // 或裸域名形式）。 */
internal fun normalizeArtwork(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.startsWith("http://") -> "https://" + trimmed.removePrefix("http://")
        trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("//") -> "https:$trimmed"
        else -> "https://$trimmed"
    }
}

/** 写接口用的 comm（与 class 内部 writeComm 等价，供 discovery 等外部调用）。 */
internal fun musicuWriteComm(cred: QQCredential): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.buildJsonObject {
        put("ct", 11)
        put("cv", 14090008)
        put("v", 14090008)
        put("chid", "10003505")
        put("tmeAppID", "qqmusic")
        put("qq", cred.uin)
        put("authst", cred.musicKey)
        put("tmeLoginType", 1)
    }

/** 写接口用的凭据：显式重写 cookie，缺 qqmusic_key 时写会对不上。 */
internal fun musicuWriteCred(cred: QQCredential): QQCredential = cred.copy(
    cookie = "uin=${cred.uin}; qqmusic_uin=${cred.uin}; " +
        "qm_keyst=${cred.musicKey}; qqmusic_key=${cred.musicKey}",
)