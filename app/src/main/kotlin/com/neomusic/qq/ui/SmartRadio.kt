package com.neomusic.qq.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.MusicSourceConfig
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.Song
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Random
import org.json.JSONObject

/**
 * 个性电台（Smart Radio）核心引擎：
 * 1. 远端召回：通过 [MusicSourceConfig] 注入的自定义电台接口或 RPC 端点拉取候选曲目；
 *    未配置远端音源或召回不足时，自动混入主线程快照的本地候选池（每日推荐 / 我喜欢 / 新歌 / 推荐）。
 * 2. 本地轻量重排与隐式反馈：
 *    - 150 首滑动窗口去重（LinkedHashSet）；
 *    - 歌手偏好分 [-15, +30]：早跳（总时长 >40s 且 <25s 切歌）-3、完播（>=75%）+4、红心收藏 +5；
 *    - 贪心重排（70/30 探索扰动 `artistScore + rng.nextInt(8)`）+ 歌手防扎堆（最近 3 首同歌手 -12）；
 * 3. 主页预拉封面与秒播：
 *    - 进入主页时后台预拉首批电台曲目，自动更新 [previewArtworkState] 展示电台首曲封面；
 *    - 点击「个性电台」直接消费预拉队列实现 0ms 秒播，剩余 <= 3 首时自动后台无缝续播。
 */
object SmartRadio {

    private const val DEDUP_WINDOW = 150
    private const val BATCH_SIZE = 10
    private const val REFILL_THRESHOLD = 3
    private const val RECENT_ARTIST_WINDOW = 3

    @Volatile
    var radioActive: Boolean = false

    @Volatile
    var inRadioStart: Boolean = false

    @Volatile
    var loading: Boolean = false

    @Volatile
    var prefetching: Boolean = false

    @Volatile
    var prefetchAttempted: Boolean = false

    @Volatile
    private var prefetchedBatch: ArrayList<Song>? = null

    private val seenMids = LinkedHashSet<String>()
    private val activeRadioIds = HashSet<Long>()
    private val activeRadioMids = HashSet<String>()
    private val artistScores = HashMap<String, Int>()
    private val recentArtists = ArrayList<String>()
    private val rng = Random()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 主页电台卡片的动态封面状态（自动驱动 Compose 重组）。 */
    val previewArtworkState: MutableState<String?> = mutableStateOf(null)

    fun getPreviewArtwork(): String? = runCatching { previewArtworkState.value }.getOrNull()

    fun setPreviewArtwork(url: String?) {
        if (url.isNullOrEmpty()) return
        runCatching { previewArtworkState.value = url }
    }

    /** 进入主页时触发一次后台预拉，获取电台首批歌曲与封面。 */
    fun prefetchIfNeeded(vm: AppViewModel?) {
        if (vm == null || prefetchAttempted || prefetching || prefetchedBatch != null) return
        prefetchAttempted = true
        prefetching = true
        val cred = runCatching { vm.credential }.getOrNull()
        Thread {
            try {
                val raw = fetchRemoteRadio(cred, firstPlay = true)
                if (raw.isEmpty()) {
                    prefetching = false
                    return@Thread
                }
                val batch = rerankBatch(raw, BATCH_SIZE)
                if (batch.isEmpty()) {
                    prefetching = false
                    return@Thread
                }
                val firstArt = batch.firstOrNull { !it.artwork.isNullOrEmpty() }?.artwork
                mainHandler.post {
                    prefetching = false
                    prefetchedBatch = batch
                    setPreviewArtwork(firstArt)
                }
            } catch (_: Throwable) {
                prefetching = false
            }
        }.start()
    }

    /** 点击「个性电台」入口：若有预拉队列则直接秒播，否则后台拉取后播放。 */
    fun startRadio(vm: AppViewModel?) {
        if (vm == null) return
        runCatching {
            val ready = prefetchedBatch
            if (!ready.isNullOrEmpty()) {
                prefetchedBatch = null
                recordRadioBatch(ready, replace = true)
                inRadioStart = true
                radioActive = true
                vm.play(ready, 0)
                inRadioStart = false
                return
            }
            if (loading) return
            loading = true
            // 注意：不要在拉取完成前提前置 radioActive = true，
            // 否则当前正在播放的非电台歌曲触发切歌回调时会污染个性电台封面。
            launchFetch(vm, append = false)
        }.onFailure {
            inRadioStart = false
            loading = false
        }
    }

    /** 用户手动从非电台入口播放歌曲时自动退出电台续播模式。 */
    fun onExternalPlay() {
        if (!inRadioStart) {
            radioActive = false
            synchronized(activeRadioIds) {
                activeRadioIds.clear()
                activeRadioMids.clear()
            }
        }
    }

