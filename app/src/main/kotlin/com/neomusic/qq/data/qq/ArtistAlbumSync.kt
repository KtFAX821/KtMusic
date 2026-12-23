package com.neomusic.qq.data.qq

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 歌手关注与专辑收藏同步层：
 * 1. 修正旧 CGI 写死 `g_tk=5381` 与缺失 Cookie (`qqmusic_key`/`qm_keyst`) 导致无法关注或列表为空的问题。
 * 2. 歌手关注/取关优先走新版 `Concern.ConcernSystemServer / cgi_concern_user_v2`（opertype=0 关注 / 1 取消），
 *    失败时回退到携带真实 `g_tk` 的 `fcg_order_singer_add/del.fcg`。
 * 3. 已关注歌手拉取携带真实 `g_tk` + 完整登录参数与 Cookie，兼容多种响应结构并去重。
 * 4. 收藏专辑拉取优先走 `music.musicasset.AlbumFavRead / GetAlbumFavInfo_v2`，回退 `fcg_get_profile_order_asset.fcg`。
 */
object ArtistAlbumSync {

    internal fun computeGTk(cred: QQCredential?): Int {
        val key = extractMusicKey(cred)
        if (key.isEmpty()) return 5381
        var hash = 5381
        for (c in key) {
            hash = (hash * 33 + c.code) and 0x7fffffff
        }
        return hash
    }

