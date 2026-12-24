package com.neomusic.qq.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.neomusic.qq.data.qq.Album
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.QQMusicDiscovery
import com.neomusic.qq.data.qq.albumArtwork
import com.neomusic.qq.data.qq.artistArtwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 专辑收藏（点爱心 -> 资料库「专辑」）+ 歌手关注同步引擎（本地持久化 + QQ 音乐双向同步）。
 */
object FavoriteAlbums {
    const val ALBUMS_PAGE_TITLE = "专辑"
    const val ARTISTS_PAGE_TITLE = "艺人"

    val albumsState: MutableState<List<Album>> = mutableStateOf(emptyList())
    val favoriteMidsState: MutableState<Set<String>> = mutableStateOf(emptySet())

    val artistsState: MutableState<List<ArtistRef>> = mutableStateOf(emptyList())
    val followedMidsState: MutableState<Set<String>> = mutableStateOf(emptySet())
    val syncingState: MutableState<Boolean> = mutableStateOf(false)
    val artistSyncHintState: MutableState<String?> = mutableStateOf(null)

    private val lock = Any()
    private val localAlbums = LinkedHashMap<String, Album>()
    private val removedAlbumMids = LinkedHashSet<String>()
    private val localFollowedArtists = LinkedHashMap<String, ArtistRef>()
    private val localUnfollowedArtistMids = LinkedHashSet<String>()

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    @Volatile
    private var albumsFile: File? = null

    @Volatile
    private var artistsFile: File? = null

    @Volatile
    private var attached = false

    @JvmStatic
    fun attach(viewModel: AppViewModel, app: Application) {
        if (attached) return
        attached = true
        albumsFile = File(app.filesDir, "favorite_albums.json")
        artistsFile = File(app.filesDir, "followed_artists.json")
        ioExecutor.execute {
            val rawAlbums = runCatching { albumsFile?.takeIf { it.exists() }?.readText(Charsets.UTF_8) }.getOrNull()
            val rawArtists = runCatching { artistsFile?.takeIf { it.exists() }?.readText(Charsets.UTF_8) }.getOrNull()
            synchronized(lock) {
                if (!rawAlbums.isNullOrBlank()) loadAlbumsFromJson(rawAlbums)
                if (!rawArtists.isNullOrBlank()) loadArtistsFromJson(rawArtists)
            }
            publishStates(viewModel)
            syncFromQQMusic(viewModel)
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            localAlbums.clear()
            removedAlbumMids.clear()
            localFollowedArtists.clear()
            localUnfollowedArtistMids.clear()
        }
        albumsState.value = emptyList()
        favoriteMidsState.value = emptySet()
        artistsState.value = emptyList()
        followedMidsState.value = emptySet()
        syncingState.value = false
    }

    fun isAlbumFavorite(mid: String): Boolean = mid.isNotBlank() && mid in favoriteMidsState.value

    fun toggleAlbum(album: Album): Boolean {
        val mid = album.mid.trim()
        if (mid.isEmpty()) return false
        val normalized = album.copy(
            mid = mid,
            artwork = album.artwork?.takeIf { it.isNotBlank() } ?: albumArtwork(mid),
        )
        val nowFav: Boolean
        val payload: String
        synchronized(lock) {
            if (localAlbums.containsKey(mid)) {
                localAlbums.remove(mid)
                removedAlbumMids.add(mid)
                nowFav = false
            } else {
                // 新收藏置顶
                val ordered = LinkedHashMap<String, Album>()
                ordered[mid] = normalized
                ordered.putAll(localAlbums)
                localAlbums.clear()
                localAlbums.putAll(ordered)
                removedAlbumMids.remove(mid)
                nowFav = true
            }
            payload = serializeAlbumsToJson()
        }
        publishStates(null)
        persistFileAsync(albumsFile, payload)
        return nowFav
    }