    internal fun recordRadioBatch(songs: List<Song>, replace: Boolean) {
        synchronized(activeRadioIds) {
            if (replace) {
                activeRadioIds.clear()
                activeRadioMids.clear()
            }
            for (s in songs) {
                if (s.id != 0L) activeRadioIds.add(s.id)
                if (s.mid.isNotEmpty()) activeRadioMids.add(s.mid)
            }
        }
        if (replace) {
            val firstArt = songs.firstOrNull { !it.artwork.isNullOrEmpty() }?.artwork
            setPreviewArtwork(firstArt)
        }
    }

    internal fun isRadioSong(song: Song?): Boolean {
        if (song == null) return false
        synchronized(activeRadioIds) {
            return (song.id != 0L && song.id in activeRadioIds) ||
                (song.mid.isNotEmpty() && song.mid in activeRadioMids)
        }
    }

    /** 红心收藏隐式正反馈：歌手偏好分 +5。 */
    fun onUserLiked(song: Song?) {
        runCatching { adjustArtistScore(primaryArtist(song), +5) }
    }

    /** 切歌隐式反馈：早跳 -3，完播 (>=75%) +4。 */
    fun onUserSkip(vm: AppViewModel?) {
        if (vm == null) return
        runCatching {
            val song = vm.nowPlaying ?: return
            val pos = vm.positionMs
            val dur = vm.durationMs
            val artist = primaryArtist(song)
            if (dur > 40_000L && pos < 25_000L) {
                adjustArtistScore(artist, -3)
            } else if (dur > 0L && pos * 4L >= dur * 3L) {
                adjustArtistScore(artist, +4)
            }
        }
    }

    /** 切歌时记录去重窗口、同步封面，并在剩余曲目 <= 3 时自动续播。 */
    fun onTrackChanged(vm: AppViewModel?) {
        if (vm == null) return
        runCatching {
            val song = vm.nowPlaying
            if (song != null) {
                if (song.mid.isNotEmpty()) {
                    synchronized(seenMids) {
                        seenMids.add(song.mid)
                        if (seenMids.size > DEDUP_WINDOW) {
                            val it = seenMids.iterator()
                            if (it.hasNext()) {
                                it.next()
                                it.remove()
                            }
                        }
                    }
                }
                val artist = primaryArtist(song)
                if (artist.isNotEmpty()) {
                    synchronized(recentArtists) {
                        recentArtists.add(artist)
                        if (recentArtists.size > RECENT_ARTIST_WINDOW) {
                            recentArtists.removeAt(0)
                        }
                    }
                }
                if (radioActive && !inRadioStart && isRadioSong(song)) {
                    setPreviewArtwork(song.artwork)
                }
            }

            if (!radioActive || loading) return
            val queue = vm.queue
            val remaining = queue.size - vm.currentIndex - 1
            if (remaining <= REFILL_THRESHOLD) {
                loading = true
                launchFetch(vm, append = true)
            }
        }
    }

    private fun launchFetch(vm: AppViewModel, append: Boolean) {
        val cred = runCatching { vm.credential }.getOrNull()
        val fallback = snapshotFallback(vm)
        Thread {
            try {
                val pool = ArrayList<Song>()
                pool.addAll(fetchRemoteRadio(cred, firstPlay = !append))
                if (pool.size <= 6) {
                    pool.addAll(fetchRemoteRadio(cred, firstPlay = false))
                }
                if (pool.size <= 5) {
                    pool.addAll(fallback)
                }
                var batch = rerankBatch(pool, BATCH_SIZE)
                if (batch.isEmpty() && pool.isNotEmpty()) {
                    synchronized(seenMids) { seenMids.clear() }
                    batch = rerankBatch(pool, BATCH_SIZE)
                }
                if (batch.isEmpty()) {
                    loading = false
                    return@Thread
                }
                mainHandler.post {
                    try {
                        loading = false
                        if (append) {
                            if (radioActive) {
                                recordRadioBatch(batch, replace = false)
                                vm.appendRadioQueue(batch)
                            }
                        } else {
                            recordRadioBatch(batch, replace = true)
                            inRadioStart = true
                            radioActive = true
                            vm.play(batch, 0)
                            inRadioStart = false
                        }
                    } catch (_: Throwable) {
                        inRadioStart = false
                        loading = false
                    }
                }
            } catch (_: Throwable) {
                loading = false
            }
        }.start()
    }

    private fun snapshotFallback(vm: AppViewModel): ArrayList<Song> {
        val out = ArrayList<Song>()
        runCatching { out.addAll(vm.dailySongs) }
        runCatching { out.addAll(vm.likedSongs) }
        runCatching { out.addAll(vm.newSongs) }
        return out
    }

    private fun primaryArtist(song: Song?): String =
        song?.artists?.firstOrNull()?.name.orEmpty()

    private fun adjustArtistScore(artist: String, delta: Int) {
        if (artist.isEmpty()) return
        synchronized(artistScores) {
            val cur = artistScores[artist] ?: 0
            artistScores[artist] = (cur + delta).coerceIn(-15, 30)
        }
    }

