package com.neomusic.qq.ui

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.QQMusicApi
import com.neomusic.qq.data.qq.Quality
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.StreamUrl
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 锁屏无断点原生队列引擎（Gapless Pre-Queue + 锁屏播放按钮防跳歌守卫）：
 *
 * 根治问题：
 * 1. 旧版 ExoPlayer 永远只装 1 首歌，播完进入 STATE_ENDED 后 AudioTrack 停流，
 *    在锁屏（尤其是 ColorOS/Android 后台冻结机制）下极易被冻结进程或断网，导致切第 3 首直接卡在 03:23/03:23 暂停。
 *    现在在当前歌曲开始播放后（STATE_READY），立即在后台提前解析下一首的 StreamUrl，
 *    并通过 `player.addMediaItem(nextItem)` 直接挂入 ExoPlayer 原生播放队列第 2 位：
 *    当前曲目播完时 ExoPlayer 音频线程直接 0ms 无缝滑入下一首，**绝不进入 STATE_ENDED，绝不断流**。
 * 2. 无缝切歌触发 `onMediaItemTransition(REASON_AUTO)` 后，自动同步 AppViewModel 的
 *    currentIndex / nowPlaying / durationMs / 歌词预取 / 清理旧队首，并立即继续预挂再下一首。
 * 3. 若极端断网导致预挂未命中、停在 STATE_ENDED/STATE_IDLE 时：
 *    - `onPlaybackEnded` 校验已结束曲目是否与当前 nowPlaying 一致，避免重复触发 `next()` 跳过一首；
 *    - `handleLockScreenPlayCommand` 拦截锁屏播放键 ▶，直接重试当前 currentIndex（第 3 首），
 *      彻底杜绝「点播放键直接跳到第 4 首」。
 */
