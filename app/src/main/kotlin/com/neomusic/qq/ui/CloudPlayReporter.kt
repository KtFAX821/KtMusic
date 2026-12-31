package com.neomusic.qq.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.IPv4FirstDns
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class CloudPlaySyncStatus(
    val enabled: Boolean = true,
    val syncedCount: Int = 0,
    val lastSongTitle: String? = null,
    val lastSyncTimeText: String? = null,
    val lastError: String? = null,
)

data class CloudRecentEntry(
    val songId: Long,
    val songMid: String,
    val title: String,
    val listenCnt: Int,
    val lastTimeSec: Long,
)

data class CloudRecentTrack(
    val song: Song,
    val listenCnt: Int,
    val lastTimeSec: Long,
)

/**
 * QQ 音乐云端播放记录上报与读取器：
 * - 上行：对接 QQ 音乐 PC 私有通道 `music.musicasset.PlayRecentlyWrite.ReportPlayRecentlyInfo`
 *   （网关 `https://u6.y.qq.com/cgi-bin/musicu.fcg`，故障时自动切换 `u.y.qq.com`）。
 *   仅在单曲真实播放满 15 秒时低频上报 1 次，附带持久化 32 位设备 GUID。
 * - 下行：提供 `fetchCloudRecentTracks()` / `fetchCloudRecentPlays()` 对接
 *   `PlayRecentlyRead.GetPlayRecentlyInfo`，供「验证云端最近播放」与「云端最近播放增量同步到本地」使用。
 */
