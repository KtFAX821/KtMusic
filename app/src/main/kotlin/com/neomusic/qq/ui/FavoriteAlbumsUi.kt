package com.neomusic.qq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.neomusic.qq.data.qq.Album
import com.neomusic.qq.data.qq.albumArtwork
import com.neomusic.qq.data.qq.artistArtwork

/**
 * 专辑详情页（增强版）：在播放全部按钮旁加入「收藏爱心」按钮，
 * 点亮后立即同步出现在「资料库 -> 专辑」页面中。
 */
@Composable
fun AlbumPageScreenWithFav(
    viewModel: AppViewModel,
    destination: Destination.AlbumPage,
) {
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val back: () -> Unit = { backDispatcher?.onBackPressed() }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(destination.mid) {
        if (destination.mid.isNotEmpty()) viewModel.openAlbum(destination.mid)
    }
    val detail = viewModel.albumDetail
    val songs = detail?.songs.orEmpty()
    val currentAlbum = detail?.album ?: Album(
        id = 0L,
        mid = destination.mid,
        title = destination.title,
        artist = "",
        artwork = albumArtwork(destination.mid),
    )
    val isFav = currentAlbum.mid.isNotBlank() && currentAlbum.mid in FavoriteAlbums.favoriteMidsState.value

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = ContentBottomInset),
    ) {
        item {
            AlbumDetailCover(
                artwork = detail?.album?.artwork ?: albumArtwork(destination.mid),
                title = detail?.album?.title ?: destination.title,
                subtitle = detail?.album?.artist,
                onBack = back,
            )
        }
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundActionButton(
                    icon = Icons.Default.PlayArrow,
                    contentDescription = "播放全部",
                    onClick = { if (songs.isNotEmpty()) viewModel.play(songs, 0) },
                    size = 60.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
                if (currentAlbum.mid.isNotBlank()) {
                    Spacer(Modifier.width(18.dp))
                    RoundActionButton(
                        icon = if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (isFav) "取消收藏专辑" else "收藏专辑",
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            FavoriteAlbums.toggleAlbum(currentAlbum)
                        },
                        size = 48.dp,
                        container = MaterialTheme.colorScheme.surfaceVariant,
                        tint = if (isFav) FavoriteRed else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        itemsIndexed(songs) { index, song ->
            SongLine(
                title = song.title,
                subtitle = song.artist,
                artistSong = song,
                artwork = song.artwork,
                playing = viewModel.nowPlaying?.id == song.id,
                showDivider = index != songs.lastIndex,
                onClick = { viewModel.play(songs, index) },
            )
        }
        if (songs.isEmpty()) item { EmptyState("专辑暂时无法读取") }
    }
}

/**
 * 资料库 -> 「专辑」页面：展示所有点爱心收藏的专辑（含从 QQ 音乐同步的收藏专辑），
 * 点击任意专辑直接跳转到专辑详情页。
 */
@Composable
fun FavoriteAlbumsScreen(
    viewModel: AppViewModel,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
) {
    val albums = FavoriteAlbums.albumsState.value
    val syncing = FavoriteAlbums.syncingState.value
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(Unit) {
        FavoriteAlbums.syncFromQQMusic(viewModel)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = ContentBottomInset),
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = FavoriteAlbums.ALBUMS_PAGE_TITLE,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (viewModel.credential != null) {
                    TextButton(
                        onClick = { FavoriteAlbums.syncFromQQMusic(viewModel, forceRefresh = true) },
                        enabled = !syncing,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "同步",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (syncing) "同步中…" else "同步")
                    }
                }
            }
        }

        if (albums.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ScreenPadding, vertical = 16.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Album,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(36.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "还没有收藏的专辑",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "进入任意专辑详情页点击爱心，即可收藏并展示在这里。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(albums, key = { it.mid }) { album ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenAlbum(album) }
                        .padding(horizontal = ScreenPadding, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        val art = album.artwork?.takeIf { it.isNotBlank() } ?: albumArtwork(album.mid)
                        if (art != null) {
                            AsyncImage(
                                model = art,
                                contentDescription = album.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Album,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = album.title.ifBlank { album.mid },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = buildString {
                            if (album.artist.isNotBlank()) append(album.artist)
                            if (!album.publishDate.isNullOrBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append(album.publishDate)
                            }
                        }.ifBlank { "专辑" }
                        Text(
                            text = sub,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            FavoriteAlbums.toggleAlbum(album)
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Favorite,
                            contentDescription = "取消收藏",
                            tint = FavoriteRed,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 资料库 -> 「艺人」页面：展示同步自 QQ 音乐与本地关注的歌手列表，
 * 支持手动刷新同步，点击歌手直接进入歌手详情页。
 */
@Composable
fun FollowedArtistsScreen(
    viewModel: AppViewModel,
    onBack: () -> Unit,
) {
    val synced = FavoriteAlbums.artistsState.value
    val artists = if (synced.isNotEmpty()) synced else viewModel.followedArtists
    val syncing = FavoriteAlbums.syncingState.value

    LaunchedEffect(Unit) {
        FavoriteAlbums.syncFromQQMusic(viewModel)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = ContentBottomInset),
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = FavoriteAlbums.ARTISTS_PAGE_TITLE,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (viewModel.credential != null) {
                    TextButton(
                        onClick = { FavoriteAlbums.syncFromQQMusic(viewModel, forceRefresh = true) },
                        enabled = !syncing,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "同步",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (syncing) "同步中…" else "同步")
                    }
                }
            }
        }

        if (artists.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    EmptyState(if (syncing) "正在同步 QQ 音乐关注的艺人…" else "还没有关注的艺人")
                    val hint = FavoriteAlbums.artistSyncHintState.value
                    if (!syncing && !hint.isNullOrBlank()) {
                        Text(
                            text = hint,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        } else {
            items(artists, key = { it.mid ?: it.name }) { artist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val mid = artist.mid
                            if (!mid.isNullOrBlank()) {
                                viewModel.openArtist(mid, artist.name)
                            }
                        }
                        .padding(horizontal = ScreenPadding, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val art = artist.artwork?.takeIf { it.isNotBlank() } ?: artistArtwork(artist.mid)
                        if (art != null) {
                            AsyncImage(
                                model = art,
                                contentDescription = artist.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = artist.name,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "已关注艺人",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun AlbumDetailCover(artwork: String?, title: String, subtitle: String?, onBack: (() -> Unit)?) {
    Box(modifier = Modifier.fillMaxWidth().height(360.dp)) {
        AsyncImage(
            model = artwork,
            contentDescription = null,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop,
        )
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.28f),
                    0.55f to Color.Transparent,
                    1f to MaterialTheme.colorScheme.background,
                ),
            ),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            RoundActionButton(
                icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "返回",
                onClick = { onBack?.invoke() },
                size = 34.dp,
                container = Color.Black.copy(alpha = 0.28f),
                tint = Color.White,
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = ScreenPadding, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                fontSize = 26.sp,
                lineHeight = 31.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