    /** 通过 [MusicSourceConfig] 注入的回调或 RPC 端点拉取远端电台候选。 */
    private fun fetchRemoteRadio(cred: QQCredential?, firstPlay: Boolean): ArrayList<Song> {
        val out = ArrayList<Song>()
        val customFetcher = MusicSourceConfig.radioTrackFetcher
        if (customFetcher != null) {
            runCatching { out.addAll(customFetcher(cred, firstPlay)) }
            return out
        }

        val endpoint = MusicSourceConfig.rpcEndpointUrl.trim()
        val module = MusicSourceConfig.radioRpcModule.trim()
        val method = MusicSourceConfig.radioRpcMethod.trim()
        if (endpoint.isEmpty() || module.isEmpty() || method.isEmpty()) {
            return out
        }

        runCatching {
            val uin = cred?.uin?.takeIf { it.isNotEmpty() } ?: "0"
            val fp = if (firstPlay) 1 else 0
            val body = """{"comm":{"ct":24,"cv":0,"uin":"$uin"},"req":{"module":"$module","method":"$method","param":{"id":${MusicSourceConfig.radioDefaultId},"firstplay":$fp,"num":$BATCH_SIZE,"from":0,"scene":0,"song_ids":[]}}}"""

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", MusicSourceConfig.userAgent)
                if (MusicSourceConfig.referer.isNotEmpty()) {
                    setRequestProperty("Referer", MusicSourceConfig.referer)
                }
                if (MusicSourceConfig.origin.isNotEmpty()) {
                    setRequestProperty("Origin", MusicSourceConfig.origin)
                }
                val cookie = cred?.cookie.orEmpty()
                if (cookie.isNotEmpty()) {
                    setRequestProperty("Cookie", cookie)
                }
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) return out
            val text = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val tracks = JSONObject(text)
                .optJSONObject("req")
                ?.optJSONObject("data")
                ?.optJSONArray("tracks")
                ?: return out
            for (i in 0 until tracks.length()) {
                parseTrack(tracks.optJSONObject(i))?.let { out.add(it) }
            }
        }
        return out
    }

    private fun parseTrack(obj: JSONObject?): Song? {
        if (obj == null) return null
        return runCatching {
            val id = obj.optLong("id")
            val mid = obj.optString("mid", "")
            if (mid.isEmpty()) return null
            val title = obj.optString("name", "").ifEmpty { obj.optString("title", "") }
            if (title.isEmpty()) return null
            val subtitle = obj.optString("subtitle", "")
            val singers = ArrayList<ArtistRef>()
            val sArr = obj.optJSONArray("singer")
            if (sArr != null) {
                for (i in 0 until sArr.length()) {
                    val s = sArr.optJSONObject(i) ?: continue
                    singers.add(
                        ArtistRef(
                            id = s.optLong("id"),
                            mid = s.optString("mid", ""),
                            name = s.optString("name", ""),
                            artwork = null,
                        ),
                    )
                }
            }
            val album = obj.optJSONObject("album")
            val albumId = album?.optLong("id") ?: 0L
            val albumMid = album?.optString("mid", "").orEmpty()
            val albumName = album?.optString("name", "").orEmpty()
            val durationMs = obj.optLong("interval") * 1000L
            val mediaMid = obj.optJSONObject("file")?.optString("media_mid", "").orEmpty().ifEmpty { mid }
            Song(
                id = id,
                mid = mid,
                title = title,
                subtitle = subtitle,
                artists = singers,
                albumId = albumId,
                albumMid = albumMid,
                albumName = albumName,
                durationMs = durationMs,
                mediaMid = mediaMid,
                unavailable = false,
            )
        }.getOrNull()
    }

    /** 本地轻量贪心重排：去重 + 歌手偏好分 + 随机探索 + 歌手防扎堆。 */
    internal fun rerankBatch(candidates: List<Song>, maxCount: Int): ArrayList<Song> {
        val result = ArrayList<Song>()
        val pool = ArrayList<Song>()
        val batchSeen = HashSet<String>()

        synchronized(seenMids) {
            for (song in candidates) {
                val mid = song.mid
                if (mid.isEmpty() || seenMids.contains(mid) || !batchSeen.add(mid)) continue
                pool.add(song)
            }
        }

        while (result.size < maxCount && pool.isNotEmpty()) {
            var bestIdx = 0
            var bestScore = Int.MIN_VALUE
            for (i in pool.indices) {
                val artist = primaryArtist(pool[i])
                val base = synchronized(artistScores) { artistScores[artist] ?: 0 }
                var score = base + rng.nextInt(8)
                val clustered = synchronized(recentArtists) { recentArtists.contains(artist) }
                if (clustered) score -= 12
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
            val picked = pool.removeAt(bestIdx)
            result.add(picked)
            synchronized(seenMids) { seenMids.add(picked.mid) }
            val artist = primaryArtist(picked)
            if (artist.isNotEmpty()) {
                synchronized(recentArtists) {
                    recentArtists.add(artist)
                    if (recentArtists.size > RECENT_ARTIST_WINDOW) {
                        recentArtists.removeAt(0)
                    }
                }
            }
        }
        return result
    }
}
