package com.neomusic.qq.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Song
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Local recently-played song history store (up to [MAX_RECENT] tracks).
 * - Deduplicates by [Song.mid] and places the latest played track at index 0.
 * - Persists atomically to `filesDir/recent_plays.json` on a single-threaded IO executor.
 * - Loads asynchronously on startup and merges safely with any track played before load completes.
 */
object RecentPlays {
    const val MAX_RECENT = 2500
    const val PAGE_TITLE = "最近播放"

    val songsState: MutableState<List<Song>> = mutableStateOf(emptyList())

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var storeFile: File? = null

    @Volatile
    private var initialized = false

    fun init(app: Application) {
        if (initialized) return
        initialized = true
        storeFile = File(app.filesDir, "recent_plays.json")
        ioExecutor.execute {
            val loaded = loadFromDisk()
            if (loaded.isNotEmpty()) {
                mainHandler.post { applyLoaded(loaded) }
            }
        }
    }

    fun getSongs(): List<Song> = songsState.value

    fun recordPlay(song: Song?) {
        if (song == null || song.mid.isBlank()) return
        val current = songsState.value
        val next = ArrayList<Song>(minOf(current.size + 1, MAX_RECENT))
        next.add(song)
        for (item in current) {
            if (next.size >= MAX_RECENT) break
            if (item.mid != song.mid) {
                next.add(item)
            }
        }
        songsState.value = next
        val snapshot = ArrayList(next)
        ioExecutor.execute { saveToDisk(snapshot) }
    }

    fun replaceFromCloudSync(list: List<Song>) {
        val snapshot = ArrayList(list.take(MAX_RECENT))
        if (Looper.myLooper() == Looper.getMainLooper()) {
            songsState.value = snapshot
        } else {
            mainHandler.post { songsState.value = snapshot }
        }
        ioExecutor.execute { saveToDisk(snapshot) }
    }

    fun clearAll() {
        songsState.value = emptyList()
        ioExecutor.execute { saveToDisk(emptyList()) }
    }

    private fun applyLoaded(loaded: List<Song>) {
        val current = songsState.value
        if (current.isEmpty()) {
            songsState.value = loaded
            return
        }
        val seen = HashSet<String>(minOf(current.size + loaded.size, MAX_RECENT))
        val merged = ArrayList<Song>(minOf(current.size + loaded.size, MAX_RECENT))
        for (s in current) {
            if (merged.size >= MAX_RECENT) break
            if (s.mid.isNotBlank() && seen.add(s.mid)) merged.add(s)
        }
        for (s in loaded) {
            if (merged.size >= MAX_RECENT) break
            if (s.mid.isNotBlank() && seen.add(s.mid)) merged.add(s)
        }
        songsState.value = merged
        val snapshot = ArrayList(merged)
        ioExecutor.execute { saveToDisk(snapshot) }
    }

    private fun saveToDisk(list: List<Song>) {
        val target = storeFile ?: return
        runCatching {
            val arr = JSONArray()
            val limit = minOf(list.size, MAX_RECENT)
            for (i in 0 until limit) {
                arr.put(songToJson(list[i]))
            }
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun loadFromDisk(): List<Song> {
        val target = storeFile ?: return emptyList()
        if (!target.exists()) return emptyList()
        return runCatching {
            val raw = target.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val limit = minOf(arr.length(), MAX_RECENT)
            val result = ArrayList<Song>(limit)
            for (i in 0 until limit) {
                val obj = arr.optJSONObject(i) ?: continue
                parseSong(obj)?.let(result::add)
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun songToJson(song: Song): JSONObject = JSONObject().apply {
        put("id", song.id)
        put("mid", song.mid)
        put("name", song.title)
        put("subtitle", song.subtitle)
        put("interval", song.durationMs / 1000L)
        put("file", JSONObject().put("media_mid", song.mediaMid))
        put(
            "album",
            JSONObject()
                .put("id", song.albumId)
                .put("mid", song.albumMid)
                .put("name", song.albumName),
        )
        val singers = JSONArray()
        for (artist in song.artists) {
            singers.put(
                JSONObject()
                    .put("id", artist.id)
                    .put("mid", artist.mid)
                    .put("name", artist.name),
            )
        }
        put("singer", singers)
    }

    private fun parseSong(obj: JSONObject): Song? {
        val mid = obj.optString("mid", "").trim()
        val title = obj.optString("name", "").trim()
        if (mid.isEmpty() || title.isEmpty()) return null
        val artists = mutableListOf<ArtistRef>()
        val singerArr = obj.optJSONArray("singer")
        if (singerArr != null) {
            for (i in 0 until singerArr.length()) {
                val s = singerArr.optJSONObject(i) ?: continue
                val name = s.optString("name", "").trim()
                if (name.isNotEmpty()) {
                    artists.add(
                        ArtistRef(
                            id = s.optLong("id", 0L),
                            mid = s.optString("mid", ""),
                            name = name,
                        ),
                    )
                }
            }
        }
        val album = obj.optJSONObject("album")
        val fileObj = obj.optJSONObject("file")
        val mediaMid = fileObj?.optString("media_mid", "")?.ifBlank { mid } ?: mid
        return Song(
            id = obj.optLong("id", 0L),
            mid = mid,
            title = title,
            subtitle = obj.optString("subtitle", ""),
            artists = artists,
            albumId = album?.optLong("id", 0L) ?: 0L,
            albumMid = album?.optString("mid", "") ?: "",
            albumName = album?.optString("name", "") ?: "",
            durationMs = obj.optLong("interval", 0L) * 1000L,
            mediaMid = mediaMid,
            unavailable = false,
        )
    }
}