    @JvmStatic
    fun toggleArtistFollow(viewModel: AppViewModel, artist: ArtistRef) {
        val mid = artist.mid?.takeIf { it.isNotBlank() } ?: return
        val normalized = artist.copy(
            mid = mid,
            artwork = artist.artwork?.takeIf { it.isNotBlank() } ?: artistArtwork(mid),
        )
        val currentlyFollowed = mid in viewModel.followedArtistMids || mid in followedMidsState.value
        val targetFollow = !currentlyFollowed
        val payload: String
        synchronized(lock) {
            if (targetFollow) {
                val ordered = LinkedHashMap<String, ArtistRef>()
                ordered[mid] = normalized
                ordered.putAll(localFollowedArtists)
                localFollowedArtists.clear()
                localFollowedArtists.putAll(ordered)
                localUnfollowedArtistMids.remove(mid)
            } else {
                localFollowedArtists.remove(mid)
                localUnfollowedArtistMids.add(mid)
            }
            payload = serializeArtistsToJson()
        }
        publishStates(viewModel)
        persistFileAsync(artistsFile, payload)

        val cred = viewModel.credential ?: return
        val discovery = extractDiscovery(viewModel) ?: return
        syncScope.launch {
            runCatching {
                discovery.setArtistFollowed(mid, targetFollow, cred)
            }.onSuccess {
                // 同步成功后拉取远端列表确认
                val remote = runCatching { discovery.followedArtists(cred) }.getOrNull()
                if (remote != null) {
                    mergeRemoteArtists(remote, clearOverrideForMid = mid)
                    val updatedJson = synchronized(lock) { serializeArtistsToJson() }
                    persistFileAsync(artistsFile, updatedJson)
                    publishStates(viewModel)
                }
            }.onFailure { err ->
                // 即使 QQ 音乐远端接口暂不可用，也保留本地关注状态，不让按钮卡死
                android.util.Log.w("ArtistFollow", "remote sync failed for $mid: ${err.message}")
            }
        }
    }

    fun syncFromQQMusic(viewModel: AppViewModel, forceRefresh: Boolean = false) {
        val cred = viewModel.credential
        if (cred == null) {
            runOnMain { artistSyncHintState.value = "未登录账号" }
            return
        }
        val discovery = extractDiscovery(viewModel)
        if (discovery == null) {
            runOnMain { artistSyncHintState.value = "诊断: discovery 字段未找到" }
            return
        }
        if (syncingState.value) return
        runOnMain {
            syncingState.value = true
            artistSyncHintState.value = null
        }
        syncScope.launch {
            try {
                var artistErr: String? = null
                val remoteArtists = runCatching { discovery.followedArtists(cred) }
                    .onFailure { e -> artistErr = "err:${e.javaClass.simpleName}:${e.message?.take(60)}" }
                    .getOrNull()
                if (remoteArtists != null) {
                    if (forceRefresh && remoteArtists.isNotEmpty()) {
                        synchronized(lock) { localUnfollowedArtistMids.clear() }
                    }
                    mergeRemoteArtists(remoteArtists, clearOverrideForMid = null)
                    val artistsJson = synchronized(lock) { serializeArtistsToJson() }
                    persistFileAsync(artistsFile, artistsJson)
                }
                val hint = when {
                    artistErr != null -> artistErr
                    remoteArtists.isNullOrEmpty() -> com.neomusic.qq.data.qq.ArtistAlbumSync.lastArtistSyncTrace.ifBlank { "远端返回空列表" }
                    else -> null
                }
                runOnMain { artistSyncHintState.value = hint }

                val remoteAlbums = runCatching { discovery.followedAlbums(cred) }.getOrNull()
                if (remoteAlbums != null) {
                    mergeRemoteAlbums(remoteAlbums)
                    val albumsJson = synchronized(lock) { serializeAlbumsToJson() }
                    persistFileAsync(albumsFile, albumsJson)
                }
                publishStates(viewModel)
            } finally {
                withContext(Dispatchers.Main) {
                    syncingState.value = false
                }
            }
        }
    }

    internal fun mergeRemoteArtists(remote: List<ArtistRef>, clearOverrideForMid: String?) {
        synchronized(lock) {
            if (clearOverrideForMid != null) {
                localUnfollowedArtistMids.remove(clearOverrideForMid)
            }
            for (artist in remote) {
                val mid = artist.mid?.takeIf { it.isNotBlank() } ?: continue
                if (mid in localUnfollowedArtistMids) continue
                localFollowedArtists.putIfAbsent(
                    mid,
                    artist.copy(artwork = artist.artwork?.takeIf { it.isNotBlank() } ?: artistArtwork(mid)),
                )
            }
        }
    }

    internal fun mergeRemoteAlbums(remote: List<Album>) {
        synchronized(lock) {
            for (album in remote) {
                val mid = album.mid.takeIf { it.isNotBlank() } ?: continue
                if (mid in removedAlbumMids) continue
                localAlbums.putIfAbsent(
                    mid,
                    album.copy(artwork = album.artwork?.takeIf { it.isNotBlank() } ?: albumArtwork(mid)),
                )
            }
        }
    }

