package com.neomusic.qq.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.neomusic.qq.data.qq.Album
import com.neomusic.qq.data.qq.ArtistRef
import com.neomusic.qq.data.qq.Playlist
import com.neomusic.qq.data.qq.SearchItem
import com.neomusic.qq.data.qq.SearchKind
import com.neomusic.qq.data.qq.Song
import com.neomusic.qq.data.qq.TopList

@Composable
private fun backAction(): (() -> Unit)? {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher ?: return null
    return { dispatcher.onBackPressed() }
}

// MARK: 主页

@Composable
fun HomeScreen(
    viewModel: AppViewModel,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenTop: (TopList) -> Unit,
    onOpenArtist: (ArtistRef) -> Unit,
    onOpenAccount: () -> Unit,
) {
    // 每次回到首页检查一次：跨天要把每日推荐换成今天的。
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.ensureDailyFresh() }

    val feed = viewModel.dailySongs.ifEmpty { viewModel.newSongs }
    val hotChart = viewModel.toplists.firstOrNull { it.id == 26 }
    val newChart = viewModel.toplists.firstOrNull { it.id == 27 }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 6.dp,
            bottom = ContentBottomInset,
        ),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScreenTitle("主页", modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onOpenAccount),
                ) { Avatar(viewModel.profile?.avatar, 36) }
            }
            ErrorLine(viewModel.homeError)
        }

        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = ScreenPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    FeatureCard(
                        eyebrow = "为你推荐",
                        title = "每日推荐",
                        subtitle = when {
                            viewModel.credential == null -> "登录后开启每日推荐"
                            viewModel.dailySongs.isEmpty() -> "暂无每日推荐，先听新歌"
                            else -> "每天为你挑选的音乐"
                        },
                        artwork = feed.firstOrNull()?.artwork,
                        onClick = { if (feed.isNotEmpty()) viewModel.play(feed, 0) },
                    )
                }
                item {
                    SmartRadio.prefetchIfNeeded(viewModel)
                    val radioArtwork = SmartRadio.getPreviewArtwork() ?: viewModel.likedCoverArtwork
                    FeatureCard(
                        eyebrow = "无限连播",
                        title = "个性电台",
                        subtitle = if (viewModel.credential != null) "根据喜好持续为你推荐" else "智能混排，点击开启连播",
                        artwork = radioArtwork,
                        onClick = { SmartRadio.startRadio(viewModel) },
                    )
                }
                if (hotChart != null) {
                    item {
                        FeatureCard(
                            eyebrow = "榜单精选",
                            title = hotChart.title.ifBlank { "热歌" },
                            subtitle = hotChart.trackCount.takeIf { it > 0 }?.let { "共 $it 首" }
                                ?: "QQ 音乐热歌榜",
                            artwork = hotChart.cover,
                            onClick = { onOpenTop(hotChart) },
                        )
                    }
                }
                if (newChart != null) {
                    item {
                        FeatureCard(
                            eyebrow = "新歌速递",
                            title = newChart.title.ifBlank { "新歌榜" },
                            subtitle = newChart.updateTime?.let { "更新于 $it" } ?: "QQ 音乐新歌榜",
                            artwork = newChart.cover,
                            onClick = { onOpenTop(newChart) },
                        )
                    }
                }
            }
        }

        item { VerticalSpacer(18.dp) }

        if (viewModel.followedArtists.isNotEmpty()) {
            item { SectionHeading("关注的艺人") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = ScreenPadding),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(viewModel.followedArtists) { artist ->
                        Column(
                            modifier = Modifier
                                .width(84.dp)
                                .clickable { onOpenArtist(artist) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            ) {
                                AsyncImage(
                                    model = artist.artwork,
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = artist.name,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            item { VerticalSpacer(12.dp) }
        }

        item {
            SectionHeading(
                if (viewModel.credential == null) "为你推荐" else "根据你喜欢的音乐推荐",
            )
        }
        itemsIndexed(feed) { index, song ->
            SongLine(
                modifier = Modifier.animateItem(),
                title = song.title,
                subtitle = song.artist,
            artistSong = song,
                artwork = song.artwork,
                playing = viewModel.nowPlaying?.id == song.id,
                showDivider = index != feed.lastIndex,
                onClick = { viewModel.play(feed, index) },
            )
        }

        if (viewModel.hotPlaylists.isNotEmpty()) {
            item { VerticalSpacer(16.dp) }
            item { SectionHeading("推荐歌单") }
            items(viewModel.hotPlaylists) { playlist ->
                PlaylistLine(playlist) { onOpenPlaylist(playlist) }
            }
        }
    }
}

@Composable
private fun PlaylistLine(playlist: Playlist, onClick: () -> Unit) {
    SongLine(
        title = playlist.title,
        subtitle = buildString {
            append("歌单")
            if (playlist.playCount > 0) append(" · ${formatCount(playlist.playCount)}次播放")
            else if (playlist.creator.isNotBlank()) append(" · ${playlist.creator}")
        },
        artwork = playlist.artwork,
        onClick = onClick,
    )
}

// MARK: 播放列表（队列）

@Composable
fun QueueScreen(viewModel: AppViewModel, onOpenNowPlaying: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 6.dp,
            bottom = ContentBottomInset,
        ),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScreenTitle("播放列表", modifier = Modifier.weight(1f))
                if (viewModel.nowPlaying != null) {
                    RoundActionButton(
                        icon = Icons.Default.PlayArrow,
                        contentDescription = "正在播放",
                        onClick = onOpenNowPlaying,
                        size = 36.dp,
                        container = MaterialTheme.colorScheme.primary,
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            Text(
                text = if (viewModel.queue.isEmpty()) "还没有播放队列"
                else "共 ${viewModel.queue.size} 首 · 第 ${viewModel.currentIndex + 1} 首",
                modifier = Modifier.padding(horizontal = ScreenPadding),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (viewModel.queue.isEmpty()) {
            item { EmptyState("从歌单、榜单或搜索里点一首开始播放") }
        }
        itemsIndexed(viewModel.queue) { index, song ->
            SongLine(
                modifier = Modifier.animateItem(),
                title = song.title,
                subtitle = song.artist,
            artistSong = song,
                artwork = song.artwork,
                playing = index == viewModel.currentIndex,
                showDivider = index != viewModel.queue.lastIndex,
                onClick = {
                    viewModel.playFromQueue(index)
                    onOpenNowPlaying()
                },
            )
        }
    }
}

// MARK: 搜索

@Composable
fun SearchScreen(
    viewModel: AppViewModel,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenArtist: (ArtistRef) -> Unit,
    onOpenAlbum: (SearchItem) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 6.dp),
    ) {
        ScreenTitle("搜索", modifier = Modifier.padding(horizontal = ScreenPadding))
        TextField(
            value = viewModel.query,
            onValueChange = { viewModel.updateQuery(it) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp),
            placeholder = { Text("歌曲、歌手、专辑、歌单", fontSize = 14.sp) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                TextButton(onClick = { viewModel.submitSearch() }) { Text("搜索") }
            },
            shape = RoundedCornerShape(12.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(SearchKind.SONG, SearchKind.SINGER, SearchKind.ALBUM, SearchKind.PLAYLIST).forEach { kind ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { viewModel.submitSearch(viewModel.query, kind) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(kind.label(), fontSize = 13.sp)
                }
            }
        }
        ErrorLine(viewModel.searchError)

        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ContentBottomInset)) {
            if (viewModel.query.isBlank()) {
                if (viewModel.hotKeywords.isNotEmpty()) {
                    item { SectionHeading("热搜") }
                    items(viewModel.hotKeywords.take(8)) { keyword ->
                        Text(
                            text = keyword,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.submitSearch(keyword) }
                                .padding(horizontal = ScreenPadding, vertical = 10.dp),
                            fontSize = 15.sp,
                        )
                    }
                }
                if (viewModel.categories.isNotEmpty()) {
                    item { SectionHeading("歌单分类") }
                    items(viewModel.categories.take(14)) { category ->
                        Text(
                            text = "${category.group} · ${category.name}",
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.selectCategory(category) }
                                .padding(horizontal = ScreenPadding, vertical = 9.dp),
                            fontSize = 15.sp,
                        )
                    }
                }
                if (viewModel.categoryPlaylists.isNotEmpty()) {
                    item { SectionHeading(viewModel.activeCategory?.name ?: "分类歌单") }
                    items(viewModel.categoryPlaylists) { playlist ->
                        PlaylistLine(playlist) { onOpenPlaylist(playlist) }
                    }
                }
                if (viewModel.hotKeywords.isEmpty() && viewModel.categories.isEmpty()) {
                    item { EmptyState("输入关键词开始搜索") }
                }
            } else {
                itemsIndexed(viewModel.searchItems) { index, item ->
                    when (item.kind) {
                        SearchKind.SONG -> {
                            val songs = viewModel.searchItems.mapNotNull { it.song }
                            val songIndex = songs.indexOfFirst { it.id == item.id }
                            SongLine(
                                title = item.title,
                                subtitle = item.subtitle,
                                artwork = item.artwork,
                                                showDivider = false,
                                onClick = { if (songIndex >= 0) viewModel.play(songs, songIndex) },
                            )
                        }
                        SearchKind.SINGER -> SongLine(
                            title = item.title,
                            subtitle = "艺人",
                            artwork = item.artwork,
                            onClick = {
                                onOpenArtist(ArtistRef(item.id, item.mid, item.title, item.artwork))
                            },
                        )
                        SearchKind.ALBUM -> SongLine(
                            title = item.title,
                            subtitle = item.subtitle.ifBlank { "专辑" },
                            artwork = item.artwork,
                            onClick = { onOpenAlbum(item) },
                        )
                        SearchKind.PLAYLIST -> PlaylistLine(
                            Playlist(item.id, item.title, item.subtitle, artwork = item.artwork),
                        ) { onOpenPlaylist(Playlist(item.id, item.title, item.subtitle, artwork = item.artwork)) }
                        else -> Unit
                    }
                }
                if (viewModel.searchHasMore) {
                    item {
                        TextButton(
                            onClick = { viewModel.loadMoreSearch() },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (viewModel.searchLoading) "加载中…" else "加载更多") }
                    }
                }
                if (!viewModel.searchLoading && viewModel.searchItems.isEmpty() &&
                    viewModel.searchError == null
                ) {
                    item { EmptyState("没有找到结果") }
                }
            }
        }
    }
}