object LockScreenGaplessQueue {
    private const val MEDIA_ID_PREFIX = "gapless:"
    private const val PREQUEUE_DELAY_MS = 2_500L
    private const val ENDED_DEDUP_MS = 5_000L

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KtMusic-GaplessPreQueue").apply { isDaemon = true }
    }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    private val preQueueSeq = AtomicInteger(0)

    @Volatile
    private var attachedViewModel: AppViewModel? = null

    @Volatile
    private var attachedPlayer: ExoPlayer? = null

    @Volatile
    private var listenerRegistered = false

    @Volatile
    private var lastPreQueuedKey: String? = null

    @Volatile
    private var lastEndedMid: String? = null

    @Volatile
    private var lastEndedAtMs: Long = 0L

    private val preQueueRunnable = Runnable {
        val vm = attachedViewModel ?: return@Runnable
        triggerPreQueueNow(vm)
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem == null) return
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
            val vm = attachedViewModel ?: return
            handleAutoTransition(vm, mediaItem)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                val vm = attachedViewModel ?: return
                schedulePreQueueNext(vm)
            }
        }
    }

    @JvmStatic
    fun attach(viewModel: AppViewModel?) {
        if (viewModel == null) return
        attachedViewModel = viewModel
        val player = getPlayer(viewModel) ?: return
        if (listenerRegistered && attachedPlayer === player) return
        attachedPlayer = player
        listenerRegistered = true
        runOnMain {
            runCatching {
                player.removeListener(playerListener)
                player.addListener(playerListener)
            }
        }
        TrackResolveResilience.logDiag("Gapless", "原生双曲无缝队列已就绪")
    }

    /**
     * 判断媒体项对应的 songMid（兼容 gapless mediaId 与 customCacheKey）。
     */
    @JvmStatic
    fun extractSongMid(mediaId: String?, customCacheKey: String?): String? {
        val parsed = parseGaplessMediaId(mediaId)
        if (parsed != null) return parsed.second
        val key = customCacheKey?.takeIf { it.isNotBlank() } ?: return null
        val sep = key.indexOf('_')
        return if (sep > 0) key.substring(0, sep) else key
    }

    /**
     * 构造与解析无缝队列 MediaId：`gapless:<queueIndex>:<songMid>`。
     */
    @JvmStatic
    fun buildGaplessMediaId(queueIndex: Int, songMid: String): String =
        "$MEDIA_ID_PREFIX$queueIndex:$songMid"

    @JvmStatic
    fun parseGaplessMediaId(mediaId: String?): Pair<Int, String>? {
        if (mediaId == null || !mediaId.startsWith(MEDIA_ID_PREFIX)) return null
        val rest = mediaId.removePrefix(MEDIA_ID_PREFIX)
        val sep = rest.indexOf(':')
        if (sep <= 0 || sep >= rest.lastIndex) return null
        val idx = rest.substring(0, sep).toIntOrNull() ?: return null
        val mid = rest.substring(sep + 1)
        if (mid.isBlank()) return null
        return idx to mid
    }

    /**
     * 纯状态机决策：判断 STATE_ENDED 到达时应该「切下一首」「重试当前首」还是「停止/忽略」。
     */
    enum class EndedAction {
        ADVANCE_NEXT,
        RETRY_CURRENT,
        STOP_PLAYING,
        IGNORE_DUP,
    }

    @JvmStatic
    fun decideEndedAction(
        endedSongMid: String?,
        nowPlayingMid: String?,
        currentIndex: Int,
        queueSize: Int,
        lastEndedSongMid: String?,
        lastEndedTimeMs: Long,
        nowMs: Long,
    ): EndedAction {
        if (queueSize <= 0 || currentIndex !in 0 until queueSize) {
            return EndedAction.STOP_PLAYING
        }
        // 核心防跳歌：如果播完的旧歌 mid 与当前 nowPlaying 的 mid 不一致，
        // 说明 currentIndex 早就前进到下一首（第 3 首），只是第 3 首没播起来！
        // 绝不再调用 next() 跳到第 4 首，改为直接重试当前第 3 首。
        if (!endedSongMid.isNullOrBlank() && !nowPlayingMid.isNullOrBlank() && endedSongMid != nowPlayingMid) {
            return EndedAction.RETRY_CURRENT
        }
        // 防重入：同一首歌 5 秒内重复收到两次 STATE_ENDED 直接忽略
        if (!endedSongMid.isNullOrBlank() &&
            endedSongMid == lastEndedSongMid &&
            nowMs - lastEndedTimeMs in 0L..ENDED_DEDUP_MS
        ) {
            return EndedAction.IGNORE_DUP
        }
        return if (currentIndex < queueSize - 1) {
            EndedAction.ADVANCE_NEXT
        } else {
            EndedAction.STOP_PLAYING
        }
    }

    /**
     * 决定锁屏点击播放键 ▶ 时是否应由本守卫接管并重试当前歌曲（避免重播旧歌末尾跳歌）。
     */
    @JvmStatic
    fun shouldInterceptLockScreenPlay(playbackState: Int): Boolean =
        playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE

    /**
     * 供 AppViewModel$2.onPlaybackStateChanged(STATE_ENDED) 调用的防跳歌入口。
     */
    @JvmStatic
    fun onPlaybackEnded(viewModel: AppViewModel?) {
        if (viewModel == null) return
        val player = getPlayer(viewModel)
        val currentItem = runCatching { player?.currentMediaItem }.getOrNull()
        val endedMid = extractSongMid(
            currentItem?.mediaId,
            currentItem?.localConfiguration?.customCacheKey,
        )
        val nowPlayingMid = viewModel.nowPlaying?.mid
        val nowMs = System.currentTimeMillis()
        val action = decideEndedAction(
            endedSongMid = endedMid,
            nowPlayingMid = nowPlayingMid,
            currentIndex = viewModel.currentIndex,
            queueSize = viewModel.queue.size,
            lastEndedSongMid = lastEndedMid,
            lastEndedTimeMs = lastEndedAtMs,
            nowMs = nowMs,
        )
        when (action) {
            EndedAction.ADVANCE_NEXT -> {
                lastEndedMid = endedMid ?: nowPlayingMid
                lastEndedAtMs = nowMs
                LockScreenGuard.acquireTransitionWakeLock()
                TrackResolveResilience.logDiag("Gapless", "兜底切歌(STATE_ENDED) -> next()")
                viewModel.next()
            }
            EndedAction.RETRY_CURRENT -> {
                lastEndedMid = endedMid
                lastEndedAtMs = nowMs
                LockScreenGuard.acquireTransitionWakeLock()
                TrackResolveResilience.logDiag(
                    "Gapless",
                    "防跳歌拦截: 旧曲已结束，重试当前曲 idx=${viewModel.currentIndex}",
                )
                invokeResolveAndPlay(viewModel, retry = true)
            }
            EndedAction.STOP_PLAYING -> {
                setPlaying(viewModel, false)
            }
            EndedAction.IGNORE_DUP -> {
                TrackResolveResilience.logDiag("Gapless", "忽略重复 STATE_ENDED: $endedMid")
            }
        }
    }

    /**
     * 供 PlaybackService.QueueForwardingPlayer.play() / setPlayWhenReady(true) 调用：
     * 当锁屏卡片卡在 STATE_ENDED (03:23/03:23) 或 STATE_IDLE 时点 ▶，
     * 拦截并直接重试播放当前 currentIndex（第 3 首），返回 true 表示已接管。
     */
    @JvmStatic
    fun handleLockScreenPlayCommand(player: Player?): Boolean {
        if (player == null) return false
        val state = runCatching { player.playbackState }.getOrDefault(Player.STATE_IDLE)
        if (!shouldInterceptLockScreenPlay(state)) return false

        val vm = attachedViewModel ?: return false
        if (vm.queue.isEmpty() || vm.currentIndex !in vm.queue.indices) return false

        LockScreenGuard.acquireTransitionWakeLock()
        TrackResolveResilience.logDiag(
            "Gapless",
            "锁屏播放键接管(state=$state): 重试当前曲 idx=${vm.currentIndex}",
        )
        runOnMain {
            invokeResolveAndPlay(vm, retry = false)
        }
        return true
    }

    /**
     * 歌曲进入 STATE_READY 后，延迟 2.5 秒触发下一首的后台解析与 ExoPlayer 原生预挂。
     */
    @JvmStatic
    fun schedulePreQueueNext(viewModel: AppViewModel?) {
        if (viewModel == null) return
        val h = mainHandler ?: return
        h.removeCallbacks(preQueueRunnable)
        h.postDelayed(preQueueRunnable, PREQUEUE_DELAY_MS)
    }

    private fun triggerPreQueueNow(viewModel: AppViewModel) {
        val player = getPlayer(viewModel) ?: return
        val queue = viewModel.queue
        val curIdx = viewModel.currentIndex
        if (queue.isEmpty() || curIdx < 0 || curIdx >= queue.lastIndex) return
        val nextIdx = curIdx + 1
        val nextSong = queue.getOrNull(nextIdx) ?: return
        if (nextSong.mid.isBlank() ||
            nextSong.mid.startsWith("local:") ||
            nextSong.mid.startsWith("content:") ||
            nextSong.mid.startsWith("/")
        ) {
            return
        }
        val cred = viewModel.credential ?: return
        if (!cred.isValid) return
        val quality = viewModel.quality

        // 检查 ExoPlayer 队列里是否已经挂好了这首歌
        val alreadyQueued = runCatching {
            val count = player.mediaItemCount
            val curMediaIdx = player.currentMediaItemIndex
            if (count > curMediaIdx + 1) {
                val item = player.getMediaItemAt(curMediaIdx + 1)
                val parsed = parseGaplessMediaId(item.mediaId)
                parsed != null && parsed.first == nextIdx && parsed.second == nextSong.mid
            } else {
                false
            }
        }.getOrDefault(false)
        if (alreadyQueued) return

        val key = "${curIdx}->${nextIdx}:${nextSong.mid}:${quality.name}"
        if (key == lastPreQueuedKey) return
        lastPreQueuedKey = key

        val seq = preQueueSeq.incrementAndGet()
        val api = getApi(viewModel) ?: return

        worker.execute {
            runCatching {
                val stream = resolveNextStream(api, nextSong, quality, cred)
                if (stream == null || stream.url.isBlank()) {
                    if (lastPreQueuedKey == key) lastPreQueuedKey = null
                    return@runCatching
                }
                TrackResolveResilience.putCachedStreamUrl(nextSong.mid, quality, stream)
                runOnMain {
                    if (seq != preQueueSeq.get()) return@runOnMain
                    if (viewModel.currentIndex != curIdx) return@runOnMain
                    if (viewModel.queue.getOrNull(nextIdx)?.mid != nextSong.mid) return@runOnMain
                    enqueueNextMediaItemOnMain(player, nextIdx, nextSong, stream)
                }
            }.onFailure { err ->
                if (lastPreQueuedKey == key) lastPreQueuedKey = null
                TrackResolveResilience.logDiag(
                    "Gapless",
                    "预挂下一首失败(${nextSong.title}): ${err.message?.take(60)}",
                )
            }
        }
    }

    private fun enqueueNextMediaItemOnMain(
        player: ExoPlayer,
        nextIdx: Int,
        nextSong: Song,
        stream: StreamUrl,
    ) {
        runCatching {
            val curMediaIdx = player.currentMediaItemIndex
            val count = player.mediaItemCount
            if (count <= 0 || curMediaIdx < 0) return
            // 移除可能残留的旧预挂项（只保留当前正在播放的项）
            for (i in count - 1 downTo curMediaIdx + 1) {
                player.removeMediaItem(i)
            }
            val nextItem = MediaItem.Builder()
                .setMediaId(buildGaplessMediaId(nextIdx, nextSong.mid))
                .setUri(stream.url)
                .setCustomCacheKey("${nextSong.mid}_${stream.quality.name}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(nextSong.title)
                        .setArtist("${nextSong.title} · ${nextSong.artist}")
                        .setAlbumTitle(nextSong.albumName)
                        .setArtworkUri(nextSong.artwork?.let { runCatching { Uri.parse(it) }.getOrNull() })
                        .build(),
                )
                .build()
            player.addMediaItem(nextItem)
            TrackResolveResilience.logDiag(
                "Gapless",
                "已预挂下一首到原生队列: 《${nextSong.title}》(${stream.quality.name})",
            )
        }
    }

    private fun handleAutoTransition(viewModel: AppViewModel, mediaItem: MediaItem) {
        val parsed = parseGaplessMediaId(mediaItem.mediaId) ?: return
        val (targetIdx, targetMid) = parsed
        val song = viewModel.queue.getOrNull(targetIdx) ?: return
        if (song.mid != targetMid) return

        // 已经无缝滑入下一首：同步 ViewModel 状态、触发歌词并发拉取、清理旧队首、预挂再下一首
        lastPreQueuedKey = null
        lastEndedMid = null
        LockScreenGuard.acquireTransitionWakeLock()

        setCurrentIndex(viewModel, targetIdx)
        setNowPlaying(viewModel, song)
        setPlaybackError(viewModel, null)
        setLyric(viewModel, null)
        setQrcLines(viewModel, emptyList())
        if (song.durationMs > 0L) {
            setDurationMs(viewModel, song.durationMs)
        }
        viewModel.credential?.let { cred ->
            runCatching { LyricFastLoader.startParallelFetch(viewModel, song, cred) }
        }
        invokeOptionalStatic("com.neomusic.qq.ui.SmartRadio", "onTrackChanged", viewModel)
        invokeOptionalStatic("com.neomusic.qq.ui.RecentPlays", "recordPlay", viewModel)
        invokeLoadAmbientPalette(viewModel, song.artwork)

        // 清理已播完的旧队首，并确保音量归满
        val player = getPlayer(viewModel)
        if (player != null) {
            runCatching {
                if (player.volume < 0.99f) player.volume = 1.0f
                val curMediaIdx = player.currentMediaItemIndex
                if (curMediaIdx > 0) {
                    player.removeMediaItems(0, curMediaIdx)
                }
            }
        }

        TrackResolveResilience.logDiag("Gapless", "锁屏原生无缝切歌成功 -> 《${song.title}》(idx=$targetIdx)")
        schedulePreQueueNext(viewModel)
    }

    private fun resolveNextStream(
        api: QQMusicApi,
        song: Song,
        quality: Quality,
        cred: QQCredential,
    ): StreamUrl? {
        // 1. 优先命中内存预解析缓存
        TrackResolveResilience.getCachedStreamUrl(song.mid, quality)?.let { return it }
        // 2. 优先调用 APK 内的 BatchVkeyHelper.resolveSync（含本地完整缓存 0ms 命中与连接池容灾）
        val viaBatch = runCatching {
            val cls = Class.forName("com.neomusic.qq.ui.BatchVkeyHelper")
            val m = cls.getMethod(
                "resolveSync",
                QQMusicApi::class.java,
                Song::class.java,
                Quality::class.java,
                QQCredential::class.java,
            )
            m.invoke(null, api, song, quality, cred) as? StreamUrl
        }.getOrNull()
        if (viaBatch != null) return viaBatch
        // 3. 源码编译环境兜底
        return runCatching { runBlocking { api.streamUrl(song, quality, cred) } }.getOrNull()
    }

    // ---- 安全的反射/访问器封装（同时兼容 4.4.7 APK 与源码构建） ----

    private fun getPlayer(vm: AppViewModel): ExoPlayer? = runCatching {
        val f = AppViewModel::class.java.getDeclaredField("player")
        f.isAccessible = true
        f.get(vm) as? ExoPlayer
    }.getOrNull()

    private fun getApi(vm: AppViewModel): QQMusicApi? = runCatching {
        val f = AppViewModel::class.java.getDeclaredField("api")
        f.isAccessible = true
        f.get(vm) as? QQMusicApi
    }.getOrNull()

    private fun setCurrentIndex(vm: AppViewModel, index: Int) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setCurrentIndex", Int::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(vm, index)
        }
    }

    private fun setNowPlaying(vm: AppViewModel, song: Song?) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setNowPlaying", Song::class.java)
            m.isAccessible = true
            m.invoke(vm, song)
        }
    }

    private fun setDurationMs(vm: AppViewModel, durationMs: Long) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setDurationMs", Long::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(vm, durationMs)
        }
    }

    private fun setPlaybackError(vm: AppViewModel, error: String?) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setPlaybackError", String::class.java)
            m.isAccessible = true
            m.invoke(vm, error)
        }
    }

    private fun setPlaying(vm: AppViewModel, playing: Boolean) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setPlaying", Boolean::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(vm, playing)
        }
    }

    private fun setLyric(vm: AppViewModel, lyric: com.neomusic.qq.data.qq.Lyric?) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setLyric", com.neomusic.qq.data.qq.Lyric::class.java)
            m.isAccessible = true
            m.invoke(vm, lyric)
        }
    }

    private fun setQrcLines(vm: AppViewModel, lines: List<Any>) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setQrcLines", List::class.java)
            m.isAccessible = true
            m.invoke(vm, lines)
        }
    }

    private fun invokeLoadAmbientPalette(vm: AppViewModel, artwork: String?) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("loadAmbientPalette", String::class.java)
            m.isAccessible = true
            m.invoke(vm, artwork)
        }
    }

    private fun invokeResolveAndPlay(vm: AppViewModel, retry: Boolean) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("resolveAndPlay", Boolean::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(vm, retry)
        }
    }

    private fun invokeOptionalStatic(className: String, methodName: String, vm: AppViewModel) {
        runCatching {
            val cls = Class.forName(className)
            val m = cls.getMethod(methodName, AppViewModel::class.java)
            m.invoke(null, vm)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        val h = mainHandler
        if (h == null || Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            h.post(block)
        }
    }
}
