package com.neomusic.qq.ui

import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import com.neomusic.qq.data.qq.Playlist
import com.neomusic.qq.data.qq.PlaylistDetail
import com.neomusic.qq.data.qq.QQMusicApi
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.albumArtwork
import kotlinx.coroutines.launch

/**
 * 歌单加歌/删歌/新建歌单的即时封面与状态同步器：
 * 解决通过「添加到歌单」将歌曲加入「我喜欢」或其他自建歌单后，
 * 资料库里的歌单卡片封面不立刻刷新为最新单曲封面的问题。
 */
object PlaylistCoverSync {

    @JvmStatic
    fun addToPlaylist(viewModel: AppViewModel, playlist: Playlist) {
        val dirId = if (playlist.dirid > 0L) playlist.dirid else playlist.id
        val cred = viewModel.credential ?: run {
            viewModel.addToPlaylistHint = "请先登录 QQ 音乐。"
            return
        }
        val song = viewModel.nowPlaying ?: return
        val api = extractApi(viewModel) ?: return
        viewModel.viewModelScope.launch {
            val code = runCatching { api.addSongToPlaylist(song, dirId, cred) }.getOrNull() ?: -1
            val detail = runCatching { api.playlistDetail(playlist.id, cred) }.getOrNull()
            val inside = detail?.songs?.any { it.id == song.id } == true
            viewModel.addToPlaylistHint = when {
                inside -> "已在歌单中"
                code == 0 -> "已添加到歌单"
                else -> "添加失败（code=$code）"
            }
            if (inside || code == 0) {
                val cover = resolveSongCover(song) ?: detail?.songs?.firstOrNull()?.let { resolveSongCover(it) }
                val updatedList = updatePlaylistsWithCover(
                    playlists = viewModel.myPlaylists,
                    target = playlist,
                    newCover = cover,
                    newTrackCount = detail?.songs?.size,
                    deltaIfUnknown = if (playlist.id in viewModel.playlistsContainingSong) 0 else 1,
                )
                setState(viewModel, "myPlaylists\$delegate", updatedList)
                setState(viewModel, "playlistsContainingSong\$delegate", viewModel.playlistsContainingSong + playlist.id)

                if (isFavoritesPlaylist(playlist)) {
                    if (!cover.isNullOrBlank()) {
                        viewModel.publishLikedFirstArtwork(cover)
                    }
                    val nextLiked = listOf(song) + viewModel.likedSongs.filterNot { it.id == song.id }
                    setState(viewModel, "likedSongs\$delegate", nextLiked)
                }

                val curDetail = viewModel.playlistDetail
                if (curDetail != null && (curDetail.playlist.id == playlist.id || (playlist.dirid > 0L && curDetail.playlist.dirid == playlist.dirid))) {
                    val nextSongs = detail?.songs?.takeIf { it.isNotEmpty() }
                        ?: (listOf(song) + curDetail.songs.filterNot { it.id == song.id })
                    val nextPlaylist = curDetail.playlist.copy(
                        artwork = cover ?: curDetail.playlist.artwork,
                        trackCount = nextSongs.size,
                    )
                    setState(viewModel, "playlistDetail\$delegate", PlaylistDetail(nextPlaylist, nextSongs))
                }
                setState(viewModel, "addToPlaylistOpen\$delegate", false)
            }
        }
    }

