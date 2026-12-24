package com.neomusic.qq.data.qq

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 账号资产同步层（关注歌手 / 收藏专辑 / 收藏歌单）：
 * 1. 通过 `fcg_get_profile_homepage.fcg`（优先）+ `GetHomepageHeader`（回退）可靠获取 `encrypt_uin`。
 * 2. 关注歌手：优先新版 `music.concern.RelationList / GetFollowSingerList`，回退
 *    `fcg_order_singer_getlist.fcg` 与 `fcg_get_profile_order_asset.fcg (reqtype=1)`。
 * 3. 收藏专辑：优先新版 `music.musicasset.AlbumFavRead / GetAlbumFavInfo_v2`（webkitComm + euin + 分页），
 *    回退 `webComm` 与 `fcg_get_profile_order_asset.fcg (reqtype=2)`。
 * 4. 收藏歌单：优先新版 `music.musicasset.PlaylistFavRead / GetPlaylistFavInfo_v2`（webkitComm + uin=euin + 分页），
 *    回退 `fcg_get_profile_order_asset.fcg (reqtype=3)` 并正确解析 `data.cdlist[]`（兼容 `disslist[]`）。
 * 5. 关注/取关歌手：优先 `Concern.ConcernSystemServer / cgi_concern_user_v2`，回退 `fcg_order_singer_add/del.fcg`。
 */
object ArtistAlbumSync {

    private val encryptUinCache = ConcurrentHashMap<String, String>()

