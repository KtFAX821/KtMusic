package com.neomusic.qq.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.Song
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class CloudRecentSyncStatus(
    val enabled: Boolean = true,
    val syncing: Boolean = false,
    val totalPulledCount: Int = 0,
    val lastPulledCount: Int = 0,
    val lastSongTitle: String? = null,
    val lastSyncTimeText: String? = null,
    val lastError: String? = null,
)

data class CloudRecentMergePlan(
    val newlyAddedSongs: List<Song>,
    val mergedRecentList: List<Song>,
    val changed: Boolean,
    val nextWatermarkSec: Long,
    val nextWatermarkMids: Set<String>,
)

/**
 * QQ 音乐云端「最近播放」增量同步器：
 * - 定期（或手动点击时）拉取 `PlayRecentlyRead.GetPlayRecentlyInfo`。
 * - 检测到云端有新增记录（`lastTimeSec > lastSyncedCloudTimeSec`，或首次同步中本地尚未收录的曲目）时，
 *   将其增量合并到本地 `RecentPlays`（「最近播放」列表顶部并去重持久化到 `recent_plays.json`）。
 * - **严格红线**：绝不调用或修改 `ListeningStats`（「听歌数据」仅统计在手机端 KtMusic 内真实播放的时长与次数）。
 */
object CloudRecentSync {
    internal const val MAX_RECENT = 2500
    internal const val DEFAULT_PULL_LIMIT = 30
    internal const val AUTO_SYNC_INTERVAL_MS = 3L * 60L * 1000L

