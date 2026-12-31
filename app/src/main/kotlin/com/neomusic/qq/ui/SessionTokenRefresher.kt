package com.neomusic.qq.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.neomusic.qq.data.qq.IPv4FirstDns
import com.neomusic.qq.data.qq.QQCredential
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.lang.ref.WeakReference
import java.net.Proxy
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 持久化保存的 QQ 音乐长效续期凭证（移植自 Amamiya23/Lilt 的纯 HTTP 会话保活方案）：
 * - 在 QQ 扫码 / 一键登录（`QQConnectLogin.LoginServer.QQLogin`）时完整捕获
 *   `refresh_key`、`refresh_token`、`openid`、`access_token`、`unionid`、`musickeyCreateTime`、`keyExpiresIn`。
 * - 搭配固定的虚拟设备指纹（`aid`、`OpenUDID`、`qimei36`），避免每次刷新更换设备特征触发风控。
 */
data class SessionTokenRecord(
    val musicId: String,
    val musicKey: String,
    val refreshKey: String,
    val refreshToken: String,
    val openId: String,
    val accessToken: String,
    val unionId: String = "",
    val encryptUin: String = "",
    val loginType: Int = 2,
    val createdAtSec: Long = 0L,
    val expiresInSec: Long = 0L,
    val expiredAtSec: Long = 0L,
    val lastRefreshWallMs: Long = 0L,
) {
    val hasRefreshMaterial: Boolean
        get() = musicId.isNotBlank() && (refreshKey.isNotBlank() || refreshToken.isNotBlank())
}

data class SessionDeviceProfile(
    val aid: String,
    val openUdid: String,
    val qimei36: String,
)

data class SessionRefreshStatus(
    val hasLongLivedToken: Boolean = false,
    val lastRefreshTimeText: String? = null,
    val refreshCount: Int = 0,
    val sessionExpired: Boolean = false,
    val lastError: String? = null,
)

sealed class SessionRefreshOutcome {
    data class Refreshed(val record: SessionTokenRecord, val updatedCredential: QQCredential) : SessionRefreshOutcome()
    data class Skipped(val reason: String) : SessionRefreshOutcome()
    data class Rejected(val code: Int, val message: String) : SessionRefreshOutcome()
    data class TransientError(val message: String) : SessionRefreshOutcome()
}

/**
 * 移植自 Amamiya23/Lilt 的 QQ 音乐纯 HTTP 长效会话自动续期器：
 * 1. 登录态捕获：Hook `QQQrProtocol.completeLoginFromRedirect` 返回的原始 JSON，保存 `refresh_key`/`refresh_token`。
 * 2. 纯 HTTP 续期：通过 `music.login.LoginServer.Login`（`loginMode = 2`）静默换发新 `musickey` 与 `refresh_key`，
 *    不依赖脆弱的隐藏 WebView；支持 `u.y.qq.com` <-> `u6.y.qq.com` 自动故障切换。
 * 3. Single-flight 串行锁：同一时间最多执行一次续期，避免并发双刷导致 `refresh_key` 轮换冲突失效。
 * 4. 容错保护：瞬时网络或服务端异常绝不清空本地已保存凭据；仅在服务端明确返回 1000/104400/104401 时标记需重新登录。
 */
object SessionTokenRefresher {
    internal const val DEFAULT_ENDPOINT = "https://u.y.qq.com/cgi-bin/musicu.fcg"
    internal const val LOGIN_MODULE = "music.login.LoginServer"
    internal const val LOGIN_METHOD = "Login"
    internal val REJECTION_CODES = setOf(1000, 104400, 104401)

    internal const val PROACTIVE_REFRESH_INTERVAL_MS = 6L * 3600L * 1000L
    internal const val PROACTIVE_EXPIRY_LEAD_SEC = 12L * 3600L
    internal const val FAILURE_COOLDOWN_MS = 60_000L

