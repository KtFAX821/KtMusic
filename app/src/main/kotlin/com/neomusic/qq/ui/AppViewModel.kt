package com.neomusic.qq.ui

import android.app.Application
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.neomusic.qq.NeoMusicApplication
import com.neomusic.qq.data.LocalTrack
import com.neomusic.qq.data.qq.Album
import com.neomusic.qq.data.qq.AlbumDetail
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Category
import com.neomusic.qq.data.qq.Lyric
import com.neomusic.qq.data.qq.Playlist
import com.neomusic.qq.data.qq.PlaylistDetail
import com.neomusic.qq.data.qq.Profile
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.Quality
import com.neomusic.qq.data.qq.SearchItem
import com.neomusic.qq.data.qq.SearchKind
import com.neomusic.qq.data.qq.SingerDetail
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.CdnRacer
import com.neomusic.qq.data.qq.TopList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 顶层导航目标。用单一状态机代替多级路由，避免播放态在返回栈里丢失。 */
sealed interface Destination {
    data object Home : Destination
    data object Queue : Destination
    data object Search : Destination
    data object Library : Destination
    data object Account : Destination
    /** 「我喜欢」独立成一个目标：之前借用 PlaylistPage(0)，会和上一个歌单的详情串台。 */
    data object LikedPage : Destination
    data class PlaylistPage(val id: Long, val title: String) : Destination
    data class AlbumPage(val mid: String, val title: String) : Destination
    data class ArtistPage(val mid: String, val title: String) : Destination
    data class TopPage(val id: Int, val title: String) : Destination
    data class LibraryPage(val title: String) : Destination
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as NeoMusicApplication).container
    private val api = container.api
    private val discovery = container.discovery
    private val player = container.player

    // 系统媒体卡片（流体云/锁屏/耳机）发来的切歌指令，转给本界面维护的队列。
    // 高级歌词效果（对应 Lyricify Mobile 的 AdvancedLyricsEffect 一组设置）
    var advLyrics by mutableStateOf(false)
        private set
    var lyricPreferSyllable by mutableStateOf(true)
        private set
    var lyricBlur by mutableStateOf(true)
        private set
    var lyricBlurScale by mutableStateOf(1f)
        private set
    var lyricLighter by mutableStateOf(true)
        private set
    var lyricHdr by mutableStateOf(false)
        private set
    var lyricPull by mutableStateOf(true)
        private set
    var lyricGlow by mutableStateOf(true)
        private set
    var lyricShine by mutableStateOf(true)
        private set
    var lyricNativeScroll by mutableStateOf(true)
        private set

    /** 汇总给歌词页使用。 */
    val lyricEffects: LyricEffects
        get() = LyricEffects(
            advanced = advLyrics,
            preferSyllable = lyricPreferSyllable,
            blur = lyricBlur,
            blurScale = lyricBlurScale,
            lighter = lyricLighter,
            hdr = lyricHdr,
            pull = lyricPull,
            glow = lyricGlow,
            shine = lyricShine,
            nativeScroll = lyricNativeScroll,
        )

    fun updateAdvLyrics(on: Boolean) = persist { container.settings.setAdvLyrics(on) }
    fun updateLyricPreferSyllable(on: Boolean) = persist { container.settings.setLyricPreferSyllable(on) }
    fun updateLyricBlur(on: Boolean) = persist { container.settings.setLyricBlur(on) }
    fun updateLyricBlurScale(value: Float) = persist { container.settings.setLyricBlurScale(value) }
    fun updateLyricLighter(on: Boolean) = persist { container.settings.setLyricLighter(on) }
    fun updateLyricHdr(on: Boolean) = persist { container.settings.setLyricHdr(on) }
    fun updateLyricPull(on: Boolean) = persist { container.settings.setLyricPull(on) }
    fun updateLyricGlow(on: Boolean) = persist { container.settings.setLyricGlow(on) }
    fun updateLyricShine(on: Boolean) = persist { container.settings.setLyricShine(on) }
    fun updateLyricNativeScroll(on: Boolean) = persist { container.settings.setLyricNativeScroll(on) }

    private fun persist(block: suspend () -> Unit) {
        viewModelScope.launch { runCatching { block() } }
    }

    private fun loadLyricEffects() {
        viewModelScope.launch { container.settings.advLyrics.collect { advLyrics = it } }
        viewModelScope.launch { container.settings.lyricPreferSyllable.collect { lyricPreferSyllable = it } }
        viewModelScope.launch { container.settings.lyricBlur.collect { lyricBlur = it } }
        viewModelScope.launch { container.settings.lyricBlurScale.collect { lyricBlurScale = it } }
        viewModelScope.launch { container.settings.lyricLighter.collect { lyricLighter = it } }
        viewModelScope.launch { container.settings.lyricHdr.collect { lyricHdr = it } }
        viewModelScope.launch { container.settings.lyricPull.collect { lyricPull = it } }
        viewModelScope.launch { container.settings.lyricGlow.collect { lyricGlow = it } }
        viewModelScope.launch { container.settings.lyricShine.collect { lyricShine = it } }
        viewModelScope.launch { container.settings.lyricNativeScroll.collect { lyricNativeScroll = it } }
    }
    // 播放设置
    var cacheLimitMb by mutableStateOf(container.cacheLimitMb)
        private set
    var fadeEnabled by mutableStateOf(container.fadeEnabled)
        private set

    fun cacheUsedBytes(): Long = container.cacheUsedBytes()

    /** 0 = 关闭；1024 / 2048 = 1GB / 2GB。缓存淘汰器不能热换，下次启动生效。 */
    fun updateCacheLimit(mb: Int) {
        cacheLimitMb = mb
        viewModelScope.launch { container.settings.setCacheLimitMb(mb) }
    }

    fun updateFadeEnabled(on: Boolean) {
        fadeEnabled = on
        viewModelScope.launch { container.settings.setFadeEnabled(on) }
    }

    private var fadeJob: kotlinx.coroutines.Job? = null

    /** 播放/暂停的淡入淡出：每 16ms 走一步，默认 250ms。 */
    private fun fadeTo(target: Float, ms: Long = 250) {
        if (!fadeEnabled) {
            player.volume = target
            return
        }
        fadeJob?.cancel()
        fadeJob = viewModelScope.launch {
            val steps = (ms / 16).toInt().coerceAtLeast(1)
            val start = player.volume
            for (i in 1..steps) {
                player.volume = (start + (target - start) * i / steps).coerceIn(0f, 1f)
                kotlinx.coroutines.delay(16)
            }
        }
    }

    init {
        CredentialRefresher.attachViewModel(this)
        val app = getApplication<Application>()
        RecentPlays.init(app)
        ListeningStats.attach(this, app)
        LockScreenGuard.init(app)
        PlaybackMetrics.init(app)
        CdnRacer.warmUpAsync()
        container.credential?.let { cred ->
            android.util.Log.d("QQCookieKeys", com.neomusic.qq.data.qq.cookieKeysForDebug(cred.cookie).joinToString(","))
            ensureEncryptUin(cred)
            // 启动时就跑一次歌单合并，用于验证「收藏歌单」这条路是否真的取到数据，
            // 不依赖界面导航（日志见 adb logcat -s QQPlaylists）。
            viewModelScope.launch {
                kotlinx.coroutines.delay(1_500)
                val list = runCatching { api.playlists(cred) }.getOrDefault(emptyList())
                android.util.Log.d(
                    "QQPlaylists boot",
                    "total=${list.size} collected=${list.count { it.isSubscribed }} " +
                        "titles=${list.take(6).joinToString(" | ") { it.title }}",
                )
            }
        }
        loadLyricEffects()
        // 一首放完自动接下一首。之前没有监听 STATE_ENDED，队列里第二首永远不会播。
        player.addListener(
            object : androidx.media3.common.Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == androidx.media3.common.Player.STATE_ENDED) {
                        if (currentIndex in 0 until queue.lastIndex) {
                            next()
                        } else {
                            isPlaying = false
                        }
                    }
                }
            },
        )
        com.neomusic.qq.playback.PlaybackBridge.onNext = { next() }
        com.neomusic.qq.playback.PlaybackBridge.onPrevious = { previous() }
        com.neomusic.qq.playback.PlaybackBridge.onLike = { nowPlaying?.let { toggleLiked(it) } }
    }

    // 账号
    var credential by mutableStateOf(container.credential)
        private set
    /** 冷启动直接用落盘的资料渲染，避免头像先退回占位图再跳回来。 */
    var profile by mutableStateOf(container.profile)
        private set
    var accountError by mutableStateOf<String?>(null)
        private set
    var accountBusy by mutableStateOf(false)
        private set

    /** 账号页「接口自检」的输出：每行一个接口的结果，失败以 ✗ 开头并标红。 */
    var diagnostics by mutableStateOf<List<String>>(emptyList())
        private set
    var diagnosticsBusy by mutableStateOf(false)
        private set

    // 首页
    var recommendations by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var hotPlaylists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var toplists by mutableStateOf<List<TopList>>(emptyList())
        private set
    var newSongs by mutableStateOf<List<Song>>(emptyList())
        private set
    /** 每日推荐（「今日私享」歌单，取不到时回退新歌），主页第一张卡片与歌曲流用它。 */
    var dailySongs by mutableStateOf<List<Song>>(emptyList())
        private set
    var homeLoading by mutableStateOf(false)
        private set
    var homeError by mutableStateOf<String?>(null)
        private set

    // 搜索
    var query by mutableStateOf("")
        private set
    var searchKind by mutableStateOf(SearchKind.SONG)
        private set
    var searchItems by mutableStateOf<List<SearchItem>>(emptyList())
        private set
    var searchLoading by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    var searchPage by mutableStateOf(1)
        private set
    var searchHasMore by mutableStateOf(false)
        private set
    var suggestions by mutableStateOf<List<SearchItem>>(emptyList())
        private set
    var hotKeywords by mutableStateOf<List<String>>(emptyList())
        private set
    var categories by mutableStateOf<List<Category>>(emptyList())
        private set
    var activeCategory by mutableStateOf<Category?>(null)
        private set
    var categoryPlaylists by mutableStateOf<List<Playlist>>(emptyList())
        private set

    // 资料库
    var localTracks by mutableStateOf<List<LocalTrack>>(emptyList())
        private set
    var localScanning by mutableStateOf(false)
        private set
    var myPlaylists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var likedSongs by mutableStateOf<List<Song>>(emptyList())
        private set
    var libraryError by mutableStateOf<String?>(null)
        private set
    /** 已收藏歌单编号（来自账号「收藏的歌单」），用于详情页收藏按钮的状态。 */
    var playlistSubscriptions by mutableStateOf<Set<Long>>(emptySet())
        private set
    /** 已关注歌手的 singermid，用于歌手页关注按钮的状态。 */
    var followedArtistMids by mutableStateOf<Set<String>>(emptySet())
        private set

    // 详情
    var playlistDetail by mutableStateOf<PlaylistDetail?>(null)
        private set
    var albumDetail by mutableStateOf<AlbumDetail?>(null)
        private set
    var singerDetail by mutableStateOf<SingerDetail?>(null)
        private set
    var artistAlbums by mutableStateOf<List<Album>>(emptyList())
        private set
    var followedArtists by mutableStateOf<List<ArtistRef>>(emptyList())
        private set
    var topSongs by mutableStateOf<List<Song>>(emptyList())
        private set
    var detailLoading by mutableStateOf(false)
        private set
    var detailError by mutableStateOf<String?>(null)
        private set

    // 播放
    var queue by mutableStateOf<List<Song>>(emptyList())
        private set
    var currentIndex by mutableStateOf(-1)
        private set
    var nowPlaying by mutableStateOf<Song?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var positionMs by mutableStateOf(0L)
        private set
    var durationMs by mutableStateOf(0L)
        private set
    var lyric by mutableStateOf<Lyric?>(null)
        private set

    /** 逐字歌词（QRC）；为空时界面退回行级 LRC。 */
    var qrcLines by mutableStateOf<List<com.neomusic.qq.data.qq.QrcLine>>(emptyList())
        private set
    var playbackError by mutableStateOf<String?>(null)
        private set
    var quality by mutableStateOf(Quality.HIGH)
        private set

    /** 封面取色结果：切歌时就后台算好，打开播放页只做绘制，不在动画期间解码。 */
    var ambientPalette by mutableStateOf<List<Int>>(emptyList())
        private set

    /** 缩到 16×16 的封面，放大铺满即等于强模糊。 */
    var ambientBitmap by mutableStateOf<android.graphics.Bitmap?>(null)
        private set

    var ambientCover by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
        private set
    /** 正在播放页/歌词页的背景档位，默认跟 Apple Music 一致。 */
    var ambientStyle by mutableStateOf(AmbientStyle.APPLE)
        private set
    var showLyrics by mutableStateOf(false)

    private var playToken = 0

    init {
        viewModelScope.launch { quality = container.settings.qualityOnce() }
        viewModelScope.launch { ambientStyle = AmbientStyle.of(container.settings.ambientNameOnce()) }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                android.util.Log.d(
                    "QQPlay",
                    "state=$state pos=${player.currentPosition} dur=${player.duration} " +
                        "err=${player.playerError?.errorCodeName}",
                )
                durationMs = player.duration.coerceAtLeast(0L)
                // 播放失败以前是静默的（只表现为「没声音」），现在直接写进底部错误条。
                if (state == Player.STATE_IDLE && player.playerError != null) {
                    val error = player.playerError
                    playbackError = "播放失败：${error?.errorCodeName} ${error?.cause?.message.orEmpty()}"
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // 这条路径才是 ExoPlayer 抛 UnknownHostException 的地方：
                // 之前在 resolveAndPlay 的 catch 里判断毫无作用，因为异常根本不在那里。
                val unknownHost = generateSequence(error.cause) { it.cause }
                    .filterIsInstance<java.net.UnknownHostException>()
                    .firstOrNull()
                if (unknownHost != null && !hostRetried) {
                    hostRetried = true
                    playbackError = null
                    api.invalidateCdnHost()
                    android.util.Log.w(
                        "QQPlay",
                        "player dns failure (${unknownHost.message}), rotate host and retry",
                    )
                    resolveAndPlay(retry = true)
                    return
                }
                playbackError = "播放失败：${error.errorCodeName} ${error.cause?.message.orEmpty()}"
            }
        })
        viewModelScope.launch {
            while (true) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                // 系统媒体卡片只显示两行文本，歌词占用第二行（见 PlaybackService 的元数据 overlay）。
                val lyricLine = run {
                    val lines = qrcLines
                    if (lines.isEmpty()) return@run null
                    val pos = positionMs
                    lines.lastOrNull { it.startMs <= pos }?.text
                }
                if (lyricLine != com.neomusic.qq.playback.PlaybackBridge.currentLyric) {
                    com.neomusic.qq.playback.PlaybackBridge.currentLyric = lyricLine
                    // 媒体会话只在「元数据变更事件」时刷新，光改一个字段卡片是不会更新的。
                    // 这里按行（不是每帧）替换当前 MediaItem 的元数据：URI 不变，播放不会重来。
                    val index = player.currentMediaItemIndex
                    val item = player.getMediaItemAt(index.takeIf { it >= 0 } ?: 0)
                    val song = nowPlaying
                    if (song != null && item != null) {
                        runCatching {
                            player.replaceMediaItem(
                                index,
                                item.buildUpon()
                                    .setMediaMetadata(
                                        androidx.media3.common.MediaMetadata.Builder()
                                            // 和卡片一致：第一行歌词（没有歌词时退回歌名），第二行歌名
                                            // 卡片第一行：当前歌词（没有就退回歌名）
                                            // 卡片第二行：歌名 · 歌手
                                            .setTitle(lyricLine ?: song.title)
                                            .setArtist("${song.title} · ${song.artist}")
                                            .setAlbumTitle(song.albumName)
                                            .setArtworkUri(song.artwork?.let { android.net.Uri.parse(it) })
                                            .build(),
                                    )
                                    .build(),
                            )
                        }
                    }
                }
                if (player.isPlaying) durationMs = player.duration.coerceAtLeast(durationMs)
                delay(500)
            }
        }
        refreshHome()
        loadLibrary()
        viewModelScope.launch { restoreCredentialIfNeeded() }
        viewModelScope.launch { refreshProfileOnStart() }
    }

    /** 用缓存资料先渲染，再后台拉一次最新的昵称/头像并落盘。 */
    private suspend fun refreshProfileOnStart() {
        val cred = credential ?: return
        runCatching { api.profile(cred) }.onSuccess {
            container.updateProfile(it)
            profile = it
        }
    }

    /**
     * 冷启动时如果应用内凭据为空、但 CookieManager 还留着 QQ 音乐票据，
     * 就直接把登录态接回来并静默校验一次 —— 不用再让用户点一遍网页登录。
     */
    private suspend fun restoreCredentialIfNeeded() {
        if (credential != null) return
        val recovered = container.credentialFromCookies() ?: return
        if (!loginWithCredential(recovered)) accountError = null
    }

    // MARK: 账号

    fun login(rawCookie: String) {
        val parsed = QQCredential.fromCookie(rawCookie)
        if (parsed == null) {
            accountError = QQCredential.missingFields(rawCookie)
                ?: "Cookie 里没有找到 uin 或 qm_keyst / qqmusic_key，请确认已完成网页登录。"
            return
        }
        completeLogin(parsed)
    }

    /**
     * 确保凭据里有 encrypt_uin（收藏歌单要用）。
     * 老凭据文件里没有这个字段，登录后或冷启动时补取一次并落盘。
     */
    private fun ensureEncryptUin(cred: QQCredential) {
        if (cred.encryptUin.isNotEmpty()) return
        // 优先从 cookie 的 `euin` 取（已经在手边，不用发请求）；
        // 实测 `music.UserInfo.userInfoServer/GetLoginUserInfo` 这个模块返回 1000（无权限）。
        val fromCookie = com.neomusic.qq.data.qq.encryptUinFromCookie(cred.cookie)
        if (!fromCookie.isNullOrEmpty()) {
            val updated = cred.copy(encryptUin = fromCookie)
            container.login(updated)
            credential = updated
            android.util.Log.d("QQEncryptUin", "from cookie len=${fromCookie.length}")
            return
        }
        viewModelScope.launch {
            val value = runCatching { api.fetchEncryptUin(cred) }.getOrNull()
            if (value.isNullOrEmpty()) return@launch
            val updated = cred.copy(encryptUin = value)
            container.login(updated)
            credential = updated
            android.util.Log.d("QQEncryptUin", "saved len=${value.length}")
        }
    }

    /**
     * 登录页与手动粘贴共用的校验入口。返回 true 表示账号资料读取成功。
     * 网页登录自动检测依赖它，所以这里用挂起函数而不是内部再启协程。
     */
    suspend fun loginWithCredential(parsed: QQCredential): Boolean {
        accountBusy = true
        accountError = null
        return try {
            val fetched = api.profile(parsed)
            container.login(parsed)
            // 资料必须跟着票据一起落盘，否则重启后头像又变回占位图。
            container.updateProfile(fetched)
            profile = fetched
            ensureEncryptUin(parsed)
            credential = parsed
            refreshLibraryOnline()
            refreshHome()
            true
        } catch (error: Exception) {
            accountError = error.message ?: "登录失败，请重试。"
            false
        } finally {
            accountBusy = false
        }
    }

    fun completeLogin(parsed: QQCredential) {
        viewModelScope.launch { loginWithCredential(parsed) }
    }

    fun logout() {
        container.logout()
        credential = null
        profile = null
        myPlaylists = emptyList()
        likedSongs = emptyList()
        accountError = null
    }

    fun restartAccount() {
        val saved = credential ?: return
        accountBusy = true
        viewModelScope.launch {
            try {
                val fetched = api.profile(saved)
                container.updateProfile(fetched)
                profile = fetched
                ensureEncryptUin(saved)
                accountError = null
            } catch (error: Exception) {
                accountError = error.message
            } finally {
                accountBusy = false
            }
        }
    }

    /**
     * 逐个打通登录态相关的接口，把返回码 / 条数摊在账号页上。
     * 目的是让「已登录却读不到数据 / 点了没声音」不再靠猜。
     */
    fun runDiagnostics() {
        val cred = credential ?: run {
            diagnostics = listOf("✗ 未登录：credential 为空，先扫码登录")
            return
        }
        if (diagnosticsBusy) return
        diagnosticsBusy = true
        viewModelScope.launch {
            val lines = ArrayList<String>()
            lines += "uin=${cred.uin} key=${cred.musicKey.length}B cookie=${cred.cookie.length}B"
            lines += "存储=${if (container.storeWarning == null) "加密存储正常" else container.storeWarning}"
            suspend fun probe(label: String, block: suspend () -> String) {
                val line = try {
                    "· $label: ${block()}"
                } catch (error: Exception) {
                    "✗ $label: ${error.javaClass.simpleName} ${error.message.orEmpty()}"
                }
                lines += line
            }
            probe("账号资料") { "nick=${api.profile(cred).nickname}" }
            probe("我创建的歌单") { "${api.createdPlaylists(cred).size} 个" }
            probe("我收藏的歌单") { "${api.collectedPlaylists(cred).size} 个" }
            probe("我喜欢") {
                val result = api.likedResult(cred)
                val note = result.note?.let { " ($it)" }.orEmpty()
                "${result.songs.size} 首$note"
            }
            probe("每日推荐歌单") { "id=${api.dailyPlaylistId(cred)}" }
            lines += api.probeFavorites(cred)
            (nowPlaying ?: queue.getOrNull(currentIndex))?.let { song ->
                probe("播放地址(${song.title})") {
                    val stream = api.streamUrl(song, quality, cred)
                    "${stream.quality.label} ${stream.url.take(48)}…"
                }
                // 把四种音质各请求一次，核对「选无损是否真给 FLAC」。
                lines += api.probeQualities(song, cred)
            }
            diagnostics = lines
            lines.forEach { android.util.Log.d("QQDiag", it) }
            diagnosticsBusy = false
        }
    }

    fun selectQuality(value: Quality) {
        quality = value
        viewModelScope.launch { container.settings.setQuality(value) }
    }

    // MARK: 首页

    fun refreshHome() {
        if (homeLoading) return
        homeLoading = true
        homeError = null
        viewModelScope.launch {
            val cred = credential
            runCatching { discovery.hotPlaylists(cred) }
                .onSuccess { hotPlaylists = it }
                .onFailure { homeError = it.message }
            runCatching { discovery.toplists(cred) }
                .onSuccess { toplists = it }
                .onFailure { if (homeError == null) homeError = it.message }
            runCatching { discovery.newSongs(cred, 18) }
                .onSuccess { newSongs = it }
            if (cred != null) {
                runCatching { discovery.followedArtists(cred) }
                    .onSuccess { followedArtists = it }
                if (dailyStamp != todayStamp() || dailySongs.isEmpty()) {
                    val daily = runCatching { loadDaily(cred) }.getOrDefault(emptyList())
                    if (daily.isNotEmpty()) {
                        dailySongs = daily
                        dailyStamp = todayStamp()
                    }
                }
            }
            recommendations = hotPlaylists
            homeLoading = false
        }
    }

    /**
     * 每日推荐：QQ 音乐的「今日私享」歌单编号只出现在网页里，
     * 取不到时回退新歌榜，界面上会标注来源是「新歌」而不是个性化推荐。
     */
    /** 首页每次出现时调用：跨天就静默换掉每日推荐，不阻塞界面。 */
    fun ensureDailyFresh() {
        val cred = credential ?: return
        if (dailyStamp == todayStamp() && dailySongs.isNotEmpty()) {
            android.util.Log.d("DailyFresh", "skip stamp=$dailyStamp today=${todayStamp()} size=${dailySongs.size}")
            return
        }
        android.util.Log.d("DailyFresh", "reload stamp=$dailyStamp today=${todayStamp()} size=${dailySongs.size}")
        viewModelScope.launch {
            val songs = runCatching { loadDaily(cred) }.getOrDefault(emptyList())
            if (songs.isNotEmpty()) {
                dailySongs = songs
                dailyStamp = todayStamp()
                android.util.Log.d("DailyFresh", "loaded ${songs.size} stamp=$dailyStamp")
            }
        }
    }
    private suspend fun loadDaily(cred: QQCredential): List<Song> {
        val playlistID = runCatching { api.dailyPlaylistId(cred) }.getOrNull()
        if (playlistID != null) {
            val songs = runCatching { api.playlistDetail(playlistID, cred) }.getOrNull()?.songs
            if (!songs.isNullOrEmpty()) return songs
        }
        return discovery.newSongs(cred, 30)
    }

    // MARK: 搜索

    fun updateQuery(value: String) {
        query = value
        if (value.isBlank()) {
            suggestions = emptyList()
            searchItems = emptyList()
            searchError = null
            return
        }
        viewModelScope.launch {
            suggestions = runCatching { discovery.suggestions(value, credential) }.getOrDefault(emptyList())
        }
    }

    fun submitSearch(value: String = query, kind: SearchKind = searchKind) {
        SearchStaggerHelper.bumpGen()
        query = value
        searchKind = kind
        if (value.isBlank()) return
        searchLoading = true
        searchError = null
        viewModelScope.launch {
            try {
                val page = discovery.search(value, kind, 1, credential)
                searchItems = page.items
                searchPage = 1
                searchHasMore = page.hasMore && page.items.isNotEmpty()
            } catch (error: Exception) {
                searchItems = emptyList()
                searchPage = 1
                searchHasMore = false
                searchError = error.message
            } finally {
                searchLoading = false
            }
            if (categories.isEmpty()) {
                categories = runCatching { discovery.categories(credential) }.getOrDefault(emptyList())
            }
            if (hotKeywords.isEmpty()) {
                hotKeywords = runCatching { discovery.hotKeywords(credential) }.getOrDefault(emptyList())
            }
        }
    }

    /** 追加下一页搜索结果；同一 kind+id 只保留第一次出现，避免分页重叠。 */
    fun loadMoreSearch() {
        if (searchLoading || !searchHasMore || query.isBlank()) return
        val next = searchPage + 1
        searchLoading = true
        searchError = null
        viewModelScope.launch {
            try {
                val page = discovery.search(query, searchKind, next, credential)
                val existing = searchItems.map { it.kind to it.id }.toSet()
                val additions = page.items.filter { (it.kind to it.id) !in existing }
                searchItems = searchItems + additions
                searchPage = next
                searchHasMore = page.hasMore && additions.isNotEmpty()
            } catch (error: Exception) {
                searchError = error.message
                searchHasMore = false
            } finally {
                searchLoading = false
            }
        }
    }

    fun selectCategory(category: Category) {
        activeCategory = category
        searchLoading = true
        viewModelScope.launch {
            try {
                categoryPlaylists = discovery.categoryPlaylists(category.id, 1, credential)
            } catch (error: Exception) {
                categoryPlaylists = emptyList()
                searchError = error.message
            } finally {
                searchLoading = false
            }
        }
    }

    // MARK: 资料库

    /** 资料库卡片要用的喜欢列表：没加载过才请求一次，失败静默（卡片会退回占位）。 */
    /**
     * 资料库卡片用的封面：优先取**喜欢页自己那份列表**的第一首，
     * 这样卡片封面和列表第一行必然同源；没打开过喜欢页时才退回 likedSongs。
     */
    /** 喜欢页实际渲染的第一首的封面：由页面自己回填，卡片只做镜像，保证两者严格一致。 */
    var likedFirstArtwork by mutableStateOf<String?>(null)
        private set

    fun publishLikedFirstArtwork(artwork: String?) {
        likedFirstArtwork = artwork
    }

    val likedCoverArtwork: String?
        get() = likedFirstArtwork ?: likedSongs.firstOrNull()?.artwork
    /** 卡片用的喜欢列表：走 openLiked 的缓存与幂等逻辑，反复进资料库不会重复打接口。 */
    fun ensureLikedForTile() {
        openLiked()
    }
    fun loadLibrary() {
        if (localScanning) return
        localScanning = true
        viewModelScope.launch {
            localTracks = container.local.scan()
            localScanning = false
            refreshLibraryOnline()
        }
    }

    private fun refreshLibraryOnline() {
        val cred = credential ?: return
        viewModelScope.launch {
            try {
                myPlaylists = api.playlists(cred)
                likedSongs = api.likedResult(cred).songs
                playlistSubscriptions = myPlaylists.filter { it.isSubscribed }.map { it.id }.toSet()
                followedArtistMids = runCatching { discovery.followedArtists(cred) }
                    .getOrDefault(emptyList())
                    .mapNotNull { it.mid }
                    .toSet()
                libraryError = null
            } catch (error: Exception) {
                // 未登录时收藏类接口会回 -1 / 1000；这是正常状态，不当成错误展示。
                libraryError = if (error is com.neomusic.qq.data.qq.QQMusicException.NotLoggedIn) null
                else error.message
            }
        }
    }

    // MARK: 详情

    fun openPlaylist(id: Long, title: String) {
        detailLoading = true
        detailError = null
        playlistDetail = null
        viewModelScope.launch {
            try {
                playlistDetail = api.playlistDetail(id, credential)
            } catch (error: Exception) {
                detailError = error.message
            } finally {
                detailLoading = false
                likedLoading = false
            }
        }
    }

    fun openAlbum(mid: String) {
        detailLoading = true
        detailError = null
        albumDetail = null
        viewModelScope.launch {
            try {
                albumDetail = discovery.album(mid, credential)
            } catch (error: Exception) {
                detailError = error.message
            } finally {
                detailLoading = false
                likedLoading = false
            }
        }
    }

    fun openArtist(mid: String) {
        detailLoading = true
        detailError = null
        singerDetail = null
        artistAlbums = emptyList()
        viewModelScope.launch {
            try {
                singerDetail = discovery.artist(mid, credential)
            } catch (error: Exception) {
                detailError = error.message
            }
            artistAlbums = runCatching { discovery.artistAlbums(mid, 1, credential) }
                .getOrDefault(emptyList())
            detailLoading = false
        }
    }

    fun openTop(id: Int) {
        detailLoading = true
        detailError = null
        topSongs = emptyList()
        viewModelScope.launch {
            try {
                topSongs = discovery.toplistSongs(id, credential)
            } catch (error: Exception) {
                detailError = error.message
            } finally {
                detailLoading = false
                likedLoading = false
            }
        }
    }

    /** 喜欢列表的日期戳与加载中标记：同一天内不重复请求，失败也不清空已有数据。 */
    private var likedStamp: String? = null
    private var likedLoading = false

    /** 每日推荐的日期戳：跨天必须重拉。 */
    private var dailyStamp: String? = null

    private fun todayStamp(): String = java.time.LocalDate.now().toString()
    fun openLiked(force: Boolean = false) {
        // 同一天内、已有数据、非强制 → 直接复用，避免反复进出资料库把列表打空。
        if (!force && likedSongs.isNotEmpty() && likedStamp == todayStamp()) return
        if (likedLoading) return
        likedLoading = true
        detailLoading = true
        detailError = null
        viewModelScope.launch {
            val cred = credential
            if (cred == null) {
                playlistDetail = null
                detailError = "请先登录 QQ 音乐。"
                detailLoading = false
                return@launch
            }
            try {
                val result = api.likedResult(cred)
                val fresh = result.songs
                if (fresh.isNotEmpty() || likedSongs.isEmpty()) {
                    likedSongs = fresh
                    playlistDetail = PlaylistDetail(
                        Playlist(0, "喜爱歌曲", cred.uin, isFavorites = true, dirid = 201),
                        fresh,
                    )
                    if (fresh.isNotEmpty()) likedStamp = todayStamp()
                }
                // 取回空列表而本地已有数据时不要清空（那是接口限流/网络抖动，不是真的空了）。
                detailError = when {
                    fresh.isNotEmpty() -> null
                    likedSongs.isNotEmpty() -> "本次没取到新数据，仍显示上次的 ${likedSongs.size} 首"
                    else -> result.note
                }
            } catch (error: Exception) {
                detailError = when (error) {
                    is com.neomusic.qq.data.qq.QQMusicException.NotLoggedIn -> "登录态已失效，请重新登录 QQ 音乐。"
                    else -> "读取喜爱歌曲失败：${error.message}"
                }
            } finally {
                detailLoading = false
                likedLoading = false
            }
        }
    }

    /** 歌手页跳转请求：任何界面都能调 openArtist，由 AppRoot 统一消费并切页。 */
    var artistRequest by mutableStateOf<Pair<String, String>?>(null)
        private set

    /** 从歌曲对象打开歌手页：artist mid 缺失时用单曲详情兜底。 */
    fun openArtistOf(song: Song) {
        val artist = song.artists.firstOrNull()
        if (!artist?.mid.isNullOrBlank()) {
            artistRequest = artist!!.mid!! to artist.name
            return
        }
        viewModelScope.launch {
            val refs = runCatching { api.singerRefsOf(song.mid, credential) }.getOrDefault(emptyList())
            val resolved = refs.firstOrNull { !it.mid.isNullOrBlank() }
            if (resolved?.mid != null) artistRequest = resolved.mid!! to resolved.name
        }
    }
    fun openArtist(mid: String?, name: String) {
        if (!mid.isNullOrBlank()) {
            artistRequest = mid to name
            return
        }
        // 已核实：公开搜索聚合结果拿不到可用的「名字 → singermid」映射，
        // 返回项不含 singerMid，因此这里不再发那次注定失败的请求。
        // 所以这里不再发那次注定失败的请求。列表行请走 openArtistOf(song)：
        // 用单曲详情 fcg_play_single_song 里的 singer[].mid（实测可取到）。
        android.util.Log.w("ArtistNav", "no artist mid for $name; use openArtistOf(song)")
    }

    fun consumeArtistRequest(): Pair<String, String>? {
        val value = artistRequest
        artistRequest = null
        return value
    }
    fun toggleLiked(song: Song) {
        SmartRadio.onUserLiked(song)
        val cred = credential ?: run {
            playbackError = "请先登录 QQ 音乐。"
            return
        }
        viewModelScope.launch {
            val liked = likedSongs.any { it.id == song.id }
            val code = try {
                api.setLiked(song, !liked, cred)
            } catch (error: Exception) {
                playbackError = error.message
                return@launch
            }
            // 不做本地乐观更新：重新拉一次服务端的「我喜欢」，以它为准。
            // 这样星星不会出现「亮了但其实没收藏」的假象（之前就是因为外层 code=0 就当成成功）。
            val refreshed = runCatching { api.likedResult(cred).songs }.getOrNull()
            if (refreshed != null) {
                likedSongs = refreshed
                playlistDetail = PlaylistDetail(
                    Playlist(0, "喜爱歌曲", cred.uin, isFavorites = true, dirid = 201),
                    refreshed,
                )
                likedStamp = todayStamp()
            }
            val now = likedSongs.any { it.id == song.id }
            if (now == liked) {
                playbackError = "QQ 音乐没有接受这次操作（code=$code）"
            }
        }
    }

    /** 收藏 / 取消收藏歌单。QQ 音乐用 `fcg_qm_order_diss` 的 optype 区分两种操作。 */
    // 添加到歌单
    var addToPlaylistOpen by mutableStateOf(false)
        private set
    var newPlaylistName by mutableStateOf("")
    var addToPlaylistHint by mutableStateOf<String?>(null)
    /** 当前歌曲所在歌单的 dirId 集合：只有在这个集合里的歌单才显示「移除」。 */
    var playlistsContainingSong by mutableStateOf<Set<Long>>(emptySet())
        private set

    fun openAddToPlaylist() {
        addToPlaylistHint = null
        newPlaylistName = ""
        playlistsContainingSong = emptySet()
        addToPlaylistOpen = true
        val cred = credential ?: return
        val song = nowPlaying ?: return
        // 打开面板时把「这首歌在哪些歌单里」查出来，只有真的在里面才给「移除」按钮。
        // 逐个歌单读一次（用户自建歌单数量不多，代价可接受）。
        viewModelScope.launch {
            val found = mutableSetOf<Long>()
            myPlaylists.forEach { playlist ->
                val dirId = if (playlist.dirid > 0) playlist.dirid else playlist.id
                val inside = runCatching {
                    api.playlistDetail(playlist.id, cred).songs.any { it.id == song.id }
                }.getOrDefault(false)
                if (inside) found += dirId
            }
            playlistsContainingSong = found
        }
    }

    fun closeAddToPlaylist() {
        addToPlaylistOpen = false
    }

    /** 加到已有歌单。 */
    fun addToPlaylist(playlist: com.neomusic.qq.data.qq.Playlist) {
        // Lilt 的做法：写接口用的是歌单的 dirId，而列表里拿到的 id 是 tid/dissid，两者不同。
        // 之前直接把 id 当 dirId 传，服务端认不出歌单，回 80092。
        val dirId = if (playlist.dirid > 0) playlist.dirid else playlist.id
        val cred = credential ?: run { addToPlaylistHint = "请先登录 QQ 音乐。"; return }
        val song = nowPlaying ?: return
        viewModelScope.launch {
            val code = runCatching { api.addSongToPlaylist(song, dirId, cred) }.getOrNull() ?: -1
            // 写接口的 code 不一定可信（80092 就出现过），以「歌单里到底有没有这首歌」为准。
            val inside = runCatching {
                api.playlistDetail(playlist.id, cred).songs.any { it.id == song.id }
            }.getOrDefault(false)
            addToPlaylistHint = when {
                inside -> "已在歌单中"
                code == 0 -> "已添加到歌单"
                else -> "添加失败（code=$code）"
            }
            if (inside || code == 0) {
                addToPlaylistOpen = false
            }
        }
    }

    /** 从歌单移除当前歌曲。以「歌单里还有没有」为准判定成功。 */
    fun removeFromPlaylist(playlist: com.neomusic.qq.data.qq.Playlist) {
        val cred = credential ?: run { addToPlaylistHint = "请先登录 QQ 音乐。"; return }
        val song = nowPlaying ?: return
        val dirId = if (playlist.dirid > 0) playlist.dirid else playlist.id
        viewModelScope.launch {
            val code = runCatching { api.removeSongFromPlaylist(song, dirId, cred) }.getOrNull() ?: -1
            val still = runCatching {
                api.playlistDetail(playlist.id, cred).songs.any { it.id == song.id }
            }.getOrDefault(true)
            addToPlaylistHint = when {
                !still -> "已从歌单移除"
                else -> "移除失败（code=$code）"
            }
        }
    }
    /** 新建歌单并把当前歌曲放进去。 */
    fun createPlaylistAndAdd() {
        val cred = credential ?: run { addToPlaylistHint = "请先登录 QQ 音乐。"; return }
        val name = newPlaylistName.trim().ifEmpty { "新建歌单" }
        val song = nowPlaying ?: return
        viewModelScope.launch {
            val id = runCatching { api.createPlaylist(name, cred) }.getOrNull()
            if (id == null) {
                addToPlaylistHint = "新建歌单失败，接口没有返回歌单 id"
                return@launch
            }
            val code = runCatching { api.addSongToPlaylist(song, id, cred) }.getOrNull() ?: -1
            val inside = runCatching {
                api.playlistDetail(id, cred).songs.any { it.id == song.id }
            }.getOrDefault(false)
            addToPlaylistHint = when {
                inside -> "已新建「$name」并加入"
                code == 0 -> "已新建「$name」并加入"
                else -> "歌单已建好，但加歌失败（code=$code）"
            }
            newPlaylistName = ""
        }
    }

    fun togglePlaylistSubscription(playlist: Playlist) {
        val cred = credential ?: run {
            detailError = "请先登录 QQ 音乐。"
            return
        }
        viewModelScope.launch {
            val subscribing = playlist.id !in playlistSubscriptions
            try {
                api.setPlaylistSubscribed(playlist.id, subscribing, cred)
                playlistSubscriptions = if (subscribing) {
                    playlistSubscriptions + playlist.id
                } else {
                    playlistSubscriptions - playlist.id
                }
            } catch (error: Exception) {
                detailError = error.message
            }
        }
    }

    /** 关注 / 取关歌手。接口按 singermid 操作，不依赖数字 singerid。 */
    fun toggleArtistFollow(artist: ArtistRef) {
        val mid = artist.mid ?: return
        val cred = credential ?: run {
            detailError = "请先登录 QQ 音乐。"
            return
        }
        viewModelScope.launch {
            val following = mid !in followedArtistMids
            try {
                discovery.setArtistFollowed(mid, following, cred)
                followedArtistMids = if (following) followedArtistMids + mid else followedArtistMids - mid
                followedArtists = runCatching { discovery.followedArtists(cred) }
                    .getOrDefault(followedArtists)
            } catch (error: Exception) {
                detailError = error.message
            }
        }
    }

    // MARK: 播放

    fun play(songs: List<Song>, startIndex: Int) {
        SmartRadio.onExternalPlay()
        if (songs.isEmpty()) return
        queue = songs
        currentIndex = startIndex.coerceIn(0, songs.lastIndex)
        resolveAndPlay()
    }

    fun appendRadioQueue(extra: List<Song>) {
        if (extra.isEmpty()) return
        val updated = ArrayList<Song>(queue.size + extra.size)
        updated.addAll(queue)
        updated.addAll(extra)
        queue = updated
    }

    fun playLocal(tracks: List<LocalTrack>, startIndex: Int) {
        val song = tracks.getOrNull(startIndex) ?: return
        playToken += 1
        queue = emptyList()
        currentIndex = -1
        playbackError = null
        nowPlaying = Song(id = -song.id, mid = "", title = song.title, albumName = song.album,
            durationMs = song.durationMs, artists = listOf(
                com.neomusic.qq.data.qq.ArtistRef(0, null, song.artist)))
        lyric = null
        player.setMediaItem(
            MediaItem.Builder()
                .setUri(song.uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.artist)
                        .setAlbumTitle(song.album)
                        .build(),
                )
                .build(),
        )
        player.prepare()
        player.play()
    }

    fun togglePlayPause() {
        if (player.isPlaying) {
            // 先淡出再暂停，避免「啪」一下断掉
            if (fadeEnabled) {
                fadeTo(0f, 180)
                viewModelScope.launch {
                    kotlinx.coroutines.delay(190)
                    if (!player.isPlaying) return@launch
                    player.pause()
                    isPlaying = false
                    player.volume = 1f
                }
            } else {
                player.pause()
                isPlaying = false
            }
        } else {
            player.play()
            isPlaying = player.isPlaying
            if (fadeEnabled) {
                player.volume = 0f
                fadeTo(1f, 220)
            }
        }
    }

    /** 从正在播放页的队列里直接选一首。 */
    fun playFromQueue(index: Int) {
        if (index !in queue.indices || index == currentIndex) return
        currentIndex = index
        resolveAndPlay()
    }

    fun next() {
        SmartRadio.onUserSkip(this)
        autoSkipCount = 0
        if (queue.isEmpty()) return
        currentIndex = (currentIndex + 1) % queue.size
        resolveAndPlay()
    }

    fun previous() {
        if (queue.isEmpty()) return
        currentIndex = if (currentIndex <= 0) queue.lastIndex else currentIndex - 1
        resolveAndPlay()
    }

    fun seekTo(position: Long) {
        player.seekTo(position.coerceIn(0L, durationMs.coerceAtLeast(0L)))
        positionMs = player.currentPosition
    }

    /**
     * 在后台把封面的主色算好，并准备一张 16×16 的缩略图。
     *
     * 放在切歌时做（而不是打开播放页时），是因为这一步包含解码 + k-means，
     * 落在页面入场动画的那一帧就会把动画卡掉。
     */
    private fun loadAmbientPalette(url: String?) {
        // 注意：这里**不再**先清空 ambientBitmap / ambientCover / ambientPalette。
        // 清空会让「点进播放页」的那一瞬间什么都没有，要等封面下载 + 模糊 + 取色跑完（约 1 秒）才出背景。
        // 保留上一张，新图算好再替换，观感上就是无缝换色。
        if (url.isNullOrBlank()) {
            ambientPalette = emptyList()
            ambientCover = null
            ambientBitmap = null
            return
        }
        viewModelScope.launch {
            runCatching {
                val context = getApplication<Application>()
                val request = coil.request.ImageRequest.Builder(context)
                    .data(url)
                    .size(72)
                    .allowHardware(false)
                    .build()
                val drawable = (context.imageLoader.execute(request) as? coil.request.SuccessResult)
                    ?.drawable ?: return@launch
                val bitmap = drawable.toBitmap()
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val (colors, blurred) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val palette = com.neomusic.qq.data.CoverPalette.extract(pixels)
                    // 三次盒式模糊 ≈ 高斯：Apple Music 那种「只剩色场」的底就是这么来的。
                    // 逐值使用 Lyricify 的 77 抽头核；在 128px 的图上按 128/800 缩小采样偏移，
                    // 外观与它对原始分辨率纹理做 sigma42.5 的模糊一致。
                    val small = android.graphics.Bitmap.createScaledBitmap(bitmap, 128, 128, true)
                    val blurred = com.neomusic.qq.data.LyricifyGaussian.blur(
                        small,
                        // 128/260 ≈ 对 128px 图相当于原分辨率的 sigma42.5；再放大一点让旋转副本之间的接缝彻底看不出来。
                        scale = 128f / 260f,
                    )
                    palette to blurred
                }
                ambientPalette = colors
                ambientBitmap = blurred
                ambientCover = blurred.asImageBitmap()
            }
        }
    }

    fun selectAmbient(style: AmbientStyle) {
        ambientStyle = style
        viewModelScope.launch { container.settings.setAmbientName(style.name) }
    }

    fun consumePlaybackError() {
        playbackError = null
    }

    /** 自动切歌时连续跳过无音源歌曲的计数，避免整队都无源时无限递归。 */
    private var autoSkipCount = 0
    /** 本次播放是否已经为「域名解析失败」重试过一轮。 */
    private var hostRetried = false

    private fun resolveAndPlay(retry: Boolean = false) {
        if (!retry) hostRetried = false
        val song = queue.getOrNull(currentIndex) ?: return
        val cred = credential ?: run {
            playbackError = "请先登录 QQ 音乐。"
            return
        }
        playToken += 1
        val token = playToken
        nowPlaying = song
        lyric = null
        qrcLines = emptyList()
        SmartRadio.onTrackChanged(this)
        RecentPlays.recordPlay(nowPlaying)
        loadAmbientPalette(song.artwork)
        playbackError = null
        viewModelScope.launch {
            val stream = try {
                api.streamUrl(song, quality, cred)
            } catch (error: Exception) {
                if (token != playToken) return@launch
                // 域名解析失败（播放器报 UnknownHostException 时这里收到的是 Http(0)）：
                // 丢掉缓存主机、强制换候选，然后重试一次。
                val message = error.message.orEmpty()
                val looksLikeDns = error is com.neomusic.qq.data.qq.QQMusicException.Http && message.contains("HTTP 0") ||
                    message.contains("resolve host", ignoreCase = true) ||
                    message.contains("UnknownHost", ignoreCase = true)
                if (looksLikeDns && !hostRetried) {
                    hostRetried = true
                    api.invalidateCdnHost()
                    android.util.Log.w("QQPlay", "dns failure, rotate host and retry: $message")
                    resolveAndPlay(retry = true)
                    return@launch
                }
                // 自动切歌途中遇到「此歌曲没有可用音源」：不是致命的，直接跳过这首继续放，
                // 而不是停在这里弹错误（用户看到的「播完第一首就报错」就是这个）。
                val canSkip = error is com.neomusic.qq.data.qq.QQMusicException.Unavailable &&
                    currentIndex < queue.lastIndex && autoSkipCount < 3
                if (canSkip) {
                    autoSkipCount += 1
                    android.util.Log.w(
                        "QQPlay",
                        "skip song=${song.mid} reason=${error.message} skip=$autoSkipCount",
                    )
                    currentIndex += 1
                    resolveAndPlay()
                } else {
                    playbackError = error.message ?: "无法获取播放地址。"
                }
                return@launch
            }
            if (token != playToken) return@launch
            android.util.Log.d(
                "QQPlay",
                "song=${song.mid} quality=${stream.quality.name} url=${stream.url.take(160)}",
            )
            // 真正开始播之前再拉起媒体会话：此刻 App 在前台，不会触发前台服务限制。
            (getApplication() as? com.neomusic.qq.NeoMusicApplication)?.ensureSession()
            player.setMediaItem(
                MediaItem.Builder()
                    .setUri(stream.url)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(song.title)
                            .setArtist("${song.title} · ${song.artist}")
                            .setAlbumTitle(song.albumName)
                            .setArtworkUri(song.artwork?.let { android.net.Uri.parse(it) })
                            .build(),
                    )
                    .build(),
            )
            player.prepare()
            // 音量显式归位：媒体键/其它应用把它改掉过，就会「明明在播但没声音」。
            player.volume = if (fadeEnabled) 0f else 1f
            player.play()
            if (fadeEnabled) fadeTo(1f, 260)
            durationMs = song.durationMs
            lyric = runCatching { api.lyric(song.mid, cred) }.getOrNull()
            qrcLines = runCatching { api.qrcLyric(song, cred) }.getOrDefault(emptyList())
            delay(1200)
            android.util.Log.d(
                "QQPlay",
                "audio vol=${player.volume} session=${player.audioSessionId} " +
                    "playing=${player.isPlaying} state=${player.playbackState} " +
                    "pos=${player.currentPosition} err=${player.playerError?.errorCodeName}",
            )
        }
    }
}