    internal fun serializeAlbumsToJson(): String = buildJsonObject {
        put("version", 1)
        put("albums", buildJsonArray {
            for (a in localAlbums.values) {
                add(buildJsonObject {
                    put("id", a.id)
                    put("mid", a.mid)
                    put("title", a.title)
                    put("artist", a.artist)
                    if (!a.artwork.isNullOrBlank()) put("artwork", a.artwork)
                    if (!a.publishDate.isNullOrBlank()) put("publishDate", a.publishDate)
                })
            }
        })
        put("removed", buildJsonArray {
            for (m in removedAlbumMids) add(kotlinx.serialization.json.JsonPrimitive(m))
        })
    }.toString()

    internal fun loadAlbumsFromJson(raw: String) {
        val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        (root["removed"] as? JsonArray)?.forEach { el ->
            runCatching { el.jsonPrimitive.content }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                removedAlbumMids.add(it)
            }
        }
        (root["albums"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val mid = obj["mid"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return@forEach
            localAlbums[mid] = Album(
                id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                mid = mid,
                title = obj["title"]?.jsonPrimitive?.content.orEmpty(),
                artist = obj["artist"]?.jsonPrimitive?.content.orEmpty(),
                artwork = obj["artwork"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: albumArtwork(mid),
                publishDate = obj["publishDate"]?.jsonPrimitive?.content,
            )
        }
        publishStates(null)
    }

    internal fun serializeArtistsToJson(): String = buildJsonObject {
        put("version", 1)
        put("artists", buildJsonArray {
            for (a in localFollowedArtists.values) {
                val mid = a.mid ?: continue
                add(buildJsonObject {
                    put("id", a.id)
                    put("mid", mid)
                    put("name", a.name)
                    if (!a.artwork.isNullOrBlank()) put("artwork", a.artwork)
                })
            }
        })
        put("unfollowed", buildJsonArray {
            for (m in localUnfollowedArtistMids) add(kotlinx.serialization.json.JsonPrimitive(m))
        })
    }.toString()

    internal fun loadArtistsFromJson(raw: String) {
        val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        (root["unfollowed"] as? JsonArray)?.forEach { el ->
            runCatching { el.jsonPrimitive.content }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                localUnfollowedArtistMids.add(it)
            }
        }
        (root["artists"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val mid = obj["mid"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return@forEach
            localFollowedArtists[mid] = ArtistRef(
                id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                mid = mid,
                name = obj["name"]?.jsonPrimitive?.content.orEmpty(),
                artwork = obj["artwork"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: artistArtwork(mid),
            )
        }
        publishStates(null)
    }

    private fun extractDiscovery(viewModel: AppViewModel): QQMusicDiscovery? = runCatching {
        val field = AppViewModel::class.java.getDeclaredField("discovery")
        field.isAccessible = true
        field.get(viewModel) as? QQMusicDiscovery
    }.getOrNull()

    private fun publishStates(viewModel: AppViewModel?) {
        val albumsSnapshot: List<Album>
        val albumMids: Set<String>
        val artistsSnapshot: List<ArtistRef>
        val artistMids: Set<String>
        synchronized(lock) {
            albumsSnapshot = localAlbums.values.toList()
            albumMids = localAlbums.keys.toSet()
            artistsSnapshot = localFollowedArtists.values.toList()
            artistMids = localFollowedArtists.keys.toSet()
        }
        runOnMain {
            albumsState.value = albumsSnapshot
            favoriteMidsState.value = albumMids
            artistsState.value = artistsSnapshot
            followedMidsState.value = artistMids
            if (viewModel != null) {
                setViewModelState(viewModel, "followedArtists\$delegate", artistsSnapshot)
                setViewModelState(viewModel, "followedArtistMids\$delegate", artistMids)
            }
        }
    }


    @Suppress("UNCHECKED_CAST")
    private fun <T> setViewModelState(viewModel: AppViewModel, delegateFieldName: String, value: T) {
        runCatching {
            val field = AppViewModel::class.java.getDeclaredField(delegateFieldName)
            field.isAccessible = true
            val state = field.get(viewModel) as? androidx.compose.runtime.MutableState<T>
            if (state != null) {
                state.value = value
            }
        }
    }

    private fun persistFileAsync(target: File?, payload: String) {
        val file = target ?: return
        ioExecutor.execute {
            runCatching {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(payload, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(payload, Charsets.UTF_8)
                    tmp.delete()
                }
            }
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