    internal fun extractMusicKey(cred: QQCredential?): String {
        if (cred == null) return ""
        val fromCookie = cred.cookie
            .split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("qm_keyst=") || it.startsWith("qqmusic_key=") }
            ?.substringAfter('=')
            ?.takeIf { it.isNotEmpty() }
        return fromCookie ?: cred.musicKey
    }

    internal fun buildWriteCred(cred: QQCredential): QQCredential {
        val key = extractMusicKey(cred)
        val loginType = if (key.startsWith("W_X")) 1 else 2
        return cred.copy(
            musicKey = key,
            cookie = "uin=${cred.uin}; qqmusic_uin=${cred.uin}; qm_keyst=$key; qqmusic_key=$key; tmeLoginType=$loginType",
        )
    }

    internal fun webkitComm(cred: QQCredential): JsonObject {
        val key = extractMusicKey(cred)
        val gtk = computeGTk(cred)
        val loginType = if (key.startsWith("W_X")) 1 else 2
        return buildJsonObject {
            put("ct", 20)
            put("cv", 2276)
            put("platform", "wk_v17")
            put("format", "json")
            put("inCharset", "utf-8")
            put("outCharset", "utf-8")
            put("notice", 0)
            put("needNewCode", 1)
            put("tmeAppID", "qqmusic")
            put("tmeLoginType", loginType)
            put("uin", cred.uin)
            put("qq", cred.uin)
            put("authst", key)
            put("g_tk", gtk)
            put("g_tk_new_20200303", gtk)
        }
    }

    internal fun androidWriteComm(cred: QQCredential): JsonObject {
        val key = extractMusicKey(cred)
        val loginType = if (key.startsWith("W_X")) 1 else 2
        return buildJsonObject {
            put("ct", 11)
            put("cv", 14090008)
            put("v", 14090008)
            put("chid", "10003505")
            put("tmeAppID", "qqmusic")
            put("tmeLoginType", loginType)
            put("qq", cred.uin)
            put("uin", cred.uin)
            put("authst", key)
            put("format", "json")
        }
    }

    suspend fun fetchFollowedArtists(http: QQHttp, cred: QQCredential): List<ArtistRef> {
        val wCred = buildWriteCred(cred)
        val gtk = computeGTk(wCred).toString()
        val body = http.getJson(
            "${QQMusicApi.API}/rsc/fcgi-bin/fcg_order_singer_getlist.fcg",
            listOf(
                "utf8" to "1",
                "page" to "1",
                "perpage" to "100",
                "uin" to wCred.uin,
                "loginUin" to wCred.uin,
                "hostUin" to "0",
                "g_tk" to gtk,
                "g_tk_new_20200303" to gtk,
                "format" to "json",
                "inCharset" to "utf8",
                "outCharset" to "utf-8",
                "notice" to "0",
                "platform" to "yqq.json",
                "needNewCode" to "0",
            ),
            wCred,
        )
        val root = body.obj() ?: return emptyList()
        val code = root.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        return parseFollowedArtistsJson(root)
    }

    internal fun parseFollowedArtistsJson(root: JsonObject): List<ArtistRef> {
        val rawList: JsonArray? = root.arr("list")
            ?: root.obj("data")?.arr("list")
            ?: root.obj("data")?.arr("singerlist")
        val seen = HashSet<String>()
        return rawList?.objects().orEmpty().mapNotNull { row ->
            val singerMid = (row.str("singer_mid") ?: row.str("singerMID") ?: row.str("mid"))
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!seen.add(singerMid)) return@mapNotNull null
            val name = (row.str("singer_name") ?: row.str("singerName") ?: row.str("name"))
                .orEmpty().ifBlank { singerMid }
            val pic = row.str("singer_pic")?.takeIf { it.isNotBlank() }
                ?: artistArtwork(singerMid)
            ArtistRef(
                id = row.long("singer_id") ?: row.long("singerID") ?: row.long("id") ?: 0L,
                mid = singerMid,
                name = name,
                artwork = pic,
            )
        }
    }

    suspend fun setArtistFollowed(http: QQHttp, mid: String, followed: Boolean, cred: QQCredential) {
        val wCred = buildWriteCred(cred)
        // 路径 1：新版 Concern.ConcernSystemServer / cgi_concern_user_v2
        val rpcErr = runCatching {
            val payload = buildJsonObject {
                put("comm", webkitComm(wCred))
                putJsonObject("req_0") {
                    put("module", "Concern.ConcernSystemServer")
                    put("method", "cgi_concern_user_v2")
                    putJsonObject("param") {
                        put("opertype", if (followed) 0 else 1)
                        put("source", 0)
                        put("encrypt_singerid", 1)
                        putJsonObject("userinfo") {
                            put("usertype", 1)
                            put("userid", mid)
                        }
                    }
                }
            }.toString()
            val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
            val root = body.obj()
            val outer = root?.int("code") ?: -1
            val req0 = root?.obj("req_0")
            val inner = req0?.int("code") ?: outer
            val dataCode = req0?.obj("data")?.int("code") ?: 0
            if (outer == 1000 || inner == 1000) throw QQMusicException.NotLoggedIn()
            if (outer == 0 && inner == 0 && dataCode == 0) return
            throw QQMusicException.Server(if (dataCode != 0) dataCode else inner, req0?.obj("data")?.str("msg"))
        }.exceptionOrNull()

        if (rpcErr is QQMusicException.NotLoggedIn) throw rpcErr

        // 路径 2：修正后的旧版 CGI（携带真实 g_tk + uin + 完整 Cookie）
        val gtk = computeGTk(wCred).toString()
        val path = if (followed) "fcg_order_singer_add.fcg" else "fcg_order_singer_del.fcg"
        val body = runCatching {
            http.getJson(
                "${QQMusicApi.API}/rsc/fcgi-bin/$path",
                listOf(
                    "g_tk" to gtk,
                    "g_tk_new_20200303" to gtk,
                    "uin" to wCred.uin,
                    "loginUin" to wCred.uin,
                    "hostUin" to "0",
                    "utf8" to "1",
                    "format" to "json",
                    "inCharset" to "utf8",
                    "outCharset" to "utf-8",
                    "notice" to "0",
                    "platform" to "yqq.json",
                    "needNewCode" to "0",
                    "singermid" to mid,
                ),
                wCred,
            )
        }.getOrElse {
            throw (rpcErr ?: QQMusicException.Server(0, "关注操作失败，请稍后重试。"))
        }
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        if (code != 0) throw QQMusicException.Server(code, body.obj()?.str("msg"))
    }

    suspend fun fetchFollowedAlbums(http: QQHttp, cred: QQCredential): List<Album> {
        val wCred = buildWriteCred(cred)
        // 路径 1：新版 AlbumFavRead / GetAlbumFavInfo_v2（需要 encrypt_uin）
        val euin = wCred.encryptUin.ifBlank { fetchEncryptUin(http, wCred).orEmpty() }
        if (euin.isNotBlank()) {
            val modern = runCatching {
                val payload = buildJsonObject {
                    put("comm", androidWriteComm(wCred))
                    putJsonObject("req_0") {
                        put("module", "music.musicasset.AlbumFavRead")
                        put("method", "GetAlbumFavInfo_v2")
                        putJsonObject("param") {
                            put("euin", euin)
                            put("offset", 0)
                            put("size", 100)
                        }
                    }
                }.toString()
                val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
                val req0 = body.obj()?.obj("req_0")
                if (req0?.int("code") == 0) {
                    parseModernFollowedAlbums(req0.obj("data"))
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())
            if (modern.isNotEmpty()) return modern
        }

        // 路径 2：修正后的旧版 fcg_get_profile_order_asset.fcg（补齐 g_tk / hostuin / loginUin / format）
        val gtk = computeGTk(wCred).toString()
        val body = http.getJson(
            "${QQMusicApi.API}/fav/fcgi-bin/fcg_get_profile_order_asset.fcg",
            listOf(
                "ct" to "20",
                "cid" to "205360956",
                "userid" to wCred.uin,
                "hostuin" to wCred.uin,
                "loginUin" to wCred.uin,
                "reqtype" to "2",
                "sin" to "0",
                "ein" to "99",
                "g_tk" to gtk,
                "format" to "json",
                "inCharset" to "utf8",
                "outCharset" to "utf-8",
                "notice" to "0",
                "platform" to "yqq.json",
                "needNewCode" to "0",
            ),
            wCred,
        )
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        return body.obj()?.obj("data")?.arr("albumlist")?.objects().orEmpty().mapNotNull { row ->
            val albumMid = (row.str("albummid") ?: row.str("albumMID"))?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            Album(
                id = row.long("albumid") ?: row.long("albumID") ?: 0L,
                mid = albumMid,
                title = (row.str("albumname") ?: row.str("albumName")).orEmpty(),
                artist = (row.str("singername") ?: row.str("singerName")).orEmpty(),
                artwork = albumArtwork(albumMid),
                publishDate = row.str("pubtime"),
            )
        }
    }

    internal fun parseModernFollowedAlbums(data: JsonObject?): List<Album> {
        val list = data?.arr("v_list")?.objects().orEmpty()
        val seen = HashSet<String>()
        return list.mapNotNull { row ->
            val mid = (row.str("mid") ?: row.str("albumMid") ?: row.str("albummid"))
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!seen.add(mid)) return@mapNotNull null
            val artist = row.arr("v_singer")?.objects().orEmpty()
                .mapNotNull { it.str("name")?.takeIf { n -> n.isNotBlank() } }
                .joinToString(" / ")
                .ifBlank { row.str("singerName") ?: row.str("singername").orEmpty() }
            Album(
                id = row.long("id") ?: row.long("albumId") ?: 0L,
                mid = mid,
                title = (row.str("name") ?: row.str("albumName") ?: row.str("albumname")).orEmpty(),
                artist = artist,
                artwork = row.str("logo")?.takeIf { it.isNotBlank() } ?: albumArtwork(mid),
                publishDate = row.str("pubtime"),
            )
        }
    }

    private suspend fun fetchEncryptUin(http: QQHttp, wCred: QQCredential): String? {
        val payload = buildJsonObject {
            put("comm", androidWriteComm(wCred))
            putJsonObject("req_0") {
                put("module", "music.UnifiedHomepage.UnifiedHomepageSrv")
                put("method", "GetHomepageHeader")
                putJsonObject("param") {
                    put("uin", wCred.uin)
                }
            }
        }.toString()
        val body = runCatching { http.postJson(QQMusicApi.MUSICU, payload, wCred) }.getOrNull() ?: return null
        val text = body.toString()
        return Regex(""""encryptUin"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
            ?: Regex(""""encrypt_uin"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
    }
}