    private const val PREF_NAME = "ktmusic_session_tokens"
    private const val KEY_MUSIC_ID = "music_id"
    private const val KEY_MUSIC_KEY = "music_key"
    private const val KEY_REFRESH_KEY = "refresh_key"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_OPEN_ID = "open_id"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_UNION_ID = "union_id"
    private const val KEY_ENCRYPT_UIN = "encrypt_uin"
    private const val KEY_LOGIN_TYPE = "login_type"
    private const val KEY_CREATED_AT_SEC = "created_at_sec"
    private const val KEY_EXPIRES_IN_SEC = "expires_in_sec"
    private const val KEY_EXPIRED_AT_SEC = "expired_at_sec"
    private const val KEY_LAST_REFRESH_MS = "last_refresh_ms"
    private const val KEY_REFRESH_COUNT = "refresh_count"
    private const val KEY_LAST_REFRESH_TEXT = "last_refresh_text"
    private const val KEY_DEV_AID = "dev_aid"
    private const val KEY_DEV_OPENUDID = "dev_openudid"
    private const val KEY_DEV_QIMEI36 = "dev_qimei36"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val refreshLock = Any()

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KtMusic-SessionRefresh").apply { isDaemon = true }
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
    private var vmRef: WeakReference<AppViewModel>? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedRecord: SessionTokenRecord? = null

    @Volatile
    private var deviceProfile: SessionDeviceProfile? = null

    @Volatile
    private var lastAttemptWallMs: Long = 0L

    val statusState: MutableState<SessionRefreshStatus> = mutableStateOf(SessionRefreshStatus())

    @JvmStatic
    fun attach(viewModel: AppViewModel?, app: Application?) {
        if (viewModel != null) {
            vmRef = WeakReference(viewModel)
        }
        if (app != null) {
            init(app.applicationContext)
            // 启动 3 秒后做一次温和的主动续期检查
            mainHandler?.postDelayed({
                triggerRefreshAsync(force = false, reason = "startup")
            }, 3_000L)
        }
    }

    @JvmStatic
    fun init(context: Context?) {
        if (context == null) return
        val ctx = context.applicationContext
        appContext = ctx
        runCatching {
            val sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs = sp
            deviceProfile = loadOrCreateDeviceProfile(sp)
            val pending = cachedRecord
            if (pending != null && pending.hasRefreshMaterial) {
                persistRecord(sp, pending)
            } else {
                cachedRecord = loadRecord(sp)
            }
            val rec = cachedRecord
            updateStatus(
                SessionRefreshStatus(
                    hasLongLivedToken = rec?.hasRefreshMaterial == true,
                    lastRefreshTimeText = sp.getString(KEY_LAST_REFRESH_TEXT, null),
                    refreshCount = sp.getInt(KEY_REFRESH_COUNT, 0),
                    sessionExpired = false,
                    lastError = null,
                ),
            )
        }
    }

    /**
     * Hook 点：供 `QQQrProtocol.completeLoginFromRedirect` 在收到 `QQConnectLogin.LoginServer.QQLogin`
     * 原始 JSON 响应时直接调用，完整捕获 `refresh_key`、`refresh_token`、`openid`、`access_token` 等长效票据。
     */
    @JvmStatic
    fun captureLoginResponseJson(rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        runCatching {
            val nowMs = System.currentTimeMillis()
            val parsed = parseLoginResponseToRecord(rawJson, nowMs) ?: return
            synchronized(refreshLock) {
                cachedRecord = parsed
                prefs?.let { persistRecord(it, parsed) }
            }
            val timeStr = formatTime(nowMs)
            prefs?.edit()?.putString(KEY_LAST_REFRESH_TEXT, timeStr)?.apply()
            updateStatus(
                statusState.value.copy(
                    hasLongLivedToken = parsed.hasRefreshMaterial,
                    lastRefreshTimeText = timeStr,
                    sessionExpired = false,
                    lastError = null,
                ),
            )
            TrackResolveResilience.logDiag(
                "长效会话",
                "已捕获登录续期票据 uin=${parsed.musicId} type=${parsed.loginType} hasRefreshKey=${parsed.refreshKey.isNotEmpty()}",
            )
        }
    }