    @Volatile
    var lastArtistSyncTrace: String = ""
        private set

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
        val merged = LinkedHashMap<String, String>()
        for (part in cred.cookie.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val k = trimmed.substring(0, eq).trim()
                val v = trimmed.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) merged[k] = v
            }
        }
        if (cred.uin.isNotBlank()) {
            merged.putIfAbsent("uin", cred.uin)
            merged["qqmusic_uin"] = cred.uin
            if (loginType == 1) merged.putIfAbsent("wxuin", cred.uin)
        }
        if (key.isNotBlank()) {
            merged["qm_keyst"] = key
            merged["qqmusic_key"] = key
        }
        merged.putIfAbsent("tmeLoginType", loginType.toString())
        val cookieStr = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return cred.copy(musicKey = key, cookie = cookieStr)
    }

    internal fun webkitComm(cred: QQCredential): JsonObject {
        val key = extractMusicKey(cred)
        val gtk = computeGTk(cred)
        val loginType = if (key.startsWith("W_X")) 1 else 2
        return buildJsonObject {
            put("ct", 20)
            put("cv", 2276)
            put("v", 13020508)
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

    internal fun webComm(cred: QQCredential): JsonObject {
        val key = extractMusicKey(cred)
        val gtk = computeGTk(cred)
        val loginType = if (key.startsWith("W_X")) 1 else 2
        return buildJsonObject {
            put("ct", 24)
            put("cv", 4747474)
            put("platform", "yqq.json")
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

    /** 可靠解析当前账号的 encrypt_uin：先看凭据/缓存，再查 profile_homepage，最后回退 UnifiedHomepage。 */
    suspend fun resolveEncryptUin(http: QQHttp, cred: QQCredential): String {
        val direct = cred.encryptUin.trim()
        if (direct.isNotEmpty()) {
            encryptUinCache[cred.uin] = direct
            return direct
        }
        val fromCookie = cred.cookie
            .split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("euin=") }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (fromCookie != null) {
            encryptUinCache[cred.uin] = fromCookie
            return fromCookie
        }
        encryptUinCache[cred.uin]?.let { if (it.isNotEmpty()) return it }

        val wCred = buildWriteCred(cred)
        val gtk = computeGTk(wCred).toString()

        // 路径 1：fcg_get_profile_homepage.fcg -> data.creator.encrypt_uin（2026 实测最稳）
        val fromProfile = runCatching {
            val body = http.getJson(
                "${QQMusicApi.API}/rsc/fcgi-bin/fcg_get_profile_homepage.fcg",
                listOf(
                    "userid" to wCred.uin,
                    "cid" to "205360838",
                    "ct" to "20",
                    "cv" to "2276",
                    "reqfrom" to "1",
                    "reqtype" to "0",
                    "format" to "json",
                    "uin" to wCred.uin,
                    "loginUin" to wCred.uin,
                    "hostUin" to "0",
                    "g_tk" to gtk,
                    "g_tk_new_20200303" to gtk,
                    "platform" to "yqq.json",
                    "needNewCode" to "0",
                ),
                wCred,
            )
            body.obj()?.obj("data")?.obj("creator")?.str("encrypt_uin")
                ?.takeIf { it.isNotBlank() }
                ?: extractEncryptUinFromText(body.toString())
        }.getOrNull()
        if (!fromProfile.isNullOrBlank()) {
            encryptUinCache[cred.uin] = fromProfile
            return fromProfile
        }

        // 路径 2：music.UnifiedHomepage.UnifiedHomepageSrv / GetHomepageHeader
        val fromHeader = runCatching {
            val payload = buildJsonObject {
                put("comm", webkitComm(wCred))
                putJsonObject("req_0") {
                    put("module", "music.UnifiedHomepage.UnifiedHomepageSrv")
                    put("method", "GetHomepageHeader")
                    putJsonObject("param") {
                        put("uin", wCred.uin)
                    }
                }
            }.toString()
            val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
            extractEncryptUinFromText(body.toString())
        }.getOrNull()
        if (!fromHeader.isNullOrBlank()) {
            encryptUinCache[cred.uin] = fromHeader
            return fromHeader
        }
        return ""
    }

    internal fun extractEncryptUinFromText(text: String): String? =
        Regex(""""encrypt_uin"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
            ?: Regex(""""encryptUin"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)

    /** 真实关注歌手：music.concern.RelationList/GetFollowSingerList (多参数/多端兼容 + 分页) -> fcg_order_singer_getlist -> profile_order_asset(reqtype=1,4)。 */
    suspend fun fetchFollowedArtists(http: QQHttp, cred: QQCredential): List<ArtistRef> {
        val wCred = buildWriteCred(cred)
        val euin = resolveEncryptUin(http, wCred)
        val trace = ArrayList<String>()
        trace.add("euin=${if (euin.isNotEmpty()) "ok(${euin.length})" else "empty"}")

        // 路径 1：music.concern.RelationList / GetFollowSingerList
        val paramVariants: List<Pair<String, (Int) -> JsonObject>> = buildList {
            if (euin.isNotEmpty()) {
                add("H_euin" to { offset ->
                    buildJsonObject {
                        put("From", offset)
                        put("Size", 50)
                        put("HostUin", euin)
                    }
                })
            }
            add("H_uin" to { offset ->
                buildJsonObject {
                    put("From", offset)
                    put("Size", 50)
                    put("HostUin", wCred.uin)
                }
            })
            add("self" to { offset ->
                buildJsonObject {
                    put("From", offset)
                    put("Size", 50)
                }
            })
            if (euin.isNotEmpty()) {
                add("euin" to { offset ->
                    buildJsonObject {
                        put("From", offset)
                        put("Size", 50)
                        put("euin", euin)
                    }
                })
                add("Start" to { offset ->
                    buildJsonObject {
                        put("Start", offset)
                        put("Num", 50)
                        put("HostUin", euin)
                    }
                })
            }
        }

        val comms = listOf(
            "wk" to webkitComm(wCred),
            "web" to webComm(wCred),
            "and" to androidWriteComm(wCred),
        )
        for ((pName, makeParam) in paramVariants) {
            for ((cName, comm) in comms) {
                val collected = ArrayList<ArtistRef>()
                val seen = HashSet<String>()
                var offset = 0
                var attemptNote = ""
                while (offset < 300) {
                    var totalHint = -1
                    var hasMoreHint = false
                    val page = runCatching {
                        val payload = buildJsonObject {
                            put("comm", comm)
                            putJsonObject("req_0") {
                                put("module", "music.concern.RelationList")
                                put("method", "GetFollowSingerList")
                                put("param", makeParam(offset))
                            }
                        }.toString()
                        val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
                        val req0 = body.obj()?.obj("req_0")
                        val code = req0?.int("code") ?: (body.obj()?.int("code") ?: -99)
                        val dataObj = req0?.obj("data") ?: req0
                        if (offset == 0) {
                            val keys = dataObj?.keys?.take(5)?.joinToString(",") ?: "null"
                            attemptNote = "$pName/$cName:c$code($keys)"
                        }
                        if (req0 != null && code == 0 && dataObj != null) {
                            totalHint = dataObj.int("Total")
                                ?: dataObj.int("total")
                                ?: dataObj.int("TotalNum")
                                ?: dataObj.int("total_num")
                                ?: -1
                            hasMoreHint = (dataObj.int("HasMore") ?: dataObj.int("hasmore") ?: dataObj.int("has_more") ?: 0) != 0
                            parseFollowedArtistsJson(dataObj)
                        } else {
                            emptyList()
                        }
                    }.getOrElse { e ->
                        if (offset == 0) attemptNote = "$pName/$cName:ex(${e.javaClass.simpleName})"
                        emptyList()
                    }
                    if (page.isEmpty()) break
                    var added = 0
                    for (artist in page) {
                        val key = artist.mid?.takeIf { it.isNotBlank() } ?: continue
                        if (seen.add(key)) {
                            collected.add(artist)
                            added++
                        }
                    }
                    offset += page.size
                    val moreExpected = hasMoreHint || (totalHint > 0 && collected.size < totalHint)
                    if (added == 0 || (!moreExpected && page.size < 50)) break
                }
                if (attemptNote.isNotEmpty() && trace.size < 6) trace.add(attemptNote)
                if (collected.isNotEmpty()) {
                    // 同时补拉 GetFollowUserList 中带歌手 MID 的认证音乐人（避免 QQ 音乐把部分音乐人归在关注用户里导致缺人）
                    val extraMusicians = runCatching {
                        val payload = buildJsonObject {
                            put("comm", comm)
                            putJsonObject("req_0") {
                                put("module", "music.concern.RelationList")
                                put("method", "GetFollowUserList")
                                put("param", makeParam(0))
                            }
                        }.toString()
                        val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
                        val req0 = body.obj()?.obj("req_0")
                        if (req0 != null && req0.int("code") == 0) {
                            parseFollowedArtistsJson(req0.obj("data") ?: req0)
                        } else {
                            emptyList()
                        }
                    }.getOrDefault(emptyList())
                    for (m in extraMusicians) {
                        val key = m.mid?.takeIf { it.isNotBlank() } ?: continue
                        if (seen.add(key)) collected.add(m)
                    }
                    lastArtistSyncTrace = "ok:${collected.size}($pName/$cName)"
                    return collected
                }
            }
        }

        // 路径 2：fcg_order_singer_getlist.fcg（兼容 hostUin=uin 与 hostUin=0，perpage=50）
        val gtk = computeGTk(wCred).toString()
        for (hostUin in listOf(wCred.uin, "0")) {
            val viaOrder = runCatching {
                val body = http.getJson(
                    "${QQMusicApi.API}/rsc/fcgi-bin/fcg_order_singer_getlist.fcg",
                    listOf(
                        "utf8" to "1",
                        "page" to "1",
                        "perpage" to "50",
                        "uin" to wCred.uin,
                        "loginUin" to wCred.uin,
                        "hostUin" to hostUin,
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
                val root = body.obj() ?: return@runCatching emptyList()
                val code = root.int("code") ?: -99
                if (hostUin == wCred.uin) {
                    val keys = (root.obj("data") ?: root).keys.take(4).joinToString(",")
                    trace.add("ord:c$code($keys)")
                }
                if (code == 1000) throw QQMusicException.NotLoggedIn()
                parseFollowedArtistsJson(root)
            }.getOrElse { e ->
                if (hostUin == wCred.uin) trace.add("ord:ex(${e.javaClass.simpleName})")
                emptyList()
            }
            if (viaOrder.isNotEmpty()) {
                lastArtistSyncTrace = "ok:${viaOrder.size}(ord)"
                return viaOrder
            }
        }

        // 路径 3：fcg_get_profile_order_asset.fcg (reqtype=1, 4)
        for (reqtype in listOf("1", "4")) {
            val viaAsset = runCatching {
                val body = http.getJson(
                    "${QQMusicApi.API}/fav/fcgi-bin/fcg_get_profile_order_asset.fcg",
                    listOf(
                        "ct" to "20",
                        "cid" to "205360956",
                        "userid" to wCred.uin,
                        "hostuin" to wCred.uin,
                        "loginUin" to wCred.uin,
                        "reqtype" to reqtype,
                        "sin" to "0",
                        "ein" to "49",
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
                val root = body.obj() ?: return@runCatching emptyList()
                val code = root.int("code") ?: -99
                val keys = (root.obj("data") ?: root).keys.take(4).joinToString(",")
                trace.add("ast$reqtype:c$code($keys)")
                parseFollowedArtistsJson(root)
            }.getOrElse { e ->
                trace.add("ast$reqtype:ex(${e.javaClass.simpleName})")
                emptyList()
            }
            if (viaAsset.isNotEmpty()) {
                lastArtistSyncTrace = "ok:${viaAsset.size}(ast$reqtype)"
                return viaAsset
            }
        }

        lastArtistSyncTrace = trace.joinToString(" | ")
        return emptyList()
    }

    internal fun parseFollowedArtistsJson(root: JsonObject): List<ArtistRef> {
        val data = root.obj("data")
        val knownArrayKeys = listOf(
            "List", "list", "SingerList", "singer_list", "singerlist",
            "v_list", "vec_singer", "FollowList", "follow_list", "Items", "items",
        )
        var rawList: JsonArray? = null
        for (k in knownArrayKeys) {
            rawList = root.arr(k) ?: data?.arr(k)
            if (rawList != null && rawList.isNotEmpty()) break
        }
        if (rawList == null || rawList.isEmpty()) {
            // 兜底：在 root / data 下自动发现第一个包含歌手对象的 JsonArray
            rawList = findFirstArtistArray(data ?: root)
        }
        val seen = HashSet<String>()
        return rawList?.objects().orEmpty().mapNotNull { row ->
            parseArtistRow(row, seen)
        }
    }

    private fun findFirstArtistArray(obj: JsonObject): JsonArray? {
        for ((_, v) in obj) {
            if (v is JsonArray && v.isNotEmpty()) {
                val first = v.objects().firstOrNull()
                if (first != null && extractArtistMid(first) != null) return v
            }
        }
        for ((_, v) in obj) {
            if (v is JsonObject) {
                val nested = findFirstArtistArray(v)
                if (nested != null) return nested
            }
        }
        return null
    }

    private fun extractArtistMid(row: JsonObject): String? {
        val directKeys = listOf("MID", "Mid", "mid", "SingerMid", "SingerMID", "singer_mid", "singerMID", "singerMid")
        for (k in directKeys) {
            row.str(k)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        // 大小写无关兜底
        for ((k, _) in row) {
            val lk = k.lowercase()
            if (lk == "mid" || lk == "singermid" || lk == "singer_mid") {
                row.str(k)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        // 兼容嵌套 Singer / BasicInfo / Info 对象
        for (nestKey in listOf("Singer", "singer", "BasicInfo", "basic_info", "Info", "info")) {
            row.obj(nestKey)?.let { nested ->
                extractArtistMid(nested)?.let { return it }
            }
        }
        return null
    }

    private fun parseArtistRow(row: JsonObject, seen: HashSet<String>): ArtistRef? {
        val target = listOf("Singer", "singer", "BasicInfo", "basic_info", "Info", "info")
            .firstNotNullOfOrNull { k -> row.obj(k)?.takeIf { extractArtistMid(it) != null } }
            ?: row
        val singerMid = extractArtistMid(target) ?: return null
        if (!seen.add(singerMid)) return null
        val name = (
            target.str("Name") ?: target.str("name") ?: target.str("SingerName")
                ?: target.str("singer_name") ?: target.str("singerName")
                ?: target.str("Nick") ?: target.str("nick")
                ?: row.str("Name") ?: row.str("name") ?: row.str("Nick")
            ).orEmpty().ifBlank { singerMid }
        val pic = (
            target.str("Pic") ?: target.str("pic") ?: target.str("Avatar") ?: target.str("avatar")
                ?: target.str("HeadPic") ?: target.str("headpic")
                ?: target.str("singer_pic") ?: target.str("singerPic")
                ?: row.str("Pic") ?: row.str("Avatar")
            )?.takeIf { it.isNotBlank() }
            ?: artistArtwork(singerMid)
        val id = target.long("ID") ?: target.long("Id") ?: target.long("id")
            ?: target.long("SingerID") ?: target.long("SingerId")
            ?: target.long("singer_id") ?: target.long("singerID")
            ?: row.long("ID") ?: row.long("Id") ?: row.long("id") ?: 0L
        return ArtistRef(
            id = id,
            mid = singerMid,
            name = name,
            artwork = pic,
        )
    }

    suspend fun setArtistFollowed(http: QQHttp, mid: String, followed: Boolean, cred: QQCredential) {
        val wCred = buildWriteCred(cred)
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

    /** 真实收藏/关注专辑：AlbumFavRead/GetAlbumFavInfo_v2 (webkitComm + webComm + 分页) -> fcg_get_profile_order_asset(reqtype=2)。 */
    suspend fun fetchFollowedAlbums(http: QQHttp, cred: QQCredential): List<Album> {
        val wCred = buildWriteCred(cred)
        val euin = resolveEncryptUin(http, wCred)
        if (euin.isNotEmpty()) {
            for (comm in listOf(webkitComm(wCred), webComm(wCred), androidWriteComm(wCred))) {
                val collected = ArrayList<Album>()
                val seen = HashSet<String>()
                var offset = 0
                while (offset < 300) {
                    val page = runCatching {
                        val payload = buildJsonObject {
                            put("comm", comm)
                            putJsonObject("req_0") {
                                put("module", "music.musicasset.AlbumFavRead")
                                put("method", "GetAlbumFavInfo_v2")
                                putJsonObject("param") {
                                    put("euin", euin)
                                    put("offset", offset)
                                    put("size", 100)
                                }
                            }
                        }.toString()
                        val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
                        val req0 = body.obj()?.obj("req_0")
                        if (req0?.int("code") == 0) {
                            val data = req0.obj("data")
                            val items = parseModernFollowedAlbums(data)
                            val hasMore = (data?.int("hasmore") ?: 0) != 0
                            items to hasMore
                        } else {
                            emptyList<Album>() to false
                        }
                    }.getOrDefault(emptyList<Album>() to false)
                    val (items, hasMore) = page
                    if (items.isEmpty()) break
                    for (a in items) {
                        if (seen.add(a.mid)) collected.add(a)
                    }
                    if (!hasMore || items.size < 100) break
                    offset += items.size
                }
                if (collected.isNotEmpty()) return collected
            }
        }

        // 回退：fcg_get_profile_order_asset.fcg (reqtype=2)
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
        val code = body.obj()?.int("code") ?: 0
        if (code == 1000) throw QQMusicException.NotLoggedIn()
        val data = body.obj()?.obj("data")
        val arr = data?.arr("albumlist") ?: data?.arr("list")
        return arr?.objects().orEmpty().mapNotNull { row ->
            val albumMid = (row.str("albummid") ?: row.str("albumMID") ?: row.str("mid"))
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Album(
                id = row.long("albumid") ?: row.long("albumID") ?: row.long("id") ?: 0L,
                mid = albumMid,
                title = (row.str("albumname") ?: row.str("albumName") ?: row.str("name")).orEmpty(),
                artist = (row.str("singername") ?: row.str("singerName")).orEmpty(),
                artwork = albumArtwork(albumMid),
                publishDate = row.str("pubtime"),
            )
        }
    }

    /** 真实收藏歌单：PlaylistFavRead/GetPlaylistFavInfo_v2 (webkitComm + euin) -> fcg_get_profile_order_asset(reqtype=3, data.cdlist[])。 */
    suspend fun fetchCollectedPlaylists(http: QQHttp, cred: QQCredential): List<Playlist> {
        val wCred = buildWriteCred(cred)
        val euin = resolveEncryptUin(http, wCred)
        if (euin.isNotEmpty()) {
            for (comm in listOf(webkitComm(wCred), webComm(wCred), androidWriteComm(wCred))) {
                val collected = ArrayList<Playlist>()
                val seen = HashSet<Long>()
                var offset = 0
                while (offset < 400) {
                    val page = runCatching {
                        val payload = buildJsonObject {
                            put("comm", comm)
                            putJsonObject("req_0") {
                                put("module", "music.musicasset.PlaylistFavRead")
                                put("method", "GetPlaylistFavInfo_v2")
                                putJsonObject("param") {
                                    put("uin", euin)
                                    put("offset", offset)
                                    put("size", 100)
                                }
                            }
                        }.toString()
                        val body = http.postJson(QQMusicApi.MUSICU, payload, wCred)
                        val req0 = body.obj()?.obj("req_0")
                        if (req0?.int("code") == 0) {
                            val data = req0.obj("data")
                            val items = parseCollectedPlaylistsJson(data)
                            val hasMore = (data?.int("hasmore") ?: 0) != 0
                            items to hasMore
                        } else {
                            emptyList<Playlist>() to false
                        }
                    }.getOrDefault(emptyList<Playlist>() to false)
                    val (items, hasMore) = page
                    if (items.isEmpty()) break
                    for (pl in items) {
                        if (seen.add(pl.id)) collected.add(pl)
                    }
                    if (!hasMore || items.size < 100) break
                    offset += items.size
                }
                if (collected.isNotEmpty()) return collected
            }
        }

        // 回退：fcg_get_profile_order_asset.fcg (reqtype=3 -> 真实字段是 data.cdlist[]，兼容 disslist[])
        val gtk = computeGTk(wCred).toString()
        val result = ArrayList<Playlist>()
        val seen = HashSet<Long>()
        for (reqtype in listOf("3", "2")) {
            val body = runCatching {
                http.getJson(
                    "${QQMusicApi.API}/fav/fcgi-bin/fcg_get_profile_order_asset.fcg",
                    listOf(
                        "ct" to "20",
                        "cid" to "205360956",
                        "userid" to wCred.uin,
                        "hostuin" to wCred.uin,
                        "loginUin" to wCred.uin,
                        "reqtype" to reqtype,
                        "sin" to "0",
                        "ein" to "200",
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
            }.getOrNull() ?: continue
            val root = body.obj() ?: continue
            if (root.int("code") == 1000) throw QQMusicException.NotLoggedIn()
            val items = parseCollectedPlaylistsJson(root.obj("data") ?: root)
            for (pl in items) {
                if (seen.add(pl.id)) result.add(pl)
            }
            if (result.isNotEmpty()) break
        }
        return result
    }

    internal fun parseCollectedPlaylistsJson(data: JsonObject?): List<Playlist> {
        val raw = data?.arr("v_list") ?: data?.arr("cdlist") ?: data?.arr("disslist") ?: return emptyList()
        val seen = HashSet<Long>()
        return raw.objects().mapNotNull { row ->
            val id = row.long("tid") ?: row.long("dissid") ?: row.long("disstid") ?: row.long("dirId") ?: 0L
            if (id <= 0L || !seen.add(id)) return@mapNotNull null
            val title = (
                row.str("name") ?: row.str("dissname") ?: row.str("dirName") ?: row.str("diss_name")
                ).orEmpty().ifBlank { return@mapNotNull null }
            val rawCover = row.str("logo") ?: row.str("bigpicUrl") ?: row.str("picurl") ?: row.str("diss_cover")
            val cover = rawCover?.takeIf { it.isNotBlank() }?.let {
                if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it
            }
            val creator = (row.str("nickname") ?: row.str("nick") ?: row.str("creator")).orEmpty()
            val count = row.int("songnum") ?: row.int("songNum") ?: row.int("song_cnt") ?: 0
            val playCount = row.long("listennum") ?: row.long("listen_num") ?: 0L
            Playlist(
                id = id,
                title = title,
                creator = creator,
                artwork = cover,
                trackCount = count,
                isFavorites = false,
                isSubscribed = true,
                dirid = row.long("dirid") ?: row.long("dirId") ?: 0L,
                playCount = playCount,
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
}