object CloudPlayReporter {
    internal const val DEFAULT_ENDPOINT = "https://u6.y.qq.com/cgi-bin/musicu.fcg"
    internal const val WRITE_MODULE = "music.musicasset.PlayRecentlyWrite"
    internal const val WRITE_METHOD = "ReportPlayRecentlyInfo"
    internal const val READ_MODULE = "music.musicasset.PlayRecentlyRead"
    internal const val READ_METHOD = "GetPlayRecentlyInfo"
    private const val PREF_NAME = "ktmusic_cloud_play_sync"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_GUID = "pc_guid_32"
    private const val KEY_SYNCED_COUNT = "synced_count"
    private const val KEY_LAST_TITLE = "last_title"
    private const val KEY_LAST_TIME = "last_time"
    private const val DEDUP_WINDOW_MS = 10_000L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val formMediaType = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private val recentReportMs = ConcurrentHashMap<Long, Long>()

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KtMusic-CloudSync").apply { isDaemon = true }
    }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(IPv4FirstDns())
            .proxy(Proxy.NO_PROXY)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(4, 25, TimeUnit.SECONDS))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var deviceGuid: String = generateGuid32()

    val statusState: MutableState<CloudPlaySyncStatus> = mutableStateOf(CloudPlaySyncStatus())

    @JvmStatic
    fun init(context: Context?) {
        if (context == null) return
        runCatching {
            val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs = sp
            val savedGuid = sp.getString(KEY_GUID, null)?.takeIf { it.length == 32 }
            if (savedGuid != null) {
                deviceGuid = savedGuid
            } else {
                val g = generateGuid32()
                deviceGuid = g
                sp.edit().putString(KEY_GUID, g).apply()
            }
            val loaded = CloudPlaySyncStatus(
                enabled = sp.getBoolean(KEY_ENABLED, true),
                syncedCount = sp.getInt(KEY_SYNCED_COUNT, 0),
                lastSongTitle = sp.getString(KEY_LAST_TITLE, null),
                lastSyncTimeText = sp.getString(KEY_LAST_TIME, null),
                lastError = null,
            )
            updateStatus(loaded)
        }
    }

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
        val cur = statusState.value
        updateStatus(cur.copy(enabled = enabled, lastError = if (enabled) cur.lastError else null))
    }

    @JvmStatic
    fun reportAsync(song: Song?, cred: QQCredential?) {
        if (song == null || cred == null || !cred.isValid) return
        if (!statusState.value.enabled) return
        if (song.id <= 0L) return
        val mid = song.mid
        if (mid.startsWith("local:") || mid.startsWith("content:") || mid.startsWith("/")) return

        val nowMs = System.currentTimeMillis()
        val prevMs = recentReportMs[song.id]
        if (prevMs != null && nowMs - prevMs < DEDUP_WINDOW_MS) return
        recentReportMs[song.id] = nowMs

        val nowSec = nowMs / 1_000L
        worker.execute {
            val res = reportSync(
                songId = song.id,
                songTitle = song.title,
                cred = cred,
                nowSec = nowSec,
            )
            res.onSuccess {
                val timeStr = formatTime(nowMs)
                val cur = statusState.value
                val nextCount = cur.syncedCount + 1
                prefs?.edit()
                    ?.putInt(KEY_SYNCED_COUNT, nextCount)
                    ?.putString(KEY_LAST_TITLE, song.title)
                    ?.putString(KEY_LAST_TIME, timeStr)
                    ?.apply()
                updateStatus(
                    cur.copy(
                        syncedCount = nextCount,
                        lastSongTitle = song.title,
                        lastSyncTimeText = timeStr,
                        lastError = null,
                    ),
                )
                TrackResolveResilience.logDiag("云端同步", "已上报: ${song.title} (id=${song.id})")
            }.onFailure { err ->
                val msg = err.message ?: err.javaClass.simpleName
                updateStatus(statusState.value.copy(lastError = msg))
                TrackResolveResilience.logDiag("云端同步失败", "${song.title} | $msg")
            }
        }
    }

    internal fun reportSync(
        songId: Long,
        songTitle: String,
        cred: QQCredential,
        nowSec: Long = System.currentTimeMillis() / 1_000L,
        endpoint: String = DEFAULT_ENDPOINT,
        client: OkHttpClient = defaultClient,
    ): Result<Unit> = runCatching {
        require(songId > 0L) { "无效歌曲 ID" }
        require(cred.isValid) { "未登录 QQ 音乐" }

        val bodyJson = buildReportBodyJson(
            songId = songId,
            nowSec = nowSec,
            cred = cred,
            guid = deviceGuid,
        )
        val req = buildPcPrivateRequest(endpoint, bodyJson, cred)
        TrackResolveResilience.executeWithFailover(
            client = client,
            initialRequest = req,
            maxAttempts = 2,
            backoffMs = longArrayOf(300L),
        ).use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}")
            }
            val text = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(text).jsonObject
            val outerCode = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (outerCode != 0) error("网关返回 code=$outerCode")
            val key = "$WRITE_MODULE.$WRITE_METHOD"
            val sub = root[key]?.jsonObject ?: error("缺少业务节点 $key")
            val subCode = sub["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (subCode in SessionTokenRefresher.REJECTION_CODES) {
                SessionTokenRefresher.requestReactiveRefresh("cloud_write_$subCode")
            }
            if (subCode != 0) error("上报返回 code=$subCode")
            val ret = sub["data"]?.jsonObject?.get("ret")?.jsonPrimitive?.intOrNull ?: -1
            if (ret != 0) error("云端写入拒绝 ret=$ret")
        }
    }

    /**
     * 拉取 QQ 音乐官方云端「最近播放」完整曲目列表（含歌手、专辑封面、时长、media_mid），
     * 供增量同步到本地「最近播放」以及云端验证使用。
     */
    @JvmStatic
    fun fetchCloudRecentTracks(
        cred: QQCredential?,
        limit: Int = 30,
        endpoint: String = DEFAULT_ENDPOINT,
        client: OkHttpClient = defaultClient,
    ): Result<List<CloudRecentTrack>> = runCatching {
        if (cred == null || !cred.isValid) error("请先登录 QQ 音乐账号")
        val reqKey = "$READ_MODULE.$READ_METHOD"
        val bodyJson = buildJsonObject {
            put("comm", buildPcComm(cred, deviceGuid))
            put(
                reqKey,
                buildJsonObject {
                    put("module", READ_MODULE)
                    put("method", READ_METHOD)
                    put(
                        "param",
                        buildJsonObject {
                            put("requestCnt", limit.coerceIn(1, 50))
                            put("type", 2)
                            put("updateTime", 0)
                        },
                    )
                },
            )
        }.toString()

        val req = buildPcPrivateRequest(endpoint, bodyJson, cred)
        TrackResolveResilience.executeWithFailover(
            client = client,
            initialRequest = req,
            maxAttempts = 2,
            backoffMs = longArrayOf(300L),
        ).use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val text = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(text).jsonObject
            val outerCode = root["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (outerCode != 0) error("网关返回 code=$outerCode")
            val sub = root[reqKey]?.jsonObject ?: error("缺少业务节点 $reqKey")
            val subCode = sub["code"]?.jsonPrimitive?.intOrNull ?: -1
            if (subCode in SessionTokenRefresher.REJECTION_CODES) {
                SessionTokenRefresher.requestReactiveRefresh("cloud_read_$subCode")
            }
            if (subCode != 0) error("查询返回 code=$subCode")
            val dataObj = sub["data"]?.jsonObject ?: error("缺少 data")
            val innerCode = dataObj["code"]?.jsonPrimitive?.intOrNull
            if (innerCode != null && innerCode in SessionTokenRefresher.REJECTION_CODES) {
                SessionTokenRefresher.requestReactiveRefresh("cloud_read_inner_$innerCode")
            }
            if (innerCode != null && innerCode != 0) error("查询业务错误 code=$innerCode")
            val songList = (dataObj["data"] as? JsonObject)?.get("songList") as? JsonArray
                ?: dataObj["songList"] as? JsonArray
                ?: return@runCatching emptyList()

            val out = ArrayList<CloudRecentTrack>(songList.size)
            for (el in songList) {
                val item = el as? JsonObject ?: continue
                val track = item["track"] as? JsonObject ?: continue
                val id = track["id"]?.jsonPrimitive?.longOrNull ?: 0L
                val mid = track["mid"]?.jsonPrimitive?.content.orEmpty().trim()
                val title = track["name"]?.jsonPrimitive?.content.orEmpty().trim()
                if (title.isEmpty()) continue
                val subtitle = track["subtitle"]?.jsonPrimitive?.content.orEmpty().trim()
                val intervalSec = track["interval"]?.jsonPrimitive?.longOrNull ?: 0L
                val fileObj = track["file"] as? JsonObject
                val mediaMid = fileObj?.get("media_mid")?.jsonPrimitive?.content.orEmpty().trim().ifBlank { mid }
                val albumObj = track["album"] as? JsonObject
                val albumId = albumObj?.get("id")?.jsonPrimitive?.longOrNull ?: 0L
                val albumMid = albumObj?.get("mid")?.jsonPrimitive?.content.orEmpty().trim()
                val albumName = albumObj?.get("name")?.jsonPrimitive?.content.orEmpty().trim()
                val singerArr = track["singer"] as? JsonArray
                val artists = ArrayList<ArtistRef>()
                if (singerArr != null) {
                    for (sEl in singerArr) {
                        val sObj = sEl as? JsonObject ?: continue
                        val sName = sObj["name"]?.jsonPrimitive?.content.orEmpty().trim()
                        if (sName.isNotEmpty()) {
                            artists.add(
                                ArtistRef(
                                    id = sObj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                                    mid = sObj["mid"]?.jsonPrimitive?.content.orEmpty().trim(),
                                    name = sName,
                                ),
                            )
                        }
                    }
                }
                val cnt = item["listenCnt"]?.jsonPrimitive?.intOrNull ?: 1
                val lastSec = item["lastTime"]?.jsonPrimitive?.longOrNull ?: 0L
                val song = Song(
                    id = id,
                    mid = mid,
                    title = title,
                    subtitle = subtitle,
                    artists = artists,
                    albumId = albumId,
                    albumMid = albumMid.ifBlank { null },
                    albumName = albumName,
                    durationMs = intervalSec * 1_000L,
                    mediaMid = mediaMid.ifBlank { null },
                    unavailable = false,
                )
                out.add(CloudRecentTrack(song = song, listenCnt = cnt, lastTimeSec = lastSec))
            }
            out
        }
    }

    /**
     * 拉取 QQ 音乐官方云端「最近播放」前 N 条摘要记录，供用户一键验证上报是否生效。
     */
    @JvmStatic
    fun fetchCloudRecentPlays(
        cred: QQCredential?,
        limit: Int = 10,
        endpoint: String = DEFAULT_ENDPOINT,
        client: OkHttpClient = defaultClient,
    ): Result<List<CloudRecentEntry>> {
        return fetchCloudRecentTracks(cred, limit, endpoint, client).map { tracks ->
            tracks.map { t ->
                CloudRecentEntry(
                    songId = t.song.id,
                    songMid = t.song.mid,
                    title = t.song.title,
                    listenCnt = t.listenCnt,
                    lastTimeSec = t.lastTimeSec,
                )
            }
        }
    }

    internal fun buildReportBodyJson(
        songId: Long,
        nowSec: Long,
        cred: QQCredential,
        guid: String = deviceGuid,
    ): String {
        val reqKey = "$WRITE_MODULE.$WRITE_METHOD"
        return buildJsonObject {
            put("comm", buildPcComm(cred, guid))
            put(
                reqKey,
                buildJsonObject {
                    put("module", WRITE_MODULE)
                    put("method", WRITE_METHOD)
                    put(
                        "param",
                        buildJsonObject {
                            put(
                                "data",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("id", songId.toString())
                                            put("lastTime", nowSec)
                                            put("listenCnt", 1)
                                            put("type", 2)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }.toString()
    }

    internal fun buildPcComm(cred: QQCredential, guid: String): JsonObject {
        val loginType = detectLoginType(cred.cookie)
        return buildJsonObject {
            put("ct", "19")
            put("cv", "2276")
            put("_channelid", "20")
            put("_os_version", "6.2.9200-2")
            put("patch", "118")
            put("tmeAppID", "qqmusic")
            put("guid", guid)
            put("uin", cred.uin)
            put("authst", cred.musicKey)
            put("tmeLoginType", loginType)
        }
    }

    internal fun detectLoginType(cookie: String): Int {
        val pairs = QQCredential.pairsForDebug(cookie)
        val explicit = (pairs["tmeLoginType"] ?: pairs["login_type"])?.toIntOrNull()
        if (explicit == 1 || explicit == 2) return explicit
        if (!pairs["wxuin"].isNullOrBlank() && pairs["uin"].isNullOrBlank()) return 1
        return 2
    }

    internal fun buildNormalizedCookie(cred: QQCredential): String {
        val loginType = detectLoginType(cred.cookie)
        val raw = cred.cookie.trim().trimEnd(';')
        val sb = StringBuilder(raw)
        fun ensure(name: String, value: String) {
            if (value.isEmpty()) return
            if (!raw.contains("$name=")) {
                if (sb.isNotEmpty()) sb.append("; ")
                sb.append(name).append('=').append(value)
            }
        }
        ensure("uin", cred.uin)
        ensure("qqmusic_uin", cred.uin)
        ensure("qqmusic_key", cred.musicKey)
        ensure("qm_keyst", cred.musicKey)
        ensure("tmeLoginType", loginType.toString())
        return sb.toString()
    }

    private fun buildPcPrivateRequest(endpoint: String, bodyJson: String, cred: QQCredential): Request {
        return Request.Builder()
            .url(endpoint)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Cookie", buildNormalizedCookie(cred))
            .post(bodyJson.toRequestBody(formMediaType))
            .build()
    }

    private fun generateGuid32(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02X".format(it) }
    }

    private fun formatTime(ms: Long): String {
        return runCatching {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
        }.getOrDefault("")
    }

    private fun updateStatus(next: CloudPlaySyncStatus) {
        val h = mainHandler
        if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
            h.post { statusState.value = next }
        } else {
            statusState.value = next
        }
    }

    internal fun resetForTest() {
        recentReportMs.clear()
        deviceGuid = "0123456789ABCDEF0123456789ABCDEF"
        statusState.value = CloudPlaySyncStatus()
    }
}