private fun SearchKind.label(): String = when (this) {
    SearchKind.SONG -> "单曲"
    SearchKind.SINGER -> "艺人"
    SearchKind.ALBUM -> "专辑"
    SearchKind.PLAYLIST -> "歌单"
    SearchKind.COMBINED -> "综合"
}

// MARK: 资料库

@Composable
fun LibraryScreen(
    viewModel: AppViewModel,
    onOpenLocal: () -> Unit,
    onOpenLiked: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenArtists: () -> Unit,
    onOpenAlbums: () -> Unit = {},
    onOpenDownloads: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenRecent: () -> Unit = {},
    onOpenStats: () -> Unit = {},
) {
    // 「我喜欢」卡片要用第一首歌的封面，所以进资料库时确保已拉过一遍喜欢列表。
    androidx.compose.runtime.LaunchedEffect(viewModel.credential) {
        viewModel.openLiked()
    }
    androidx.compose.runtime.LaunchedEffect(viewModel.playlistDetail, viewModel.likedSongs.size) {
        val detail = viewModel.playlistDetail
        android.util.Log.d(
            "LikedCover",
            "detail=${detail != null} fav=${detail?.playlist?.isFavorites} " +
                "first=${detail?.songs?.firstOrNull()?.title} art=${detail?.songs?.firstOrNull()?.artwork} " +
                "liked=${viewModel.likedSongs.size} likedFirst=${viewModel.likedSongs.firstOrNull()?.title} " +
                "chosen=${viewModel.likedCoverArtwork}",
        )
    }
    val covers = viewModel.myPlaylists
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 6.dp,
            bottom = ContentBottomInset,
        ),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScreenTitle("资料库", modifier = Modifier.weight(1f))
                RoundActionButton(Icons.Default.Sort, "排序", onClick = {},
                    size = 36.dp, container = MaterialTheme.colorScheme.surfaceVariant)
                Spacer(Modifier.width(8.dp))
                RoundActionButton(Icons.Default.MoreHoriz, "更多",
                    onClick = { if (viewModel.credential == null) onOpenLogin() else onOpenLiked() },
                    size = 36.dp, container = MaterialTheme.colorScheme.surfaceVariant)
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.clip(CircleShape).clickable(onClick = onOpenLogin)) {
                    Avatar(viewModel.profile?.avatar, 36)
                }
            }
            ErrorLine(viewModel.libraryError)
        }

        item {
            // 横向可滑动：之前是普通 Row，只放得下 take(2) 个歌单，收藏的歌单根本看不到。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 整行可横向滑动，放得下所有歌单（原来只放 take(2) 个）
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = ScreenPadding, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SquareCard(
                    title = "喜爱歌曲",
                    // 没有专门封面：用我喜欢里第一首歌的图。
                    artwork = viewModel.likedCoverArtwork,
                    size = 104.dp,
                    placeholder = {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Color(0xFFF2F2F2)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Star, null, tint = FavoriteRed,
                                modifier = Modifier.size(52.dp))
                        }
                    },
                    onClick = {
                        if (viewModel.credential == null) onOpenLogin() else onOpenLiked()
                    },
                )
                covers.forEach { playlist ->
                    SquareCard(
                        title = playlist.title,
                        // 「我喜欢」这张卡不要用歌单自带的 artwork（它要么是空串、要么是失效地址，
                        // 两种情况都画成灰底），直接用喜欢列表第一首歌的封面。
                        artwork = if (playlist.title.contains("喜欢")) {
                            viewModel.likedCoverArtwork
                        } else {
                            playlist.artwork?.takeIf { it.isNotBlank() }
                        },
                        size = 104.dp,
                        onClick = {
                            if (playlist.title.contains("喜欢")) onOpenLiked() else onOpenPlaylist(playlist)
                        },
                    )
                }
            }
        }

        item { VerticalSpacer(8.dp) }

        item { LibraryRow(Icons.AutoMirrored.Filled.QueueMusic, "播放列表") { onOpenQueue() } }
        item { RecentLibraryRow(onOpenRecent = onOpenRecent) }
        item { StatsLibraryRow(onOpenStats = onOpenStats) }
        item { LibraryRow(Icons.Default.Person, "艺人") { onOpenArtists() } }
        item { LibraryRow(Icons.Default.Album, "专辑") { onOpenAlbums() } }
        item { LibraryRow(Icons.Default.MusicNote, "歌曲") { onOpenLocal() } }
        item { LibraryRow(Icons.Default.ArrowDownward, "已下载", showDivider = false) { onOpenDownloads() } }

        if (viewModel.myPlaylists.isNotEmpty()) {
            item { VerticalSpacer(8.dp) }
            item { SectionHeading("最近添加") }
            item {
                Column(modifier = Modifier.padding(horizontal = ScreenPadding)) {
                    viewModel.myPlaylists.take(4).chunked(2).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            rowItems.forEach { playlist ->
                                SquareCard(
                                    title = playlist.title,
                                    artwork = if (playlist.title.contains("喜欢")) {
                                        viewModel.likedCoverArtwork
                                    } else {
                                        playlist.artwork?.takeIf { it.isNotBlank() }
                                    },
                                    size = 150.dp,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                            if (playlist.title.contains("喜欢")) onOpenLiked() else onOpenPlaylist(playlist)
                        },
                                )
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LibrarySectionScreen(viewModel: AppViewModel, destination: Destination.LibraryPage, onOpenAlbum: (Album) -> Unit = {}) {
    val back = backAction()
    if (destination.title == ListeningStats.PAGE_TITLE) {
        ListeningStatsScreen(viewModel = viewModel, onBack = { back?.invoke() })
        return
    }
    if (destination.title == FavoriteAlbums.ALBUMS_PAGE_TITLE) {
        FavoriteAlbumsScreen(viewModel = viewModel, onBack = { back?.invoke() }, onOpenAlbum = onOpenAlbum)
        return
    }
    if (destination.title == FavoriteAlbums.ARTISTS_PAGE_TITLE) {
        FollowedArtistsScreen(viewModel = viewModel, onBack = { back?.invoke() })
        return
    }
    if (destination.title == RecentPlays.PAGE_TITLE) {
        RecentPlaysScreen(
            viewModel = viewModel,
            onBack = { back?.invoke() },
            headerBar = { t, b -> HeaderBar(title = t, onBack = b) },
        )
        return
    }
    Column(modifier = Modifier.fillMaxSize()) {
        HeaderBar(title = destination.title, onBack = back)
        when (destination.title) {
            "艺人" -> {
                if (viewModel.followedArtists.isEmpty()) {
                    EmptyState("还没有关注的艺人")
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = ContentBottomInset),
                    ) {
                        items(viewModel.followedArtists) { artist ->
                            SongLine(
                                title = artist.name,
                                subtitle = "艺人",
                                artwork = artist.artwork,
                                onClick = {},
                            )
                        }
                    }
                }
            }
            "已下载" -> EmptyState("还没有下载的歌曲")
            else -> {
                if (viewModel.localTracks.isEmpty()) {
                    Column {
                        EmptyState(
                            if (viewModel.localScanning) "正在扫描本地音乐…"
                            else "设备上还没有可用的本地音乐",
                        )
                        TextButton(
                            onClick = { viewModel.loadLibrary() },
                            modifier = Modifier.padding(horizontal = ScreenPadding),
                        ) { Text("重新扫描") }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = ContentBottomInset),
                    ) {
                        itemsIndexed(viewModel.localTracks) { index, track ->
                            SongLine(
                                title = track.title,
                                subtitle = "${track.artist} · ${track.album}",
                                artwork = track.artwork,
                                                showDivider = index != viewModel.localTracks.lastIndex,
                                onClick = { viewModel.playLocal(viewModel.localTracks, index) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// MARK: 详情

@Composable
private fun HeaderBar(title: String, onBack: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { onBack?.invoke() }) { Text("返回") }
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 详情页顶部大封面：铺满宽度、底部渐变到页面背景。 */
@Composable
private fun DetailCover(artwork: String?, title: String, subtitle: String?, onBack: (() -> Unit)?) {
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
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DetailActions(
    songs: List<Song>,
    favorite: Boolean?,
    onToggleFavorite: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundActionButton(Icons.Default.Info, "简介", onClick = {},
            container = MaterialTheme.colorScheme.surfaceVariant)
        Spacer(Modifier.width(18.dp))
        RoundActionButton(
            icon = Icons.Default.PlayArrow,
            contentDescription = "播放全部",
            onClick = { if (songs.isNotEmpty()) {} },
            size = 62.dp,
            container = MaterialTheme.colorScheme.primary,
            tint = MaterialTheme.colorScheme.onPrimary,
        )
        Spacer(Modifier.width(18.dp))
        if (favorite != null && onToggleFavorite != null) {
            RoundActionButton(
                icon = if (favorite) Icons.Default.Check else Icons.Default.Star,
                contentDescription = if (favorite) "已收藏" else "收藏",
                onClick = onToggleFavorite,
                container = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

@Composable
fun PlaylistPageScreen(
    viewModel: AppViewModel,
    destination: Destination.PlaylistPage,
) {
    val back = backAction()
    // 详情页以前只接收导航参数、从来不触发加载，于是点任何歌单/专辑/艺人/榜单都是空页面。
    androidx.compose.runtime.LaunchedEffect(destination.id) {
        if (destination.id > 0) viewModel.openPlaylist(destination.id, destination.title)
    }
    val detail = viewModel.playlistDetail?.takeIf {
        destination.id == 0L || it.playlist.id == destination.id
    }
    val songs = detail?.songs.orEmpty()
    val liked = viewModel.playlistDetail?.playlist?.id
        ?.let { it in viewModel.playlistSubscriptions } ?: false

    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ContentBottomInset)) {
        item {
            DetailCover(
                artwork = detail?.playlist?.artwork ?: songs.firstOrNull()?.artwork,
                title = detail?.playlist?.title ?: destination.title,
                subtitle = if (songs.isNotEmpty()) "${songs.size} 首歌曲" else null,
                onBack = back,
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width(18.dp))
                RoundActionButton(
                    icon = Icons.Default.PlayArrow,
                    contentDescription = "播放全部",
                    onClick = { if (songs.isNotEmpty()) viewModel.play(songs, 0) },
                    size = 60.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(18.dp))
                if ((detail?.playlist?.id ?: 0) > 0) {
                    RoundActionButton(
                        icon = if (liked) Icons.Default.Check else Icons.Default.Star,
                        contentDescription = if (liked) "已收藏" else "收藏",
                        onClick = {
                            detail?.playlist?.let { viewModel.togglePlaylistSubscription(it) }
                        },
                        container = MaterialTheme.colorScheme.surfaceVariant,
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
                trailing = {
                    TextButton(onClick = { viewModel.toggleLiked(song) }) { Text("喜欢") }
                },
                onClick = { viewModel.play(songs, index) },
            )
        }
        if (viewModel.detailLoading && songs.isEmpty()) {
            item { EmptyState("正在加载…") }
        }
        if (viewModel.detailError != null && songs.isEmpty()) {
            item {
                Text(
                    text = viewModel.detailError.orEmpty(),
                    modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

/**
 * 「我喜欢」独立页面。
 *
 * 以前它复用 PlaylistPage(0)，detail 的过滤条件 `id == 0L` 恒真，
 * 会把上一个歌单的详情当成自己的内容显示；而且 id=0 的歌单详情接口会直接回 1000，
 * 界面上就出现「请先登录 QQ 音乐」这种误导性报错。现在用独立数据源。
 */
@Composable
fun LikedPageScreen(viewModel: AppViewModel, onLogin: () -> Unit) {
    val back = backAction()
    // 只有还没有「喜爱歌曲」快照时才拉一次：重复请求会让服务端返回不同顺序，
    // 卡片与列表就会各显示一首不同的歌（例如卡片是甲曲、列表却成了乙曲）。
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (viewModel.playlistDetail?.playlist?.isFavorites != true) viewModel.openLiked()
    }
    val detail = viewModel.playlistDetail?.takeIf { it.playlist.isFavorites }
    // 直接用 likedSongs 做唯一数据源：资料库卡片读的也是它，
    // 这样「卡片封面」和「列表第一行」在结构上不可能不一致。
    val songs = viewModel.likedSongs
    // 把「这一页真正渲染的第一首」的封面回填给卡片，两边从此同源。
    androidx.compose.runtime.LaunchedEffect(songs.firstOrNull()?.id) {
        viewModel.publishLikedFirstArtwork(songs.firstOrNull()?.artwork)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = ContentBottomInset),
    ) {
        item {
            DetailCover(
                artwork = detail?.playlist?.artwork ?: songs.firstOrNull()?.artwork ?: viewModel.likedSongs.firstOrNull()?.artwork,
                title = "喜爱歌曲",
                subtitle = if (songs.isNotEmpty()) "${songs.size} 首歌曲" else null,
                onBack = back,
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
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
                trailing = {
                    TextButton(onClick = { viewModel.toggleLiked(song) }) { Text("取消") }
                },
                onClick = { viewModel.play(songs, index) },
            )
        }
        if (viewModel.detailLoading && songs.isEmpty()) {
            item { EmptyState("正在读取「我喜欢」…") }
        }
        if (viewModel.detailError != null && songs.isEmpty()) {
            item {
                Column {
                    Text(
                        text = viewModel.detailError.orEmpty(),
                        modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                    )
                    Text(
                        "提示：登录态相关接口的返回码可以在「账号 → 接口自检」里看到。",
                        modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 4.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onLogin) { Text("重新登录") }
                        TextButton(onClick = { viewModel.openLiked() }) { Text("重试") }
                    }
                }
            }
        }
    }
}

@Composable
fun AlbumPageScreen(viewModel: AppViewModel, destination: Destination.AlbumPage) {
    val back = backAction()
    androidx.compose.runtime.LaunchedEffect(destination.mid) {
        viewModel.openAlbum(destination.mid)
    }
    val detail = viewModel.albumDetail
    val songs = detail?.songs.orEmpty()
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ContentBottomInset)) {
        item {
            DetailCover(
                artwork = detail?.album?.artwork,
                title = detail?.album?.title ?: destination.title,
                subtitle = detail?.album?.artist,
                onBack = back,
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                RoundActionButton(
                    icon = Icons.Default.PlayArrow,
                    contentDescription = "播放全部",
                    onClick = { if (songs.isNotEmpty()) viewModel.play(songs, 0) },
                    size = 60.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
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

@Composable
fun ArtistPageScreen(
    viewModel: AppViewModel,
    destination: Destination.ArtistPage,
    onOpenAlbum: (Album) -> Unit,
) {
    val back = backAction()
    androidx.compose.runtime.LaunchedEffect(destination.mid) {
        if (destination.mid.isNotEmpty()) viewModel.openArtist(destination.mid)
    }
    val detail = viewModel.singerDetail
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ContentBottomInset)) {
        item {
            DetailCover(
                artwork = detail?.artist?.artwork,
                title = detail?.artist?.name ?: destination.title,
                subtitle = detail?.let { "专辑 ${it.albumCount} 张 · 热门 ${it.songs.size} 首" },
                onBack = back,
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundActionButton(
                    icon = Icons.Default.PlayArrow,
                    contentDescription = "播放热门",
                    onClick = { detail?.songs?.takeIf { it.isNotEmpty() }?.let { viewModel.play(it, 0) } },
                    size = 60.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
                if (detail?.artist?.mid != null) {
                    Spacer(Modifier.width(18.dp))
                    val following = detail.artist.mid in viewModel.followedArtistMids
                    OutlinedButton(onClick = { viewModel.toggleArtistFollow(detail.artist) }) {
                        Text(if (following) "已关注" else "关注")
                    }
                }
            }
        }
        if (detail != null && detail.biography.isNotBlank()) {
            item {
                Text(
                    text = detail.biography.take(240),
                    modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 4.dp),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (viewModel.artistAlbums.isNotEmpty()) {
            item { SectionHeading("专辑") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = ScreenPadding),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(viewModel.artistAlbums) { album ->
                        SquareCard(
                            title = album.title,
                            artwork = album.artwork,
                            size = 128.dp,
                            onClick = { onOpenAlbum(album) },
                        )
                    }
                }
            }
        }
        item { SectionHeading("热门歌曲") }
        itemsIndexed(detail?.songs.orEmpty()) { index, song ->
            SongLine(
                title = song.title,
                subtitle = song.artist,
            artistSong = song,
                artwork = song.artwork,
                playing = viewModel.nowPlaying?.id == song.id,
                showDivider = false,
                onClick = { detail?.songs?.let { viewModel.play(it, index) } },
            )
        }
    }
}

@Composable
fun TopPageScreen(viewModel: AppViewModel, destination: Destination.TopPage) {
    val back = backAction()
    androidx.compose.runtime.LaunchedEffect(destination.id) {
        viewModel.openTop(destination.id)
    }
    val songs = viewModel.topSongs
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ContentBottomInset)) {
        item {
            DetailCover(
                artwork = songs.firstOrNull()?.artwork,
                title = destination.title,
                subtitle = if (songs.isNotEmpty()) "共 ${songs.size} 首" else null,
                onBack = back,
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                RoundActionButton(
                    icon = Icons.Default.PlayArrow,
                    contentDescription = "播放全部",
                    onClick = { if (songs.isNotEmpty()) viewModel.play(songs, 0) },
                    size = 60.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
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
        if (viewModel.detailLoading && songs.isEmpty()) item { EmptyState("正在加载…") }
    }
}
