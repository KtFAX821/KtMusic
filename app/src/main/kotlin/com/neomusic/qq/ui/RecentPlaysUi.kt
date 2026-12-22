package com.neomusic.qq.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun RecentLibraryRow(onOpenRecent: () -> Unit) {
    LibraryRow(
        icon = Icons.Filled.History,
        title = RecentPlays.PAGE_TITLE,
        onClick = {
            SearchStaggerHelper.bumpGen()
            onOpenRecent()
        },
    )
}

@Composable
fun RecentPlaysScreen(
    viewModel: AppViewModel,
    onBack: () -> Unit,
    headerBar: @Composable (title: String, onBack: () -> Unit) -> Unit,
    trailingAction: @Composable (com.neomusic.qq.data.qq.Song) -> Unit = {},
) {
    val songs = RecentPlays.songsState.value
    val title = if (songs.isEmpty()) RecentPlays.PAGE_TITLE else "${RecentPlays.PAGE_TITLE} (${songs.size})"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = ContentBottomInset),
    ) {
        item {
            headerBar(title, onBack)
        }
        if (songs.isEmpty()) {
            item {
                EmptyState("暂无最近播放记录")
            }
        } else {
            itemsIndexed(songs, key = { idx, s -> "${s.mid}_$idx" }) { index, song ->
                SearchStaggerHelper.StaggerItem(index = index) {
                    SongLine(
                        title = song.title,
                        subtitle = song.artist,
                        artwork = song.artwork,
                        playing = viewModel.nowPlaying?.id == song.id,
                        showDivider = index < songs.lastIndex,
                        trailing = { trailingAction(song) },
                        artistSong = song,
                        onClick = { viewModel.play(songs, index) },
                    )
                }
            }
        }
    }
}