    @JvmStatic
    fun removeFromPlaylist(viewModel: AppViewModel, playlist: Playlist) {
        val cred = viewModel.credential ?: run {
            viewModel.addToPlaylistHint = "请先登录 QQ 音乐。"
            return
        }
        val song = viewModel.nowPlaying ?: return
        val dirId = if (playlist.dirid > 0L) playlist.dirid else playlist.id
        val api = extractApi(viewModel) ?: return
        viewModel.viewModelScope.launch {
            val code = runCatching { api.removeSongFromPlaylist(song, dirId, cred) }.getOrNull() ?: -1
            val detail = runCatching { api.playlistDetail(playlist.id, cred) }.getOrNull()
            val still = detail?.songs?.any { it.id == song.id } ?: true
            viewModel.addToPlaylistHint = if (!still) "已从歌单移除" else "移除失败（code=$code）"
            if (!still) {
                val nextCover = detail?.songs?.firstOrNull()?.let { resolveSongCover(it) }
                val updatedList = updatePlaylistsWithCover(
                    playlists = viewModel.myPlaylists,
                    target = playlist,
                    newCover = nextCover,
                    newTrackCount = detail?.songs?.size,
                    deltaIfUnknown = -1,
                )
                setState(viewModel, "myPlaylists\$delegate", updatedList)
                setState(viewModel, "playlistsContainingSong\$delegate", viewModel.playlistsContainingSong - playlist.id)

                if (isFavoritesPlaylist(playlist)) {
                    val nextLiked = viewModel.likedSongs.filterNot { it.id == song.id }
                    setState(viewModel, "likedSongs\$delegate", nextLiked)
                    viewModel.publishLikedFirstArtwork(nextCover ?: nextLiked.firstOrNull()?.let { resolveSongCover(it) })
                }

                val curDetail = viewModel.playlistDetail
                if (curDetail != null && curDetail.playlist.id == playlist.id) {
                    val nextSongs = detail?.songs ?: curDetail.songs.filterNot { it.id == song.id }
                    val nextPlaylist = curDetail.playlist.copy(
                        artwork = nextCover ?: curDetail.playlist.artwork,
                        trackCount = nextSongs.size,
                    )
                    setState(viewModel, "playlistDetail\$delegate", PlaylistDetail(nextPlaylist, nextSongs))
                }
            }
        }
    }

    @JvmStatic
    fun createPlaylistAndAdd(viewModel: AppViewModel) {
        val cred = viewModel.credential ?: run {
            viewModel.addToPlaylistHint = "请先登录 QQ 音乐。"
            return
        }
        val name = viewModel.newPlaylistName.trim().ifEmpty { "新建歌单" }
        val song = viewModel.nowPlaying ?: return
        val api = extractApi(viewModel) ?: return
        viewModel.viewModelScope.launch {
            val id = runCatching { api.createPlaylist(name, cred) }.getOrNull()
            if (id == null) {
                viewModel.addToPlaylistHint = "新建歌单失败，接口没有返回歌单 id"
                return@launch
            }
            val code = runCatching { api.addSongToPlaylist(song, id, cred) }.getOrNull() ?: -1
            val inside = runCatching {
                api.playlistDetail(id, cred).songs.any { it.id == song.id }
            }.getOrDefault(false)
            viewModel.addToPlaylistHint = when {
                inside || code == 0 -> "已新建「$name」并加入"
                else -> "歌单已建好，但加歌失败（code=$code）"
            }
            viewModel.newPlaylistName = ""
            if (inside || code == 0) {
                val cover = resolveSongCover(song)
                val created = Playlist(
                    id = id,
                    title = name,
                    creator = cred.uin,
                    artwork = cover,
                    trackCount = 1,
                    dirid = id,
                )
                val cur = viewModel.myPlaylists
                val merged = if (cur.any { it.id == id || it.dirid == id }) {
                    updatePlaylistsWithCover(cur, created, cover, 1, 0)
                } else {
                    listOf(created) + cur
                }
                setState(viewModel, "myPlaylists\$delegate", merged)
                setState(viewModel, "playlistsContainingSong\$delegate", viewModel.playlistsContainingSong + id)
                setState(viewModel, "addToPlaylistOpen\$delegate", false)

                // 后台拉一次服务端歌单列表，同步真实 dissid/dirid，同时保留刚写入的最新封面
                val refreshed = runCatching { api.playlists(cred) }.getOrNull()
                if (!refreshed.isNullOrEmpty()) {
                    val patched = refreshed.map { pl ->
                        if ((pl.id == id || pl.dirid == id || pl.title == name) && !cover.isNullOrBlank()) {
                            pl.copy(artwork = cover, trackCount = maxOf(pl.trackCount, 1))
                        } else {
                            pl
                        }
                    }
                    setState(viewModel, "myPlaylists\$delegate", patched)
                }
            }
        }
    }

