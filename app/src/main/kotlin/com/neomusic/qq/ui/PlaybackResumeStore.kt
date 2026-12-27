package com.neomusic.qq.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale

data class PlaybackResumeSnapshot(
    val queue: List<Song>,
    val currentIndex: Int,
    val songMid: String,
    val positionMs: Long,
    val durationMs: Long,
    val savedAtMs: Long,
)

/**
 * 划后台/冷启动断点续播引擎：
 * 1. 播放中每 3 秒节流保存、暂停时立即保存、划掉后台任务（PlaybackService.onTaskRemoved）时同步 commit() 落盘，
 *    完整记录当前队列（围绕当前歌曲最多保留 120 首）、currentIndex、songMid 与精确毫秒进度。
 * 2. 下次重新进入软件（冷启动 player 为空）时，自动恢复上次播放歌曲、队列、封面色与上次听到的时间点；
 *    界面进度条直接展示上次停留位置，点击任意播放按钮 ▶ 立即解析并自动 seek 到断点位置接着听。
 * 3. 若用户在恢复后主动切换到其他歌曲，自动清除旧断点，不会错误跳转到新歌中间。
 */
object PlaybackResumeStore {
    private const val PREF_NAME = "ktmusic_playback_resume"
    private const val KEY_SNAPSHOT_JSON = "snapshot_v1"
    private const val SAVE_INTERVAL_MS = 3_000L
    private const val MIN_RESUME_POS_MS = 1_500L
    private const val END_MARGIN_MS = 2_500L
    internal const val MAX_SAVED_QUEUE_SIZE = 120

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var attachedViewModel: AppViewModel? = null

    @Volatile
    private var attachedPlayer: ExoPlayer? = null

    @Volatile
    private var listenerRegistered = false

    @Volatile
    private var lastSavedAtMs: Long = 0L

    @Volatile
    private var lastSavedKey: String? = null

    @Volatile
    private var pendingResumeSongMid: String? = null

