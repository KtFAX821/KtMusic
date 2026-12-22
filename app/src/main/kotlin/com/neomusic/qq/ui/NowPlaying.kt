package com.neomusic.qq.ui

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import coil.compose.AsyncImage
import com.neomusic.qq.data.qq.Song

/** 正在播放页的三个面板：封面、歌词、队列。 */
private enum class NowPlayingPanel(val label: String) {
    ARTWORK("歌词"),
    LYRICS("队列"),
    QUEUE("封面");

    fun next(): NowPlayingPanel = when (this) {
        ARTWORK -> LYRICS
        LYRICS -> QUEUE
        QUEUE -> ARTWORK
    }
}

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
fun NowPlayingScreen(
    viewModel: AppViewModel,
    onClose: () -> Unit,
    sharedScope: SharedTransitionScope? = null,
    animatedScope: AnimatedVisibilityScope? = null,
) {
    // 星星的状态必须来自服务端：进播放页时确保喜欢列表已经加载过。
    androidx.compose.runtime.LaunchedEffect(viewModel.credential) { viewModel.ensureLikedForTile() }

    val song = viewModel.nowPlaying ?: return
    var panel by remember { mutableStateOf(NowPlayingPanel.ARTWORK) }
    var sliderValue by remember { mutableStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }

    // 封面进场用弹簧放大 + 淡入，对应 iOS 版从 mini player 放大到全屏的手感。
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val coverScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.86f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "coverEnter",
    )
    val coverAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(240),
        label = "coverAlpha",
    )
    val playScale by animateFloatAsState(
        targetValue = if (viewModel.isPlaying) 1f else 0.94f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
        label = "playScale",
    )

    LaunchedEffect(viewModel.positionMs, dragging) {
        if (!dragging) {
            sliderValue = if (viewModel.durationMs > 0) {
                (viewModel.positionMs.toFloat() / viewModel.durationMs).coerceIn(0f, 1f)
            } else {
                0f
            }
        }
    }

    // 收起改成「点」：顶部一枚 v 形按钮。拖动条和下拉手势都去掉了，
    // 因此打开/关闭全程没有拖动偏移，封面矩形插值（共享元素）能正常工作，
    // 不会再出现「封面脱离卡片单独飞」的画面。

    Box(modifier = Modifier.fillMaxSize()) {
    // 入场动画跑完再让网格淡入：那一帧只铺一张 16×16 放大图，成本几乎为零。
    var meshReady by remember { mutableStateOf(false) }
    // 以前这里 delay(340) 才把背景层放出来，再加 260ms 淡入，点进来要等半秒多才见到背景。
    // 现在第一帧就挂上，AGSL 的着色器在打开时编译一次即可（已经按 bitmap 缓存）。
    LaunchedEffect(Unit) { meshReady = true }
    // 播放器每 500ms 才给一次进度；插值成按帧推进，逐字高亮才不会一格一格跳。
    val smoothMs = rememberSmoothPositionState(viewModel.positionMs, viewModel.isPlaying)

    // 封面取色的氛围背景：封面放大模糊 + 聚类主色渐变团，五档风格由设置决定。
    AmbientBackground(
        palette = viewModel.ambientPalette,
        cover = viewModel.ambientCover,
        bitmap = viewModel.ambientBitmap,
        style = viewModel.ambientStyle,
        positionMs = smoothMs,
        showMesh = meshReady,
    )
    Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                ),
        ) {
            // 顶部只放一枚 v 形按钮：点击收起。没有拖动条，也不做下拉手势。
            Box(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "收起播放页",
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Compose 默认不裁剪子元素：歌词最后半行会画到容器外，压在歌名/时间那一行上。
            Box(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                // 三个面板之间也要有过渡，不能硬切：淡入 + 轻微位移，220ms。
                AnimatedContent(
                    targetState = panel,
                    transitionSpec = {
                        (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 18 })
                            .togetherWith(fadeOut(tween(150)))
                    },
                    label = "panel",
                    modifier = Modifier.fillMaxSize(),
                ) { shownPanel ->
                when (shownPanel) {
                    NowPlayingPanel.LYRICS -> AmllLyrics(
                        lines = remember(viewModel.qrcLines, viewModel.lyric, viewModel.durationMs) {
                            if (viewModel.qrcLines.isNotEmpty()) {
                                viewModel.qrcLines.map { q ->
                                    AmllLine(q.startMs, q.endMs, q.text, q.words)
                                }
                            } else {
                                parseAmllLyrics(
                                    viewModel.lyric?.original.orEmpty(),
                                    viewModel.durationMs,
                                )
                            }
                        },
                        positionMs = smoothMs,
                        effects = viewModel.lyricEffects,
                        modifier = Modifier.fillMaxSize(),
                        onSeek = { viewModel.seekTo(it) },
                    )
                    NowPlayingPanel.QUEUE -> QueuePanel(
                        queue = viewModel.queue,
                        currentIndex = viewModel.currentIndex,
                        onPick = { viewModel.playFromQueue(it) },
                        modifier = Modifier.fillMaxSize(),
                    )
                    NowPlayingPanel.ARTWORK -> BoxWithConstraints(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        // 这块槽位的高度是「余量」：上下都被拖动条、歌名、控件吃掉后可能比宽度还矮。
                        // 按宽度撑满的正方形会比父容器更高，向下溢出压住歌名，所以取短边当边长，
                        // 无论容器是竖屏、横屏还是被系统字体撑高，封面都装得下。
                        val side = if (maxHeight.value.isFinite()) minOf(maxWidth, maxHeight) else maxWidth
                        // 共享元素、进场缩放、圆角裁剪、缺图底色全部挂在外层容器上，位图节点只负责铺满。
                        // 之前这些效果全叠在同一个节点上，缩放/裁剪/底色的绘制顺序会让抗锯齿边缘
                        // 露出 surfaceVariant（浅色主题下是 0xFFF0F0F0），看起来就是封面外那圈白框。
                        Box(
                            modifier = Modifier
                                .size(side)
                                .then(sharedArtworkModifier(sharedScope, animatedScope))
                                .graphicsLayer {
                                    scaleX = coverScale
                                    scaleY = coverScale
                                    alpha = coverAlpha
                                }
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            AsyncImage(
                                model = song.artwork,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                }
                }
            }

            Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            fontSize = 22.sp,
                            lineHeight = 27.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = song.artist,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // 点歌手名直接进歌手页（通过 ViewModel 的统一跳转请求）。
                            modifier = Modifier.clickable {
                                viewModel.openArtist(song.artists.firstOrNull()?.mid, song.artist)
                            },
                        )
                    }
                    // 星星要反映真实状态：这首歌在我喜欢里就实心，否则空心。
                    val liked = viewModel.likedSongs.any { it.id == song.id }
                    IconButton(onClick = { viewModel.toggleLiked(song) }) {
                        Icon(
                            imageVector = if (liked) Icons.Filled.Star else Icons.Default.StarBorder,
                            contentDescription = if (liked) "取消喜爱" else "喜爱",
                            tint = if (liked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    // 添加到歌单：点开后面板顶部是「新建歌单」，下面是已有歌单。
                    IconButton(onClick = { viewModel.openAddToPlaylist() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = "添加到歌单",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                // 换成自绘轨道：M3 Slider 的拇指在 progress 顶到 1f 时会垂直贴在右端，
                // 视觉上就是「进度条右边多出一根竖条」，而这里也不想要 Slider 自带的 44dp 触摸高度。
                ScrubBar(
                    progress = sliderValue,
                    showThumb = dragging,
                    onScrub = {
                        dragging = true
                        sliderValue = it
                    },
                    onScrubEnd = {
                        dragging = false
                        viewModel.seekTo((sliderValue * viewModel.durationMs).toLong())
                    },
                )
                val remainingMs = syncedRemainingMs(viewModel.durationMs, viewModel.positionMs)
                // 时长未知时右侧留空；剩余不足一秒也按 0:00 显示，
                // 否则 formatRemaining 会拼出 -0:00 这种一眼是 bug 的读数，改公共函数会波及其它页面。
                val remainingText = when {
                    viewModel.durationMs <= 0L -> ""
                    remainingMs < 1_000L -> formatDuration(0L)
                    else -> formatRemaining(remainingMs)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(formatDuration(viewModel.positionMs), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        remainingText,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { viewModel.previous() }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "上一首",
                            modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { viewModel.togglePlayPause() }) {
                        Icon(
                            imageVector = if (viewModel.isPlaying) Icons.Default.Pause
                            else Icons.Default.PlayArrow,
                            contentDescription = if (viewModel.isPlaying) "暂停" else "播放",
                            modifier = Modifier.size(58.dp).scale(playScale),
                        )
                    }
                    IconButton(onClick = { viewModel.next() }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "下一首",
                            modifier = Modifier.size(34.dp))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    // 歌词面板改用底部图标（引言符号），顶部的文字按钮因此可以全部去掉。
                    IconButton(onClick = {
                        panel = if (panel == NowPlayingPanel.LYRICS) NowPlayingPanel.ARTWORK
                        else NowPlayingPanel.LYRICS
                    }) {
                        Icon(LyricsBubbleIcon, contentDescription = "歌词",
                            modifier = Modifier.size(22.dp),
                            tint = if (panel == NowPlayingPanel.LYRICS) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        panel = if (panel == NowPlayingPanel.QUEUE) NowPlayingPanel.ARTWORK
                        else NowPlayingPanel.QUEUE
                    }) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "队列",
                            modifier = Modifier.size(22.dp),
                            tint = if (panel == NowPlayingPanel.QUEUE) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    }
}

/** 拇指直径：只在拖动时出现，所以没必要为它常驻任何占位空间。 */
private val ScrubThumbSize = 12.dp

/**
 * 自绘细进度条。
 *
 * 换成自绘而不是继续用 Material3 的 Slider，是因为 Slider 的拇指在 value 顶到 1f 时会垂直停靠在
 * 轨道最右端，看起来就是进度条右侧凭空多出一根竖条；同时还带着 44dp 的最小触摸高度和内置内边距，
 * 跟这里紧凑的排版对不上。这里的可见部分永远只有 4dp 轨道 + 拖动中的圆点。
 */
@Composable
private fun ScrubBar(
    progress: Float,
    showThumb: Boolean,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playedColor = MaterialTheme.colorScheme.onBackground
    val restColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    // pointerInput 里的协程只在 key 变化时重建，直接捕获回调会一直用首次组合时的那份闭包；
    // 用 rememberUpdatedState 保证手势里调到的始终是最新回调，否则松手时 seek 到的是旧进度。
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            // 轨道只有 4dp，手指按不准：触摸区撑到 28dp，可见的仍然是一条细线。
            .height(28.dp)
            // 两个 pointerInput 节点是同一条链上的父子：拖动检测排在更内层，先于单击拿到未被消费的
            // down 事件，滑动手势才起得来；单击一旦移动超过阈值会被拖动检测的消费取消掉，不会双触发。
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        currentOnScrub((offset.x / size.width).coerceIn(0f, 1f))
                        currentOnScrubEnd()
                    }
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (size.width > 0) {
                            currentOnScrub((offset.x / size.width).coerceIn(0f, 1f))
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        // 用指针在轨道上的绝对比例，而不是累加 dragAmount：拖到边界再拖回来不会积累误差。
                        if (size.width > 0) {
                            currentOnScrub((change.position.x / size.width).coerceIn(0f, 1f))
                        }
                    },
                    onDragEnd = { currentOnScrubEnd() },
                    onDragCancel = { currentOnScrubEnd() },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val barWidth = maxWidth
        val fraction = progress.coerceIn(0f, 1f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(restColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(playedColor),
            )
        }
        if (showThumb) {
            Box(
                modifier = Modifier
                    // 两端各让出半个拇指宽度，圆点在 0 和 1 处才不会被顶出轨道。
                    .offset(x = (barWidth - ScrubThumbSize).coerceAtLeast(0.dp) * fraction)
                    .size(ScrubThumbSize)
                    .clip(CircleShape)
                    .background(playedColor),
            )
        }
    }
}

@Composable
private fun QueuePanel(
    queue: List<Song>,
    currentIndex: Int,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (queue.isEmpty()) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("队列为空", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val state = rememberLazyListState()
    LaunchedEffect(currentIndex) {
        if (currentIndex in queue.indices) {
            runCatching { state.animateScrollToItem(currentIndex) }
        }
    }
    LazyColumn(state = state, modifier = modifier.padding(horizontal = 16.dp)) {
        itemsIndexed(queue) { index, item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPick(index) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${index + 1}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(26.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        fontSize = 15.sp,
                        color = if (index == currentIndex) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onBackground,
                        fontWeight = if (index == currentIndex) FontWeight.SemiBold
                        else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.artist,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (index == currentIndex) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = "正在播放",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricPanel(text: String, positionMs: Long, modifier: Modifier = Modifier) {
    val lines = remember(text) { parseLrc(text) }
    if (lines.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("暂无歌词", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val activeIndex = lines.indexOfLast { it.first <= positionMs }.coerceAtLeast(0)
    val state = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        runCatching { state.animateScrollToItem(activeIndex) }
    }
    LazyColumn(
        state = state,
        modifier = modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(lines) { index, line ->
            Text(
                text = line.second.ifBlank { " " },
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = if (index == activeIndex) FontWeight.Bold else FontWeight.Normal,
                color = if (index == activeIndex) MaterialTheme.colorScheme.onBackground
                else Color.Gray.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
    }
}

internal fun parseLrc(text: String): List<Pair<Long, String>> {
    if (text.isBlank()) return emptyList()
    val pattern = Regex("""\[(\d{1,2}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    return text.lineSequence().mapNotNull { line ->
        val match = pattern.find(line) ?: return@mapNotNull null
        val minute = match.groupValues[1].toLongOrNull() ?: 0
        val second = match.groupValues[2].toLongOrNull() ?: 0
        val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0
        val content = line.substring(match.range.last + 1).trim()
        (minute * 60_000 + second * 1_000 + fraction) to content
    }.sortedBy { it.first }.toList()
}