    /**
     * Hook 点：供 `CredentialRefresher.onAppResumed(Activity)` 优先调用。
     * - 顺带触发一次云端「最近播放」增量同步检查（不计入听歌数据）。
     * - 若当前账号已拥有 `refresh_key`/`refresh_token`，则接管续期并返回 `true`（跳过传统隐藏 WebView）；
     * - 若尚无长效票据（旧版本 WebView 登录态），返回 `false` 保留原 WebView 兼容兜底。
     */
    @JvmStatic
    fun onAppResumed(activity: Activity?): Boolean {
        val ctx = activity?.applicationContext ?: appContext
        if (ctx != null && prefs == null) {
            init(ctx)
        }
        val vm = vmRef?.get()
        if (ctx != null && vm != null) {
            CloudRecentSync.triggerAutoSyncIfDue(ctx, vm)
        }
        val cred = vm?.credential ?: return false
        val rec = cachedRecord ?: prefs?.let(::loadRecord)?.also { cachedRecord = it }
        if (rec == null || !rec.hasRefreshMaterial || rec.musicId != cred.uin) {
            return false
        }
        if (shouldProactivelyRefresh(rec, System.currentTimeMillis())) {
            triggerRefreshAsync(force = false, reason = "resume")
        }
        return true
    }

    /**
     * 当任意业务接口返回 1000 / 104400 / 104401 登录失效码时，立即触发单飞纯 HTTP 续期。
     */
    @JvmStatic
    fun requestReactiveRefresh(reason: String = "api_rejected") {
        triggerRefreshAsync(force = true, reason = reason)
    }

    @JvmStatic
    fun triggerRefreshAsync(force: Boolean = false, reason: String = "manual") {
        val vm = vmRef?.get() ?: return
        val cred = vm.credential ?: return
        if (!cred.isValid) return
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastAttemptWallMs < FAILURE_COOLDOWN_MS) return