    @Volatile
    private var pendingResumePositionMs: Long = 0L

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                applyPendingSeekIfReady()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                val vm = attachedViewModel ?: return
                saveFromViewModel(vm, sync = false, force = true)
            }
        }
    }

    @JvmStatic
    fun attach(viewModel: AppViewModel?, app: Application?) {
        if (viewModel == null || app == null) return
        attachedViewModel = viewModel
        runCatching {
            prefs = app.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        }
        val player = getPlayer(viewModel)
        if (player != null && (!listenerRegistered || attachedPlayer !== player)) {
            attachedPlayer = player
            listenerRegistered = true
            runOnMain {
                runCatching {
                    player.removeListener(playerListener)
                    player.addListener(playerListener)
                }
            }
        }
        runOnMain {
            restoreIfColdStart(viewModel)
        }
    }

    /**
     * 每秒由 ListeningStats.tickRunnable 调用：播放中每 3 秒自动刷新一次断点快照。
     */
    @JvmStatic
    fun onTick(viewModel: AppViewModel?) {
        if (viewModel == null) return
        val player = getPlayer(viewModel) ?: return
        if (player.mediaItemCount <= 0) return
        val song = viewModel.nowPlaying ?: return
        if (song.mid.isBlank()) return
        // 如果用户切了新歌，清理旧断点
        val pendingMid = pendingResumeSongMid
        if (pendingMid != null && pendingMid != song.mid) {
            pendingResumeSongMid = null
            pendingResumePositionMs = 0L
        }
        if (!player.isPlaying) return
        val now = System.currentTimeMillis()
        if (now - lastSavedAtMs >= SAVE_INTERVAL_MS) {
            saveFromViewModel(viewModel, sync = false, force = false)
        }
    }

    /**
     * 软件被划掉后台（PlaybackService.onTaskRemoved）时同步刷盘，防止进程被杀丢进度。
     */
    @JvmStatic
    fun saveNowSync(player: Player?) {
        val vm = attachedViewModel ?: return
        saveFromViewModel(vm, sync = true, force = true, overridePosMs = runCatching { player?.currentPosition }.getOrNull())
    }

    /**
     * 供 AppViewModel.togglePlayPause() 调用：
     * 冷启动恢复后 player 为空（mediaItemCount == 0 / STATE_IDLE），点击播放键 ▶ 直接拉起 resolveAndPlay，
     * 待 STATE_READY 自动 seek 到上次记录的进度接着听。
     */
    @JvmStatic
    fun handleTogglePlayWhenIdle(viewModel: AppViewModel?): Boolean {
        if (viewModel == null) return false
        val player = getPlayer(viewModel) ?: return false
        val itemCount = runCatching { player.mediaItemCount }.getOrDefault(0)
        val state = runCatching { player.playbackState }.getOrDefault(Player.STATE_IDLE)
        if (itemCount > 0 && state != Player.STATE_IDLE) return false
        if (viewModel.nowPlaying == null || viewModel.queue.isEmpty()) return false
        if (viewModel.currentIndex !in viewModel.queue.indices) return false

        LockScreenGuard.acquireTransitionWakeLock()
        TrackResolveResilience.logDiag(
            "Resume",
            "断点续播启动: 《${viewModel.nowPlaying?.title}》 @ ${formatMmSs(pendingResumePositionMs)}",
        )
        invokeResolveAndPlay(viewModel, retry = false)
        return true
    }

    /**
     * 供进度条轮询使用：冷启动尚未开播时展示上次保存的进度，而不是被 0ms 覆盖。
     */
    @JvmStatic
    fun resolveDisplayPosition(rawPosMs: Long, player: ExoPlayer?): Long {
        if (rawPosMs > 0L) return rawPosMs
        val pendingPos = pendingResumePositionMs
        val pendingMid = pendingResumeSongMid
        if (pendingPos <= 0L || pendingMid.isNullOrBlank()) return rawPosMs
        val itemCount = runCatching { player?.mediaItemCount ?: 0 }.getOrDefault(0)
        if (itemCount > 0) return rawPosMs
        val curMid = attachedViewModel?.nowPlaying?.mid
        return if (curMid == pendingMid) pendingPos else rawPosMs
    }

    private fun restoreIfColdStart(viewModel: AppViewModel) {
        val player = getPlayer(viewModel)
        val hasActiveMedia = runCatching { (player?.mediaItemCount ?: 0) > 0 }.getOrDefault(false)
        if (hasActiveMedia || viewModel.nowPlaying != null) return

        val raw = runCatching { prefs?.getString(KEY_SNAPSHOT_JSON, null) }.getOrNull() ?: return
        val snapshot = deserialize(raw) ?: return
        if (snapshot.queue.isEmpty() || snapshot.currentIndex !in snapshot.queue.indices) return
        val song = snapshot.queue[snapshot.currentIndex]
        if (song.mid.isBlank()) return

        val resumePos = clampResumePosition(snapshot.positionMs, snapshot.durationMs.takeIf { it > 0L } ?: song.durationMs)
        pendingResumeSongMid = song.mid
        pendingResumePositionMs = resumePos

        setQueue(viewModel, snapshot.queue)
        setCurrentIndex(viewModel, snapshot.currentIndex)
        setNowPlaying(viewModel, song)
        val displayDur = snapshot.durationMs.takeIf { it > 0L } ?: song.durationMs
        if (displayDur > 0L) setDurationMs(viewModel, displayDur)
        if (resumePos > 0L) setPositionMs(viewModel, resumePos)
        invokeLoadAmbientPalette(viewModel, song.artwork)
        viewModel.credential?.let { cred ->
            if (cred.isValid) {
                runCatching { LyricFastLoader.startParallelFetch(viewModel, song, cred) }
            }
        }
        TrackResolveResilience.logDiag(
            "Resume",
            "冷启动已恢复上次播放: 《${song.title}》 @ ${formatMmSs(resumePos)} (队列 ${snapshot.queue.size} 首)",
        )
    }

    private fun applyPendingSeekIfReady() {
        val targetMid = pendingResumeSongMid ?: return
        val targetPos = pendingResumePositionMs
        pendingResumeSongMid = null
        pendingResumePositionMs = 0L

        val vm = attachedViewModel ?: return
        val player = getPlayer(vm) ?: return
        val curSong = vm.nowPlaying ?: return
        if (curSong.mid != targetMid) return
        if (targetPos < MIN_RESUME_POS_MS) return

        val dur = runCatching { player.duration }.getOrDefault(0L)
            .takeIf { it > 0L } ?: curSong.durationMs
        val clamped = clampResumePosition(targetPos, dur)
        if (clamped >= MIN_RESUME_POS_MS) {
            runCatching {
                player.seekTo(clamped)
                setPositionMs(vm, clamped)
            }
            TrackResolveResilience.logDiag(
                "Resume",
                "已定位到上次断点: 《${curSong.title}》 @ ${formatMmSs(clamped)}",
            )
        }
    }

    private fun saveFromViewModel(
        viewModel: AppViewModel,
        sync: Boolean,
        force: Boolean,
        overridePosMs: Long? = null,
    ) {
        val sp = prefs ?: return
        val song = viewModel.nowPlaying ?: return
        if (song.mid.isBlank() ||
            song.mid.startsWith("local:") ||
            song.mid.startsWith("content:") ||
            song.mid.startsWith("/")
        ) {
            return
        }
        val queue = viewModel.queue
        val curIdx = viewModel.currentIndex
        if (queue.isEmpty() || curIdx !in queue.indices) return

        val player = getPlayer(viewModel)
        val rawPos = overridePosMs
            ?: runCatching { player?.currentPosition }.getOrNull()
            ?: viewModel.positionMs
        val pos = rawPos.coerceAtLeast(0L)
        val dur = runCatching { player?.duration }.getOrNull()
            ?.takeIf { it > 0L }
            ?: viewModel.durationMs.takeIf { it > 0L }
            ?: song.durationMs

        val (slicedQueue, slicedIndex) = sliceQueueWindow(queue, curIdx, MAX_SAVED_QUEUE_SIZE)
        val savePos = clampResumePosition(pos, dur)
        val dedupKey = "${song.mid}:${savePos / 1000L}:${slicedQueue.size}"
        if (!force && dedupKey == lastSavedKey) return

        val snapshot = PlaybackResumeSnapshot(
            queue = slicedQueue,
            currentIndex = slicedIndex,
            songMid = song.mid,
            positionMs = savePos,
            durationMs = dur,
            savedAtMs = System.currentTimeMillis(),
        )
        val encoded = serialize(snapshot)
        lastSavedAtMs = snapshot.savedAtMs
        lastSavedKey = dedupKey
        runCatching {
            val editor = sp.edit().putString(KEY_SNAPSHOT_JSON, encoded)
            if (sync) editor.commit() else editor.apply()
        }
    }

    @JvmStatic
    fun clampResumePosition(positionMs: Long, durationMs: Long): Long {
        if (positionMs < MIN_RESUME_POS_MS) return 0L
        if (durationMs > END_MARGIN_MS + MIN_RESUME_POS_MS) {
            val maxPos = durationMs - END_MARGIN_MS
            if (positionMs >= maxPos) return 0L
            return positionMs.coerceIn(0L, maxPos)
        }
        return positionMs.coerceAtLeast(0L)
    }

    @JvmStatic
    fun sliceQueueWindow(
        queue: List<Song>,
        currentIndex: Int,
        maxSize: Int = MAX_SAVED_QUEUE_SIZE,
    ): Pair<List<Song>, Int> {
        if (queue.isEmpty()) return emptyList<Song>() to 0
        val safeIdx = currentIndex.coerceIn(0, queue.lastIndex)
        if (queue.size <= maxSize) return queue to safeIdx
        val half = maxSize / 2
        var start = (safeIdx - half).coerceAtLeast(0)
        var end = start + maxSize
        if (end > queue.size) {
            end = queue.size
            start = (end - maxSize).coerceAtLeast(0)
        }
        return queue.subList(start, end) to (safeIdx - start)
    }

    @JvmStatic
    fun serialize(snapshot: PlaybackResumeSnapshot): String {
        val root = buildJsonObject {
            put("currentIndex", snapshot.currentIndex)
            put("songMid", snapshot.songMid)
            put("positionMs", snapshot.positionMs)
            put("durationMs", snapshot.durationMs)
            put("savedAtMs", snapshot.savedAtMs)
            put(
                "queue",
                buildJsonArray {
                    for (s in snapshot.queue) {
                        add(
                            buildJsonObject {
                                put("id", s.id)
                                put("mid", s.mid)
                                put("title", s.title)
                                put("subtitle", s.subtitle)
                                put("albumId", s.albumId)
                                if (!s.albumMid.isNullOrEmpty()) put("albumMid", s.albumMid)
                                put("albumName", s.albumName)
                                put("durationMs", s.durationMs)
                                if (!s.mediaMid.isNullOrEmpty()) put("mediaMid", s.mediaMid)
                                put(
                                    "artists",
                                    buildJsonArray {
                                        for (a in s.artists) {
                                            add(
                                                buildJsonObject {
                                                    put("id", a.id)
                                                    if (!a.mid.isNullOrEmpty()) put("mid", a.mid)
                                                    put("name", a.name)
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }
        return root.toString()
    }

    @JvmStatic
    fun deserialize(raw: String?): PlaybackResumeSnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val idx = root["currentIndex"]?.jsonPrimitive?.intOrNull ?: return null
            val songMid = root["songMid"]?.jsonPrimitive?.content.orEmpty()
            val pos = root["positionMs"]?.jsonPrimitive?.longOrNull ?: 0L
            val dur = root["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L
            val savedAt = root["savedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L
            val qArr = root["queue"]?.jsonArray ?: return null
            val songs = ArrayList<Song>(qArr.size)
            for (el in qArr) {
                val obj = el as? JsonObject ?: continue
                val id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L
                val mid = obj["mid"]?.jsonPrimitive?.content.orEmpty()
                val title = obj["title"]?.jsonPrimitive?.content.orEmpty()
                if (mid.isBlank() || title.isBlank()) continue
                val artistsArr = obj["artists"]?.jsonArray
                val artists = ArrayList<ArtistRef>()
                if (artistsArr != null) {
                    for (aEl in artistsArr) {
                        val aObj = aEl as? JsonObject ?: continue
                        artists.add(
                            ArtistRef(
                                id = aObj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                                mid = aObj["mid"]?.jsonPrimitive?.content,
                                name = aObj["name"]?.jsonPrimitive?.content.orEmpty(),
                            ),
                        )
                    }
                }
                songs.add(
                    Song(
                        id = id,
                        mid = mid,
                        title = title,
                        subtitle = obj["subtitle"]?.jsonPrimitive?.content.orEmpty(),
                        artists = artists,
                        albumId = obj["albumId"]?.jsonPrimitive?.longOrNull ?: 0L,
                        albumMid = obj["albumMid"]?.jsonPrimitive?.content,
                        albumName = obj["albumName"]?.jsonPrimitive?.content.orEmpty(),
                        durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        mediaMid = obj["mediaMid"]?.jsonPrimitive?.content,
                    ),
                )
            }
            if (songs.isEmpty() || idx !in songs.indices) return null
            PlaybackResumeSnapshot(
                queue = songs,
                currentIndex = idx,
                songMid = songMid.ifBlank { songs[idx].mid },
                positionMs = pos.coerceAtLeast(0L),
                durationMs = dur.coerceAtLeast(0L),
                savedAtMs = savedAt,
            )
        }.getOrNull()
    }

    private fun formatMmSs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
    }

    // ---- 反射封装（兼容 APK 基座与源码构建） ----

    private fun getPlayer(vm: AppViewModel): ExoPlayer? = runCatching {
        val f = AppViewModel::class.java.getDeclaredField("player")
        f.isAccessible = true
        f.get(vm) as? ExoPlayer
    }.getOrNull()

    private fun setQueue(vm: AppViewModel, queue: List<Song>) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setQueue", List::class.java)
            m.isAccessible = true
            m.invoke(vm, queue)
        }
    }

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

    private fun setPositionMs(vm: AppViewModel, positionMs: Long) {
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setPositionMs", Long::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(vm, positionMs)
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

    private fun runOnMain(block: () -> Unit) {
        val h = mainHandler
        if (h == null || Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            h.post(block)
        }
    }
}
