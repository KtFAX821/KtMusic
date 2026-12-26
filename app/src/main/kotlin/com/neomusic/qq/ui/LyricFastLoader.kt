package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.Lyric
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.QQMusicApi
import com.neomusic.qq.data.qq.QrcLine
import com.neomusic.qq.data.qq.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 歌词并行预取与内存 LRU 缓存器：
 * 解决原先必须等 `api.streamUrl()` -> `player.play()` -> `api.lyric()` -> `api.qrcLyric()`
 * 四步完全串行导致“歌已经放了好几秒，歌词界面还一片空白”的问题。
 *
 * 1. 切歌瞬间（与音频流 URL 解析完全并行）立刻启动 LRC + QRC 并发请求；
 * 2. 命中内存 LRU 缓存（最多 120 首）时 0ms 即刻上屏；
 * 3. LRC / QRC 各自独立回填，谁先返回先显示，弱网失败自动重试一次。
 */
object LyricFastLoader {
    private const val MAX_CACHE_SIZE = 120
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class CachedEntry(
        val lyric: Lyric?,
        val qrcLines: List<QrcLine>,
    )

    private val cache = object : LinkedHashMap<String, CachedEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean {
            return size > MAX_CACHE_SIZE
        }
    }

    @Volatile
    private var activeJob: Job? = null

    @JvmStatic
    fun startParallelFetch(vm: AppViewModel?, song: Song?, cred: QQCredential?) {
        if (vm == null || song == null || cred == null) return
        val mid = song.mid
        if (mid.isBlank() || mid.startsWith("local:") || mid.startsWith("content:") || mid.startsWith("/")) {
            return
        }

        // 1. 命中内存缓存：0ms 立即显示，无需等网络
        val cached = synchronized(cache) { cache[mid] }
        if (cached != null) {
            if (cached.lyric != null) applyLyric(vm, mid, cached.lyric)
            if (cached.qrcLines.isNotEmpty()) applyQrcLines(vm, mid, cached.qrcLines)
            // 如果两者都有数据，直接返回；否则后台补拉缺失项
            if (cached.lyric != null && cached.qrcLines.isNotEmpty()) return
        }

        val api = extractApi(vm) ?: return
        activeJob?.cancel()
        activeJob = scope.launch {
            // LRC 与 QRC 彻底并行，互不阻塞，且与音频流 streamUrl() 同时起飞
            val lrcJob = launch {
                val fetched = fetchWithRetry { api.lyric(mid, cred) }
                if (fetched != null) {
                    updateCache(mid, lyric = fetched)
                    withContext(Dispatchers.Main.immediate) {
                        applyLyric(vm, mid, fetched)
                    }
                }
            }
            val qrcJob = launch {
                val fetched = fetchWithRetry {
                    api.qrcLyric(song, cred).takeIf { it.isNotEmpty() }
                }
                if (!fetched.isNullOrEmpty()) {
                    updateCache(mid, qrcLines = fetched)
                    withContext(Dispatchers.Main.immediate) {
                        applyQrcLines(vm, mid, fetched)
                    }
                }
            }
            lrcJob.join()
            qrcJob.join()
        }
    }

    private suspend fun <T> fetchWithRetry(block: suspend () -> T?): T? {
        val first = runCatching { block() }.getOrNull()
        if (first != null) return first
        delay(350)
        return runCatching { block() }.getOrNull()
    }

    private fun updateCache(mid: String, lyric: Lyric? = null, qrcLines: List<QrcLine>? = null) {
        synchronized(cache) {
            val prev = cache[mid]
            cache[mid] = CachedEntry(
                lyric = lyric ?: prev?.lyric,
                qrcLines = qrcLines ?: prev?.qrcLines.orEmpty(),
            )
        }
    }

    private fun extractApi(vm: AppViewModel): QQMusicApi? {
        return runCatching {
            val field = AppViewModel::class.java.getDeclaredField("api")
            field.isAccessible = true
            field.get(vm) as? QQMusicApi
        }.getOrNull()
    }

    private fun applyLyric(vm: AppViewModel, expectedMid: String, value: Lyric) {
        if (vm.nowPlaying?.mid != expectedMid) return
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setLyric", Lyric::class.java)
            m.isAccessible = true
            m.invoke(vm, value)
        }.onFailure {
            runCatching {
                val m = AppViewModel::class.java.getDeclaredMethod(
                    "access\$setLyric",
                    AppViewModel::class.java,
                    Lyric::class.java,
                )
                m.isAccessible = true
                m.invoke(null, vm, value)
            }
        }
    }

    private fun applyQrcLines(vm: AppViewModel, expectedMid: String, value: List<QrcLine>) {
        if (vm.nowPlaying?.mid != expectedMid) return
        runCatching {
            val m = AppViewModel::class.java.getDeclaredMethod("setQrcLines", List::class.java)
            m.isAccessible = true
            m.invoke(vm, value)
        }.onFailure {
            runCatching {
                val m = AppViewModel::class.java.getDeclaredMethod(
                    "access\$setQrcLines",
                    AppViewModel::class.java,
                    List::class.java,
                )
                m.isAccessible = true
                m.invoke(null, vm, value)
            }
        }
    }
}