        worker.execute {
            val outcome = refreshIfEligible(
                currentCred = cred,
                force = force,
                nowMs = System.currentTimeMillis(),
            )
            when (outcome) {
                is SessionRefreshOutcome.Refreshed -> {
                    applyCredentialToViewModel(vm, outcome.updatedCredential)
                    val timeStr = formatTime(System.currentTimeMillis())
                    val nextCount = statusState.value.refreshCount + 1
                    prefs?.edit()
                        ?.putInt(KEY_REFRESH_COUNT, nextCount)
                        ?.putString(KEY_LAST_REFRESH_TEXT, timeStr)
                        ?.apply()
                    updateStatus(
                        SessionRefreshStatus(
                            hasLongLivedToken = outcome.record.hasRefreshMaterial,
                            lastRefreshTimeText = timeStr,
                            refreshCount = nextCount,
                            sessionExpired = false,
                            lastError = null,
                        ),
                    )
                    TrackResolveResilience.logDiag(
                        "长效会话",
                        "续期成功($reason) uin=${outcome.record.musicId} keyLen=${outcome.record.musicKey.length}",
                    )
                }
                is SessionRefreshOutcome.Rejected -> {
                    updateStatus(
                        statusState.value.copy(
                            sessionExpired = true,
                            lastError = outcome.message,
                        ),
                    )
                    TrackResolveResilience.logDiag("长效会话", "续期被拒($reason): ${outcome.message}")
                }
                is SessionRefreshOutcome.TransientError -> {
                    // 网络或服务端瞬时错误：绝不清空本地凭据
                    updateStatus(
                        statusState.value.copy(
                            lastError = outcome.message,
                        ),
                    )
                    TrackResolveResilience.logDiag("长效会话", "续期瞬时失败($reason，保留原凭据): ${outcome.message}")
                }
                is SessionRefreshOutcome.Skipped -> Unit
            }
        }
    }

    internal fun refreshIfEligible(
        currentCred: QQCredential,
        force: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        endpoint: String = DEFAULT_ENDPOINT,
        client: OkHttpClient = defaultClient,
    ): SessionRefreshOutcome {
        synchronized(refreshLock) {
            val rec = cachedRecord ?: prefs?.let(::loadRecord)?.also { cachedRecord = it }
                ?: return SessionRefreshOutcome.Skipped("无长效续期票据")
            if (!rec.hasRefreshMaterial) {
                return SessionRefreshOutcome.Skipped("缺少 refresh_key/refresh_token")
            }
            if (rec.musicId != currentCred.uin) {
                return SessionRefreshOutcome.Skipped("账号不匹配")
            }
            if (!force && !shouldProactivelyRefresh(rec, nowMs)) {
                return SessionRefreshOutcome.Skipped("尚未到达续期窗口")
            }
            if (!force && nowMs - lastAttemptWallMs < FAILURE_COOLDOWN_MS) {
                return SessionRefreshOutcome.Skipped("冷却期内")
            }
            lastAttemptWallMs = nowMs

            val dev = deviceProfile ?: generateDeviceProfile().also { deviceProfile = it }
            val outcome = executeRefreshHttp(
                record = rec,
                currentCred = currentCred,
                device = dev,
                nowMs = nowMs,
                endpoint = endpoint,
                client = client,
            )
            if (outcome is SessionRefreshOutcome.Refreshed) {
                cachedRecord = outcome.record
                prefs?.let { persistRecord(it, outcome.record) }
            }
            return outcome
        }
    }

    internal fun executeRefreshHttp(
        record: SessionTokenRecord,
        currentCred: QQCredential,
        device: SessionDeviceProfile,
        nowMs: Long = System.currentTimeMillis(),
        endpoint: String = DEFAULT_ENDPOINT,
        client: OkHttpClient = defaultClient,
    ): SessionRefreshOutcome {
        val bodyJson = buildRefreshRequestJson(record, device)
        val cookieHeader = buildRefreshCookieHeader(record)
        val req = Request.Builder()
            .url(endpoint)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10; MI 6) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36")
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")
            .header("Accept", "application/json, text/plain, */*")
            .header("Cookie", cookieHeader)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .build()

        return try {
            TrackResolveResilience.executeWithFailover(
                client = client,
                initialRequest = req,
                maxAttempts = 2,
                backoffMs = longArrayOf(350L),
            ).use { resp ->
                if (!resp.isSuccessful) {
                    return SessionRefreshOutcome.TransientError("HTTP ${resp.code}")
                }
                val text = resp.body?.string().orEmpty()
                parseRefreshResponse(text, record, currentCred, nowMs)
            }
        } catch (t: Throwable) {
            SessionRefreshOutcome.TransientError(t.message ?: t.javaClass.simpleName)
        }
    }

    internal fun buildRefreshRequestJson(
        record: SessionTokenRecord,
        device: SessionDeviceProfile,
    ): String {
        val loginType = resolveLoginType(record.loginType, record.musicKey)
        val paramObj = buildJsonObject {
            put("openid", record.openId)
            put("refresh_token", record.refreshToken)
            put("musickey", record.musicKey)
            put("refresh_key", record.refreshKey)
            put("loginMode", 2)
            if (loginType == 1) {
                put("str_musicid", record.musicId)
                put("unionid", record.unionId)
            } else {
                val numericId = record.musicId.toLongOrNull() ?: 0L
                put("musicid", numericId)
                put("access_token", record.accessToken)
                val expiredIn = if (record.expiresInSec > 0L) record.expiresInSec else 259200L
                put("expired_in", expiredIn)
            }
        }

        val commObj = buildJsonObject {
            put("ct", 11)
            put("cv", 14090008)
            put("v", 14090008)
            put("chid", "10003505")
            put("tmeAppID", "qqmusic")
            put("format", "json")
            put("inCharset", "utf-8")
            put("outCharset", "utf-8")
            put("qq", record.musicId)
            put("authst", record.musicKey)
            put("tmeLoginType", loginType)
            put("aid", device.aid)
            put("OpenUDID", device.openUdid)
            put("OpenUDID2", device.openUdid)
            put("qimei36", device.qimei36)
            put("os_ver", "10")
            put("phonetype", "MI 6")
            put("rom", "MIUI/V11.0.5.0.PCACNXM")
            put("fPersonality", "0")
            put("nettype", "NETWORK_WIFI")
        }

        return buildJsonObject {
            put("comm", commObj)
            put(
                "req",
                buildJsonObject {
                    put("module", LOGIN_MODULE)
                    put("method", LOGIN_METHOD)
                    put("param", paramObj)
                },
            )
        }.toString()
    }

    internal fun parseRefreshResponse(
        rawJson: String,
        previous: SessionTokenRecord,
        currentCred: QQCredential,
        nowMs: Long,
    ): SessionRefreshOutcome {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return SessionRefreshOutcome.TransientError("续期响应非合法 JSON")
        val globalCode = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (globalCode != 0) {
            return SessionRefreshOutcome.TransientError("网关返回 code=$globalCode")
        }
        val reqObj = (root["req"] ?: root["req_0"]) as? JsonObject
            ?: return SessionRefreshOutcome.TransientError("续期响应缺少 req 节点")
        val subCode = reqObj["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (subCode in REJECTION_CODES) {
            return SessionRefreshOutcome.Rejected(subCode, "登录票据已失效(code=$subCode)，请重新扫码登录")
        }
        if (subCode != 0) {
            return SessionRefreshOutcome.TransientError("续期服务返回 code=$subCode")
        }
        val data = reqObj["data"] as? JsonObject
            ?: return SessionRefreshOutcome.TransientError("续期响应缺少 data")

        val newMusicKey = firstNonBlank(
            data.str("musickey"),
            data.str("qm_keyst"),
            data.str("qqmusic_key"),
        )
        if (newMusicKey.isBlank()) {
            return SessionRefreshOutcome.TransientError("续期响应未返回新的 musickey")
        }
        val newMusicId = firstNonBlank(
            data.str("str_musicid"),
            data.str("musicid"),
            previous.musicId,
        )
        val nowSec = nowMs / 1_000L
        val createdAtSec = data.long("musickeyCreateTime").takeIf { it > 0L } ?: nowSec
        val expiresInSec = data.long("keyExpiresIn").takeIf { it > 0L }
            ?: previous.expiresInSec.takeIf { it > 0L }
            ?: 259200L
        val expiredAtSec = data.long("expired_at").takeIf { it > 0L }
            ?: (createdAtSec + expiresInSec)

        // 与 Lilt 一致：服务端若在响应中省略了 refresh_key / refresh_token / openid 等字段，保留原有非空值
        val nextRecord = SessionTokenRecord(
            musicId = newMusicId,
            musicKey = newMusicKey,
            refreshKey = firstNonBlank(data.str("refresh_key"), previous.refreshKey),
            refreshToken = firstNonBlank(data.str("refresh_token"), previous.refreshToken),
            openId = firstNonBlank(data.str("openid"), previous.openId),
            accessToken = firstNonBlank(data.str("access_token"), previous.accessToken),
            unionId = firstNonBlank(data.str("unionid"), previous.unionId),
            encryptUin = firstNonBlank(
                data.str("encrypt_uin"),
                data.str("encryptUin"),
                previous.encryptUin,
                currentCred.encryptUin,
            ),
            loginType = resolveLoginType(previous.loginType, newMusicKey),
            createdAtSec = createdAtSec,
            expiresInSec = expiresInSec,
            expiredAtSec = expiredAtSec,
            lastRefreshWallMs = nowMs,
        )

        val updatedCookie = mergeCredentialCookie(
            existingCookie = currentCred.cookie,
            uin = nextRecord.musicId,
            musicKey = nextRecord.musicKey,
            encryptUin = nextRecord.encryptUin,
            loginType = nextRecord.loginType,
        )
        val updatedCred = QQCredential(
            uin = nextRecord.musicId,
            musicKey = nextRecord.musicKey,
            cookie = updatedCookie,
            encryptUin = nextRecord.encryptUin,
        )
        return SessionRefreshOutcome.Refreshed(nextRecord, updatedCred)
    }

    internal fun parseLoginResponseToRecord(rawJson: String, nowMs: Long): SessionTokenRecord? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val reqObj = (root["req_0"] ?: root["req"]) as? JsonObject
        val data = (reqObj?.get("data") as? JsonObject) ?: (root["data"] as? JsonObject) ?: return null
        val musicId = firstNonBlank(data.str("str_musicid"), data.str("musicid"))
        val musicKey = firstNonBlank(data.str("musickey"), data.str("qm_keyst"), data.str("qqmusic_key"))
        if (musicId.isBlank() || musicKey.isBlank()) return null

        val refreshKey = data.str("refresh_key")
        val refreshToken = data.str("refresh_token")
        val openId = data.str("openid")
        val accessToken = data.str("access_token")
        val unionId = data.str("unionid")
        val encryptUin = firstNonBlank(data.str("encrypt_uin"), data.str("encryptUin"))
        val nowSec = nowMs / 1_000L
        val createdAtSec = data.long("musickeyCreateTime").takeIf { it > 0L } ?: nowSec
        val expiresInSec = data.long("keyExpiresIn").takeIf { it > 0L } ?: 259200L
        val expiredAtSec = data.long("expired_at").takeIf { it > 0L } ?: (createdAtSec + expiresInSec)
        val loginType = resolveLoginType(0, musicKey)

        return SessionTokenRecord(
            musicId = musicId,
            musicKey = musicKey,
            refreshKey = refreshKey,
            refreshToken = refreshToken,
            openId = openId,
            accessToken = accessToken,
            unionId = unionId,
            encryptUin = encryptUin,
            loginType = loginType,
            createdAtSec = createdAtSec,
            expiresInSec = expiresInSec,
            expiredAtSec = expiredAtSec,
            lastRefreshWallMs = nowMs,
        )
    }

    internal fun shouldProactivelyRefresh(record: SessionTokenRecord, nowMs: Long): Boolean {
        if (!record.hasRefreshMaterial) return false
        val nowSec = nowMs / 1_000L
        if (record.expiredAtSec > 0L && nowSec >= record.expiredAtSec - PROACTIVE_EXPIRY_LEAD_SEC) {
            return true
        }
        if (record.lastRefreshWallMs <= 0L) return true
        return nowMs - record.lastRefreshWallMs >= PROACTIVE_REFRESH_INTERVAL_MS
    }

    internal fun mergeCredentialCookie(
        existingCookie: String,
        uin: String,
        musicKey: String,
        encryptUin: String,
        loginType: Int,
    ): String {
        val ordered = LinkedHashMap<String, String>()
        if (existingCookie.isNotBlank()) {
            for (part in existingCookie.split(';')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    ordered[k] = v
                }
            }
        }
        ordered["uin"] = uin
        ordered["qqmusic_uin"] = uin
        ordered["qm_keyst"] = musicKey
        ordered["qqmusic_key"] = musicKey
        ordered["tmeLoginType"] = loginType.toString()
        if (encryptUin.isNotBlank()) {
            ordered["euin"] = encryptUin
            ordered["encrypt_uin"] = encryptUin
        }
        return ordered.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun buildRefreshCookieHeader(record: SessionTokenRecord): String {
        return "uin=${record.musicId}; qqmusic_uin=${record.musicId}; qm_keyst=${record.musicKey}; qqmusic_key=${record.musicKey}"
    }

    internal fun resolveLoginType(existingType: Int, musicKey: String): Int {
        if (musicKey.startsWith("W_X")) return 1
        if (musicKey.startsWith("Q_H_L")) return 2
        return if (existingType == 1 || existingType == 2) existingType else 2
    }

    private fun applyCredentialToViewModel(vm: AppViewModel, updatedCred: QQCredential) {
        val h = mainHandler
        if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
            h.post { runCatching { vm.completeLogin(updatedCred) } }
        } else {
            runCatching { vm.completeLogin(updatedCred) }
        }
    }

    private fun persistRecord(sp: SharedPreferences, record: SessionTokenRecord) {
        sp.edit()
            .putString(KEY_MUSIC_ID, record.musicId)
            .putString(KEY_MUSIC_KEY, record.musicKey)
            .putString(KEY_REFRESH_KEY, record.refreshKey)
            .putString(KEY_REFRESH_TOKEN, record.refreshToken)
            .putString(KEY_OPEN_ID, record.openId)
            .putString(KEY_ACCESS_TOKEN, record.accessToken)
            .putString(KEY_UNION_ID, record.unionId)
            .putString(KEY_ENCRYPT_UIN, record.encryptUin)
            .putInt(KEY_LOGIN_TYPE, record.loginType)
            .putLong(KEY_CREATED_AT_SEC, record.createdAtSec)
            .putLong(KEY_EXPIRES_IN_SEC, record.expiresInSec)
            .putLong(KEY_EXPIRED_AT_SEC, record.expiredAtSec)
            .putLong(KEY_LAST_REFRESH_MS, record.lastRefreshWallMs)
            .apply()
    }

    private fun loadRecord(sp: SharedPreferences): SessionTokenRecord? {
        val musicId = sp.getString(KEY_MUSIC_ID, null)?.trim().orEmpty()
        val musicKey = sp.getString(KEY_MUSIC_KEY, null)?.trim().orEmpty()
        if (musicId.isEmpty() || musicKey.isEmpty()) return null
        return SessionTokenRecord(
            musicId = musicId,
            musicKey = musicKey,
            refreshKey = sp.getString(KEY_REFRESH_KEY, "").orEmpty(),
            refreshToken = sp.getString(KEY_REFRESH_TOKEN, "").orEmpty(),
            openId = sp.getString(KEY_OPEN_ID, "").orEmpty(),
            accessToken = sp.getString(KEY_ACCESS_TOKEN, "").orEmpty(),
            unionId = sp.getString(KEY_UNION_ID, "").orEmpty(),
            encryptUin = sp.getString(KEY_ENCRYPT_UIN, "").orEmpty(),
            loginType = sp.getInt(KEY_LOGIN_TYPE, 2),
            createdAtSec = sp.getLong(KEY_CREATED_AT_SEC, 0L),
            expiresInSec = sp.getLong(KEY_EXPIRES_IN_SEC, 0L),
            expiredAtSec = sp.getLong(KEY_EXPIRED_AT_SEC, 0L),
            lastRefreshWallMs = sp.getLong(KEY_LAST_REFRESH_MS, 0L),
        )
    }

    private fun loadOrCreateDeviceProfile(sp: SharedPreferences): SessionDeviceProfile {
        val aid = sp.getString(KEY_DEV_AID, null)?.takeIf { it.isNotBlank() }
        val udid = sp.getString(KEY_DEV_OPENUDID, null)?.takeIf { it.isNotBlank() }
        val qimei = sp.getString(KEY_DEV_QIMEI36, null)?.takeIf { it.isNotBlank() }
        if (aid != null && udid != null && qimei != null) {
            return SessionDeviceProfile(aid, udid, qimei)
        }
        val created = generateDeviceProfile()
        sp.edit()
            .putString(KEY_DEV_AID, created.aid)
            .putString(KEY_DEV_OPENUDID, created.openUdid)
            .putString(KEY_DEV_QIMEI36, created.qimei36)
            .apply()
        return created
    }

    internal fun generateDeviceProfile(): SessionDeviceProfile {
        val rng = SecureRandom()
        fun randomHex(len: Int): String {
            val bytes = ByteArray((len + 1) / 2)
            rng.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }.take(len)
        }
        return SessionDeviceProfile(
            aid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US),
            openUdid = randomHex(32),
            qimei36 = randomHex(36),
        )
    }

    private fun JsonObject.str(key: String): String {
        val el = this[key] as? JsonPrimitive ?: return ""
        return el.content.trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
    }

    private fun JsonObject.long(key: String): Long {
        val el = this[key] as? JsonPrimitive ?: return 0L
        return el.longOrNull ?: el.content.toLongOrNull() ?: 0L
    }

    private fun firstNonBlank(vararg values: String?): String {
        for (v in values) {
            if (!v.isNullOrBlank()) return v.trim()
        }
        return ""
    }

    private fun formatTime(ms: Long): String {
        return runCatching {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
        }.getOrDefault("")
    }

    private fun updateStatus(next: SessionRefreshStatus) {
        val h = mainHandler
        if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
            h.post { statusState.value = next }
        } else {
            statusState.value = next
        }
    }

    internal fun setRecordForTest(record: SessionTokenRecord?, device: SessionDeviceProfile? = null) {
        cachedRecord = record
        deviceProfile = device ?: SessionDeviceProfile("TESTAID", "0123456789abcdef0123456789abcdef", "0123456789abcdef0123456789abcdef0123")
        lastAttemptWallMs = 0L
        prefs = null
        statusState.value = SessionRefreshStatus(hasLongLivedToken = record?.hasRefreshMaterial == true)
    }
}