    internal fun resolveSongCover(song: Song): String? {
        val direct = song.artwork?.takeIf { it.isNotBlank() }
        if (direct != null) return direct
        val mid = song.albumMid?.takeIf { it.isNotBlank() } ?: return null
        return albumArtwork(mid)
    }

    internal fun isFavoritesPlaylist(playlist: Playlist): Boolean =
        playlist.isFavorites || playlist.dirid == 201L || playlist.title.contains("喜欢")

    internal fun updatePlaylistsWithCover(
        playlists: List<Playlist>,
        target: Playlist,
        newCover: String?,
        newTrackCount: Int?,
        deltaIfUnknown: Int,
    ): List<Playlist> = playlists.map { item ->
        val matched = item.id == target.id ||
            (target.dirid > 0L && item.dirid == target.dirid) ||
            (isFavoritesPlaylist(target) && isFavoritesPlaylist(item))
        if (!matched) {
            item
        } else {
            val nextCount = newTrackCount ?: (item.trackCount + deltaIfUnknown).coerceAtLeast(0)
            item.copy(
                artwork = newCover?.takeIf { it.isNotBlank() } ?: item.artwork,
                trackCount = nextCount,
            )
        }
    }

    private fun extractApi(viewModel: AppViewModel): QQMusicApi? = runCatching {
        val field = AppViewModel::class.java.getDeclaredField("api")
        field.isAccessible = true
        field.get(viewModel) as? QQMusicApi
    }.getOrNull()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setState(viewModel: AppViewModel, delegateFieldName: String, value: T) {
        runCatching {
            val field = AppViewModel::class.java.getDeclaredField(delegateFieldName)
            field.isAccessible = true
            val state = field.get(viewModel) as? MutableState<T>
            if (state != null) state.value = value
        }
    }

    private val radioGuardLock = Any()
    private val guardedRadioIds = HashSet<Long>()
    private val guardedRadioMids = HashSet<String>()

    @JvmStatic
    fun onRadioPlay(viewModel: AppViewModel, songs: List<Song>, index: Int) {
        recordGuardedRadioSongs(songs, replace = true)
        val firstArt = songs.firstOrNull { !it.artwork.isNullOrBlank() }?.artwork
        if (!firstArt.isNullOrBlank()) {
            setSmartRadioPreviewArtwork(firstArt)
        }
        viewModel.play(songs, index)
    }

    @JvmStatic
    fun onRadioAppend(viewModel: AppViewModel, songs: List<Song>) {
        recordGuardedRadioSongs(songs, replace = false)
        viewModel.appendRadioQueue(songs)
    }

    @JvmStatic
    fun onRadioTrackArtwork(artwork: String?, song: Song?) {
        if (artwork.isNullOrBlank() || song == null) return
        if (isSmartRadioStarting()) return
        if (!isGuardedRadioSong(song)) return
        setSmartRadioPreviewArtwork(artwork)
    }

    internal fun recordGuardedRadioSongs(songs: List<Song>, replace: Boolean) {
        synchronized(radioGuardLock) {
            if (replace) {
                guardedRadioIds.clear()
                guardedRadioMids.clear()
            }
            for (s in songs) {
                if (s.id != 0L) guardedRadioIds.add(s.id)
                if (s.mid.isNotEmpty()) guardedRadioMids.add(s.mid)
            }
        }
    }

    internal fun isGuardedRadioSong(song: Song): Boolean = synchronized(radioGuardLock) {
        (song.id != 0L && song.id in guardedRadioIds) ||
            (song.mid.isNotEmpty() && song.mid in guardedRadioMids)
    }

    private fun isSmartRadioStarting(): Boolean = runCatching {
        val f = Class.forName("com.neomusic.qq.ui.SmartRadio").getDeclaredField("inRadioStart")
        f.isAccessible = true
        f.getBoolean(null)
    }.getOrDefault(false)

    @Suppress("UNCHECKED_CAST")
    private fun setSmartRadioPreviewArtwork(url: String) {
        runCatching {
            val f = Class.forName("com.neomusic.qq.ui.SmartRadio").getDeclaredField("previewArtworkState")
            f.isAccessible = true
            val state = f.get(null) as? MutableState<String?>
            if (state != null) state.value = url
        }
    }
}
