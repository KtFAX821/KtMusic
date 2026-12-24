package com.neomusic.qq

import android.app.Application
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import com.neomusic.qq.data.CredentialStore
import com.neomusic.qq.data.LocalMusicLibrary
import com.neomusic.qq.data.SettingsStore
import com.neomusic.qq.data.qq.Profile
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.MusicSourceConfig
import com.neomusic.qq.data.qq.QQMusicApi
import com.neomusic.qq.data.qq.QQMusicDiscovery
import com.neomusic.qq.data.qq.QQHttp
import com.neomusic.qq.data.qq.FastAudioDataSource
import com.neomusic.qq.ui.GitHubUpdater
import com.neomusic.qq.ui.PlaybackRecovery
import com.neomusic.qq.ui.SmartLoadErrorPolicy
import kotlinx.coroutines.flow.first

/**
 * 应用级依赖容器。在线层、本地层与播放器各自独立：
 * 退出账号只清理在线凭据与在线缓存，本地音乐与本地歌单不受影响。
 */
class AppContainer(context: Application) {
    val credentials = CredentialStore(context)
    val settings = SettingsStore(context)
    val api = QQMusicApi()
    val discovery = QQMusicDiscovery(api)
    val local = LocalMusicLibrary(context)

    @Volatile
    var credential: QQCredential? = credentials.read()
        private set

    /**
     * 账号资料跟着凭据一起恢复。冷启动时先拿缓存渲染头像与昵称，
     * 再后台刷新——否则重启后头像会退回占位图，看着像掉登录。
     */
    @Volatile
    var profile: Profile? = credentials.readProfile()
        private set

    /** 歌曲缓存上限（MB），0 = 关闭。改动后需要下次启动生效（SimpleCache 的淘汰器不能热换）。 */
    val cacheLimitMb: Int = runCatching {
        kotlinx.coroutines.runBlocking { settings.cacheLimitMb.first() }
    }.getOrDefault(0)

    val fadeEnabled: Boolean = runCatching {
        kotlinx.coroutines.runBlocking { settings.fadeEnabled.first() }
    }.getOrDefault(true)

    private val cacheDir = java.io.File(context.cacheDir, "audio_cache")

    private val mediaCache: androidx.media3.datasource.cache.SimpleCache? =
        if (cacheLimitMb > 0) {
            runCatching {
                androidx.media3.datasource.cache.SimpleCache(
                    cacheDir,
                    androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(
                        cacheLimitMb * 1024L * 1024L,
                    ),
                    androidx.media3.database.StandaloneDatabaseProvider(context),
                )
            }.getOrNull()
        } else {
            null
        }

    /** 已用缓存字节数（直接量目录，简单可靠）。 */
    fun cacheUsedBytes(): Long = runCatching {
        cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    private val mediaSourceFactory: androidx.media3.exoplayer.source.DefaultMediaSourceFactory =
        androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context).apply {
            setLoadErrorHandlingPolicy(SmartLoadErrorPolicy { PlaybackRecovery.isOnline })
            val okHttpFactory = androidx.media3.datasource.DataSource.Factory {
                FastAudioDataSource.createWithHeaders(MusicSourceConfig.userAgent, MusicSourceConfig.referer)
            }
            if (mediaCache != null) {
                setDataSourceFactory(
                    androidx.media3.datasource.cache.CacheDataSource.Factory()
                        .setCache(mediaCache)
                        .setUpstreamDataSourceFactory(okHttpFactory),
                )
            } else {
                setDataSourceFactory(okHttpFactory)
            }
        }

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(mediaSourceFactory)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    fun login(credential: QQCredential) {
        credentials.save(credential)
        this.credential = credential
    }

    /** 资料与凭据一起落盘；只在拿到服务端数据时调用。 */
    fun updateProfile(value: Profile) {
        credentials.saveProfile(value)
        profile = value
    }

    fun logout() {
        credentials.clear()
        credentials.clearProfile()
        credential = null
        profile = null
    }

    /** 加密存储的告警（正常为 null），显示在账号页自检里。 */
    val storeWarning: String? get() = credentials.lastError

    /**
     * 从 WebView 的 CookieManager 里捞回登录态。
     *
     * CookieManager 有自己的持久化数据库，所以「应用内凭据丢了但网页其实还登录着」
     * 这种情况可以靠它恢复；启动时自动调用，用户不用再点一次网页登录。
     */
    fun credentialFromCookies(): QQCredential? = runCatching {
        val manager = android.webkit.CookieManager.getInstance()
        val cookie = COOKIE_HOSTS
            .mapNotNull { host -> manager.getCookie(host)?.takeIf { it.isNotBlank() } }
            .distinct()
            .joinToString("; ")
        QQCredential.fromCookie(cookie)
    }.getOrNull()

    private companion object {
        val COOKIE_HOSTS: List<String> get() = MusicSourceConfig.cookieHosts
    }
}

class NeoMusicApplication : Application() {
    internal lateinit var container: AppContainer
        private set

    /** 媒体控制器连接结果；必须持有引用，否则会被回收导致连接断开。 */
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null

    /**
     * 首次播放时调用：连接 MediaController 会顺带把 [PlaybackService] 拉起来。
     * 放在播放这一刻，App 一定在前台，Android 16 的前台服务限制不会拦。
     */
    fun ensureSession() {
        if (controllerFuture != null) return
        runCatching {
            val token = androidx.media3.session.SessionToken(
                this,
                android.content.ComponentName(this, com.neomusic.qq.playback.PlaybackService::class.java),
            )
            controllerFuture = androidx.media3.session.MediaController.Builder(this, token).buildAsync()
        }
    }

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        GitHubUpdater.register(this)
        PlaybackRecovery.attach(this) { pos, _ ->
            runCatching {
                if (pos > 0L) container.player.seekTo(pos)
                container.player.prepare()
                container.player.play()
            }
        }
        container.player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                PlaybackRecovery.onPlayerState(container.player, state)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                PlaybackRecovery.onPlaybackError(container.player, error, null) { pos, _ ->
                    runCatching {
                        if (pos > 0L) container.player.seekTo(pos)
                        container.player.prepare()
                        container.player.play()
                    }
                }
            }
        })

        // 注意：这里**不再**在冷启动时 startService，也不立刻连控制器。
        // Android 16 / ColorOS 17 对前台服务启动时机限制很严，冷启动就起一个 mediaPlayback 服务
        // 会让「点播放」那一刻直接抛异常退回桌面。改成首次真正播放时再连（见 ensureSession）。
    }
}