    private const val PREF_NAME = "ktmusic_cloud_recent_sync"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_WATERMARK_SEC = "watermark_sec"
    private const val KEY_WATERMARK_MIDS = "watermark_mids"
    private const val KEY_WATERMARK_UIN = "watermark_uin"
    private const val KEY_TOTAL_PULLED = "total_pulled"
    private const val KEY_LAST_PULLED = "last_pulled"
    private const val KEY_LAST_TITLE = "last_title"
    private const val KEY_LAST_TIME = "last_time"

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KtMusic-CloudRecentPull").apply { isDaemon = true }
    }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var vmRef: WeakReference<AppViewModel>? = null

    @Volatile
    private var lastAutoSyncWallMs: Long = 0L

    val statusState: MutableState<CloudRecentSyncStatus> = mutableStateOf(CloudRecentSyncStatus())

    @JvmStatic
    fun attach(viewModel: AppViewModel?, app: Application?) {
        if (viewModel != null) {
            vmRef = WeakReference(viewModel)
        }
        if (app != null) {
            init(app.applicationContext)
            mainHandler?.postDelayed({
                val vm = vmRef?.get()
                if (vm != null) {
                    triggerAutoSyncIfDue(app.applicationContext, vm)
                }
            }, 4_500L)
        }
    }

    @JvmStatic
    fun init(context: Context?) {
        if (context == null) return
        runCatching {
            val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs = sp
            updateStatus(
                CloudRecentSyncStatus(
                    enabled = sp.getBoolean(KEY_ENABLED, true),
                    syncing = false,
                    totalPulledCount = sp.getInt(KEY_TOTAL_PULLED, 0),
                    lastPulledCount = sp.getInt(KEY_LAST_PULLED, 0),
                    lastSongTitle = sp.getString(KEY_LAST_TITLE, null),
                    lastSyncTimeText = sp.getString(KEY_LAST_TIME, null),
                    lastError = null,
                ),
            )
        }
    }

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
        val cur = statusState.value
        updateStatus(cur.copy(enabled = enabled, lastError = if (enabled) cur.lastError else null))
    }

    @JvmStatic
    fun triggerAutoSyncIfDue(context: Context?, viewModel: AppViewModel?) {
        if (context != null && prefs == null) {
            init(context)
        }
        if (viewModel != null) {
            vmRef = WeakReference(viewModel)
        }
        if (!statusState.value.enabled) return
        val cred = (viewModel ?: vmRef?.get())?.credential ?: return
        if (!cred.isValid) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastAutoSyncWallMs < AUTO_SYNC_INTERVAL_MS) return
        lastAutoSyncWallMs = nowMs
        syncNowAsync(cred = cred, forceManual = false, onComplete = null)
    }

    @JvmStatic
    fun syncNowAsync(
        cred: QQCredential?,
        forceManual: Boolean = true,
        onComplete: ((Result<Int>) -> Unit)? = null,
    ) {
        if (cred == null || !cred.isValid) {
            onComplete?.invoke(Result.failure(IllegalStateException("请先登录 QQ 音乐账号")))
            return
        }
        if (!forceManual && !statusState.value.enabled) return
        if (!inFlight.compareAndSet(false, true)) {
            onComplete?.invoke(Result.success(0))
            return
        }
        updateStatus(statusState.value.copy(syncing = true, lastError = null))
        worker.execute {
            val result = runCatching {
                val tracks = CloudPlayReporter.fetchCloudRecentTracks(
                    cred = cred,
                    limit = DEFAULT_PULL_LIMIT,
                ).getOrThrow()
                applyCloudTracks(cred.uin, tracks)
            }
            inFlight.set(false)
            val nowMs = System.currentTimeMillis()
            result.onSuccess { addedCount ->
                val timeStr = formatTime(nowMs)
                val cur = statusState.value
                val nextTotal = cur.totalPulledCount + addedCount
                val latestTitle = prefs?.getString(KEY_LAST_TITLE, cur.lastSongTitle)
                prefs?.edit()
                    ?.putInt(KEY_TOTAL_PULLED, nextTotal)
                    ?.putInt(KEY_LAST_PULLED, addedCount)
                    ?.putString(KEY_LAST_TIME, timeStr)
                    ?.apply()
                updateStatus(
                    cur.copy(
                        syncing = false,
                        totalPulledCount = nextTotal,
                        lastPulledCount = addedCount,
                        lastSongTitle = latestTitle,
                        lastSyncTimeText = timeStr,
                        lastError = null,
                    ),
                )
                if (addedCount > 0) {
                    TrackResolveResilience.logDiag("云端最近播放", "增量同步 $addedCount 首到本地最近播放（未计入听歌数据）")
                }
            }.onFailure { err ->
                val msg = err.message ?: err.javaClass.simpleName
                updateStatus(statusState.value.copy(syncing = false, lastError = msg))
                TrackResolveResilience.logDiag("云端最近播放同步失败", msg)
            }
            if (onComplete != null) {
                val h = mainHandler
                if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
                    h.post { onComplete(result) }
                } else {
                    onComplete(result)
                }
            }
        }
    }

    private fun applyCloudTracks(uin: String, tracks: List<CloudRecentTrack>): Int {
        val sp = prefs
        val savedUin = sp?.getString(KEY_WATERMARK_UIN, null)
        val sameAccount = savedUin == null || savedUin == uin
        val watermarkSec = if (sameAccount) sp?.getLong(KEY_WATERMARK_SEC, 0L) ?: 0L else 0L
        val watermarkMids = if (sameAccount) {
            sp?.getStringSet(KEY_WATERMARK_MIDS, emptySet())?.toSet().orEmpty()
        } else {
            emptySet()
        }

        val currentLocal = readLocalRecentSongs()
        val plan = computeIncrementalMerge(
            cloudTracks = tracks,
            localSongs = currentLocal,
            lastSyncedCloudTimeSec = watermarkSec,
            lastSyncedTopMids = watermarkMids,
            maxRecent = MAX_RECENT,
        )

        if (plan.changed) {
            writeLocalRecentSongs(plan.mergedRecentList)
        }

        if (sp != null && (plan.nextWatermarkSec > 0L || plan.newlyAddedSongs.isNotEmpty())) {
            val ed = sp.edit()
                .putString(KEY_WATERMARK_UIN, uin)
                .putLong(KEY_WATERMARK_SEC, plan.nextWatermarkSec)
                .putStringSet(KEY_WATERMARK_MIDS, plan.nextWatermarkMids)
            plan.newlyAddedSongs.firstOrNull()?.title?.let { ed.putString(KEY_LAST_TITLE, it) }
            ed.apply()
        }
        return plan.newlyAddedSongs.size
    }

    /**
     * 纯函数增量合并算法（可完整单测）：
     * 1. 按 `lastTimeSec` 降序排列云端曲目（最新在前）。
     * 2. 若已有上次云端水位线 `lastSyncedCloudTimeSec > 0`：
     *    仅挑选 `lastTimeSec > lastSyncedCloudTimeSec`，或同一秒但不在 `lastSyncedTopMids` 的新曲目。
     * 3. 若首次同步（`lastSyncedCloudTimeSec == 0`）：
     *    仅挑选本地 `localSongs` 中尚未出现的曲目，避免打乱已有本地最近播放顺序。
     * 4. 将新曲目置顶合并到 `localSongs`（按 `Song.mid` 去重并限制上限 [maxRecent]）。
     */
    internal fun computeIncrementalMerge(
        cloudTracks: List<CloudRecentTrack>,
        localSongs: List<Song>,
        lastSyncedCloudTimeSec: Long,
        lastSyncedTopMids: Set<String> = emptySet(),
        maxRecent: Int = MAX_RECENT,
    ): CloudRecentMergePlan {
        val validCloud = cloudTracks
            .filter { it.song.mid.isNotBlank() && it.song.title.isNotBlank() }
            .sortedByDescending { it.lastTimeSec }

        if (validCloud.isEmpty()) {
            return CloudRecentMergePlan(
                newlyAddedSongs = emptyList(),
                mergedRecentList = localSongs,
                changed = false,
                nextWatermarkSec = lastSyncedCloudTimeSec,
                nextWatermarkMids = lastSyncedTopMids,
            )
        }

        val maxCloudSec = validCloud.maxOf { it.lastTimeSec }
        val topSecMids = validCloud
            .filter { it.lastTimeSec == maxCloudSec }
            .map { it.song.mid }
            .toSet()

        val localMidSet = localSongs.mapTo(HashSet(localSongs.size)) { it.mid }

        val candidateNew = ArrayList<Song>()
        val seenNew = HashSet<String>()
        for (item in validCloud) {
            val mid = item.song.mid
            val isNew = if (lastSyncedCloudTimeSec > 0L) {
                item.lastTimeSec > lastSyncedCloudTimeSec ||
                    (item.lastTimeSec == lastSyncedCloudTimeSec && mid !in lastSyncedTopMids)
            } else {
                mid !in localMidSet
            }
            if (isNew && seenNew.add(mid)) {
                candidateNew.add(item.song)
            }
        }

        val nextWatermarkSec = maxOf(lastSyncedCloudTimeSec, maxCloudSec)
        val nextWatermarkMids = when {
            maxCloudSec > lastSyncedCloudTimeSec -> topSecMids
            maxCloudSec == lastSyncedCloudTimeSec -> lastSyncedTopMids + topSecMids
            else -> lastSyncedTopMids
        }

        if (candidateNew.isEmpty()) {
            return CloudRecentMergePlan(
                newlyAddedSongs = emptyList(),
                mergedRecentList = localSongs,
                changed = false,
                nextWatermarkSec = nextWatermarkSec,
                nextWatermarkMids = nextWatermarkMids,
            )
        }

        val merged = ArrayList<Song>(minOf(candidateNew.size + localSongs.size, maxRecent))
        val mergedSeen = HashSet<String>(minOf(candidateNew.size + localSongs.size, maxRecent))
        for (song in candidateNew) {
            if (merged.size >= maxRecent) break
            if (mergedSeen.add(song.mid)) merged.add(song)
        }
        for (song in localSongs) {
            if (merged.size >= maxRecent) break
            if (song.mid.isNotBlank() && mergedSeen.add(song.mid)) {
                merged.add(song)
            }
        }

        val changed = merged.size != localSongs.size ||
            merged.indices.any { idx -> merged[idx].mid != localSongs[idx].mid }

        return CloudRecentMergePlan(
            newlyAddedSongs = candidateNew,
            mergedRecentList = merged,
            changed = changed,
            nextWatermarkSec = nextWatermarkSec,
            nextWatermarkMids = nextWatermarkMids,
        )
    }

    /**
     * 双兼容读取本地 `RecentPlays`（同时兼容 APK 静态类与源码 Kotlin `object RecentPlays`）。
     */
    @Suppress("UNCHECKED_CAST")
    internal fun readLocalRecentSongs(): List<Song> {
        return runCatching {
            val clazz = Class.forName("com.neomusic.qq.ui.RecentPlays")
            // 1. 优先尝试 APK 静态方法 RecentPlays.getSongs()
            val staticGet = runCatching { clazz.getDeclaredMethod("getSongs") }.getOrNull()
            if (staticGet != null && java.lang.reflect.Modifier.isStatic(staticGet.modifiers)) {
                return@runCatching (staticGet.invoke(null) as? List<Song>).orEmpty()
            }
            // 2. 回退到 Kotlin object RecentPlays.INSTANCE.getSongs()
            RecentPlays.getSongs()
        }.getOrDefault(emptyList())
    }

    /**
     * 双兼容写入本地 `RecentPlays`（仅更新「最近播放」状态与 `recent_plays.json`，绝不触碰 `ListeningStats`）。
     */
    @Suppress("UNCHECKED_CAST")
    internal fun writeLocalRecentSongs(mergedList: List<Song>) {
        val snapshot = ArrayList(mergedList)
        runCatching {
            val clazz = Class.forName("com.neomusic.qq.ui.RecentPlays")
            val songsField = runCatching { clazz.getDeclaredField("songsState") }.getOrNull()
            if (songsField != null && java.lang.reflect.Modifier.isStatic(songsField.modifiers)) {
                songsField.isAccessible = true
                val state = songsField.get(null) as? MutableState<List<Song>>
                val updateState = Runnable { state?.value = snapshot }
                val h = mainHandler
                if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
                    h.post(updateState)
                } else {
                    updateState.run()
                }
                val saveMethod = runCatching {
                    clazz.getDeclaredMethod("saveToDisk", List::class.java)
                }.getOrNull()
                if (saveMethod != null && java.lang.reflect.Modifier.isStatic(saveMethod.modifiers)) {
                    saveMethod.isAccessible = true
                    val execField = runCatching { clazz.getDeclaredField("ioExecutor") }.getOrNull()
                    val exec = execField?.apply { isAccessible = true }?.get(null) as? ExecutorService
                    if (exec != null) {
                        exec.execute { runCatching { saveMethod.invoke(null, snapshot) } }
                    } else {
                        saveMethod.invoke(null, snapshot)
                    }
                }
                return
            }
            // 源码模式：调用 Kotlin object RecentPlays.replaceFromCloudSync
            RecentPlays.replaceFromCloudSync(snapshot)
        }
    }

    private fun formatTime(ms: Long): String {
        return runCatching {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
        }.getOrDefault("")
    }

    private fun updateStatus(next: CloudRecentSyncStatus) {
        val h = mainHandler
        if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
            h.post { statusState.value = next }
        } else {
            statusState.value = next
        }
    }

    internal fun resetForTest() {
        lastAutoSyncWallMs = 0L
        inFlight.set(false)
        prefs = null
        statusState.value = CloudRecentSyncStatus()
    }
}
