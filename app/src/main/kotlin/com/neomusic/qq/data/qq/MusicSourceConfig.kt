package com.neomusic.qq.data.qq

/**
 * 可插拔音源与歌词解码配置中心（开源版脱敏层）。
 *
 * 本开源仓库不包含任何第三方音乐平台的私有接口域名、登录页地址、Cookie 域、
 * CDN 列表、客户端伪装 UA 或专有解密密钥。
 * 如需对接自定义或第三方音源服务，请在应用启动阶段（或通过本地 `local.properties` /
 * 外部插件模块）注入以下端点、请求头与可选解码器。
 */
object MusicSourceConfig {

    /** 基础 API 网关根地址（例如自建代理或外部插件注入地址），默认留空。 */
    @Volatile
    var apiBaseUrl: String = ""

    /** 统一 RPC 接口完整地址，默认留空。 */
    @Volatile
    var rpcEndpointUrl: String = ""

    /** 个性电台 RPC 模块名（可选，留空时仅使用本地候选池与重排引擎）。 */
    @Volatile
    var radioRpcModule: String = ""

    /** 个性电台 RPC 方法名（可选）。 */
    @Volatile
    var radioRpcMethod: String = ""

    /** 个性电台频道 ID（默认 99）。 */
    @Volatile
    var radioDefaultId: Int = 99

    /**
     * 可选的自定义电台召回回调：输入登录态与是否首次播放，返回候选歌曲列表。
     * 未配置时将回退到 rpcEndpointUrl（若已注入）或本地推荐/收藏候选池。
     */
    @Volatile
    var radioTrackFetcher: ((credential: QQCredential?, firstPlay: Boolean) -> List<Song>)? = null

    /** 封面/头像静态资源根地址，默认留空。 */
    @Volatile
    var artworkBaseUrl: String = ""

    /** 每日推荐页面地址（可选），默认留空。 */
    @Volatile
    var dailyRecommendPageUrl: String = ""

    /** 网页登录页地址（可选，供内嵌登录 WebView 加载），默认留空。 */
    @Volatile
    var loginPageUrl: String = ""

    /** 需要读取/同步登录 Cookie 的站点根地址列表，默认为空。 */
    @Volatile
    var cookieHosts: List<String> = emptyList()

    /** HTTP 请求 Referer 头（可选，未配置时不发送）。 */
    @Volatile
    var referer: String = ""

    /** HTTP 请求 Origin 头（可选，未配置时不发送）。 */
    @Volatile
    var origin: String = ""

    /** HTTP 请求 User-Agent，默认使用 KtMusic 自身标识。 */
    @Volatile
    var userAgent: String = "KtMusic/4.3.6 (Android)"

    /** 音频流备用 CDN 主机候选列表，默认为空（由外部配置注入）。 */
    @Volatile
    var cdnHostCandidates: List<String> = emptyList()

    /** [CdnRacer] 使用的别名，与 [cdnHostCandidates] 同步。 */
    var cdnCandidates: List<String>
        get() = cdnHostCandidates
        set(value) { cdnHostCandidates = value }

    /** 已知不稳定、需优先跳过的主机集合，默认为空。 */
    @Volatile
    var deprioritizedCdnHosts: Set<String> = emptySet()

    /**
     * 可选的外部加密歌词解码插件：输入十六进制密文，返回解压前的明文字节流。
     * 未注册时将自动退化为纯文本/标准 LRC 歌词解析。
     */
    @Volatile
    var qrcDecryptor: ((hex: String) -> ByteArray?)? = null

    internal fun requireEndpoint(value: String, label: String): String {
        val trimmed = value.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            throw QQMusicException.Unavailable(
                "尚未配置音源接口（$label）。开源版未内置第三方私有接口，请先配置自定义音源或插件。",
            )
        }
        return trimmed
    }
}
