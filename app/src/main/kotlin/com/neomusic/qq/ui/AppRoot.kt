package com.neomusic.qq.ui

import com.neomusic.qq.BuildConfig
import android.app.Activity
import com.neomusic.qq.data.qq.MusicSourceConfig
import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.ui.theme.NeoMusicTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("主页", Icons.Default.Home),
    QUEUE("播放列表", Icons.AutoMirrored.Filled.QueueMusic),
    LIBRARY("资料库", Icons.Default.LibraryMusic),
    SEARCH("搜索", Icons.Default.Search),
}

/** 玻璃 tab bar 的可测量高度：内容铺满整屏后，各种浮层用它做让位。 */
private val TabBarHeight = 62.dp

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
fun NeoMusicApp(viewModel: AppViewModel = viewModel()) {
    // Apple Music 的观感依赖黑白极简配色，所以这里不用系统动态取色。
    NeoMusicTheme(dynamicColor = false) {

        // 启动就把 AGSL 着色器编译好，进播放页不再黑一下。
        WarmUpLyricifyShader()
        var tab by remember { mutableStateOf(Tab.HOME) }
        var destination by remember { mutableStateOf<Destination>(Destination.Home) }

        // NowPlaying 覆盖层在上面，跳转时必须把它关掉，否则用户看不到歌手页。
        var showNowPlaying by remember { mutableStateOf(false) }

        // 任意界面请求的歌手页跳转在这里统一落地。
        LaunchedEffect(viewModel.artistRequest) {
            viewModel.consumeArtistRequest()?.let { (mid, name) ->
                destination = Destination.ArtistPage(mid, name)
                showNowPlaying = false
            }
        }
        var showLogin by remember { mutableStateOf(false) }
        val backdrop = remember { GlassBackdrop() }
        // 列表行的歌手名点击：注册一个「按名字开歌手页」的回调（见 ArtistNav.kt）。
        androidx.compose.runtime.SideEffect {
            ArtistNavigator.open = { name -> viewModel.openArtist(null, name) }
            ArtistNavigator.openSong = { song -> viewModel.openArtistOf(song) }
        }
        val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

        val inDetail = destination is Destination.PlaylistPage || destination is Destination.AlbumPage ||
            destination is Destination.ArtistPage || destination is Destination.TopPage ||
            destination is Destination.LibraryPage || destination is Destination.LikedPage ||
            destination is Destination.Account

        BackHandler(enabled = showLogin) { showLogin = false }
        BackHandler(enabled = !showLogin && showNowPlaying) { showNowPlaying = false }
        BackHandler(enabled = !showLogin && !showNowPlaying && inDetail) { destination = rootOf(tab) }

        val nowPlaying = viewModel.nowPlaying

        SharedTransitionLayout {
            val sharedScope = this
            Box(modifier = Modifier.fillMaxSize()) {
                // 内容铺满整屏：滚动时会从底部玻璃条底下穿过去，
                // 玻璃层才有真实内容可以折射（这正是液态玻璃的前提）。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .glassSource(backdrop),
                ) {
                    // 四个 tab 之间横向轻推 + 淡入淡出；进出详情页用更短的纯淡入淡出，
                    // 避免"从详情返回某个 tab"时也做左右滑动而显得错乱。
                    AnimatedContent(
                        targetState = destination,
                        transitionSpec = {
                            val from = tabRootOf(initialState)
                            val to = tabRootOf(targetState)
                            if (from != null && to != null && from != to) {
                                val forward = to.ordinal > from.ordinal
                                val dir = if (forward) 1 else -1
                                (
                                    slideInHorizontally(slideSpec) { width -> dir * width / 7 } +
                                        fadeIn(fadeSpec)
                                    ).togetherWith(
                                    slideOutHorizontally(slideSpec) { width -> -dir * width / 7 } +
                                        fadeOut(fadeOutSpec),
                                )
                            } else {
                                fadeIn(fadeSpec) togetherWith fadeOut(fadeOutSpec)
                            }
                        },
                        label = "tabRoot",
                        modifier = Modifier.fillMaxSize(),
                    ) { target ->
                        when (val current = target) {
                        Destination.Home -> HomeScreen(
                            viewModel = viewModel,
                            onOpenPlaylist = { destination = Destination.PlaylistPage(it.id, it.title) },
                            onOpenTop = { destination = Destination.TopPage(it.id, it.title) },
                            onOpenArtist = { destination = Destination.ArtistPage(it.mid ?: "", it.name) },
                            onOpenAccount = { destination = Destination.Account },
                        )
                        Destination.Queue -> QueueScreen(
                            viewModel = viewModel,
                            onOpenNowPlaying = { showNowPlaying = true },
                        )
                        Destination.Search -> SearchScreen(
                            viewModel = viewModel,
                            onOpenPlaylist = { destination = Destination.PlaylistPage(it.id, it.title) },
                            onOpenArtist = { destination = Destination.ArtistPage(it.mid ?: "", it.name) },
                            onOpenAlbum = { destination = Destination.AlbumPage(it.mid ?: "", it.title) },
                        )
                        Destination.Library -> LibraryScreen(
                            viewModel = viewModel,
                            onOpenLocal = { destination = Destination.LibraryPage("歌曲") },
                            onOpenLiked = {
                                if (viewModel.credential == null) showLogin = true
                                else destination = Destination.LikedPage
                            },
                            onOpenPlaylist = { destination = Destination.PlaylistPage(it.id, it.title) },
                            onOpenLogin = { showLogin = true },
                            onOpenArtists = { destination = Destination.LibraryPage("艺人") },
                            onOpenAlbums = { destination = Destination.LibraryPage(FavoriteAlbums.ALBUMS_PAGE_TITLE) },
                            onOpenDownloads = { destination = Destination.LibraryPage("已下载") },
                            onOpenQueue = {
                                tab = Tab.QUEUE
                                destination = Destination.Queue
                            },
                            onOpenRecent = { destination = Destination.LibraryPage(RecentPlays.PAGE_TITLE) },
                            onOpenStats = { destination = Destination.LibraryPage(ListeningStats.PAGE_TITLE) },
                        )
                        Destination.Account -> AccountScreen(
                            viewModel = viewModel,
                            onLogin = { showLogin = true },
                        )
                        Destination.LikedPage -> LikedPageScreen(
                            viewModel = viewModel,
                            onLogin = { showLogin = true },
                        )
                        is Destination.PlaylistPage -> PlaylistPageScreen(
                            viewModel = viewModel,
                            destination = current,
                        )
                        is Destination.AlbumPage -> AlbumPageScreenWithFav(viewModel, current)
                        is Destination.ArtistPage -> ArtistPageScreen(viewModel, current) {
                            destination = Destination.AlbumPage(it.mid, it.title)
                        }
                        is Destination.TopPage -> TopPageScreen(viewModel, current)
                        is Destination.LibraryPage -> LibrarySectionScreen(viewModel, current, onOpenAlbum = { album -> destination = Destination.AlbumPage(album.mid, album.title) })
                        }
                    }
                }

                // 底部悬浮层：错误提示 + 玻璃 tab bar。
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = navPadding),
                ) {
                    BottomTabBar(
                        selected = tab,
                        onSelect = {
                            tab = it
                            destination = rootOf(it)
                        },
                        backdrop = backdrop,
                    )
                }

                AnimatedContent(
                    targetState = showNowPlaying,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                    label = "nowPlaying",
                    modifier = Modifier.fillMaxSize(),
                ) { full ->
                    val animatedScope = this
                    if (full) {
                        NowPlayingScreen(
                            viewModel = viewModel,
                            onClose = { showNowPlaying = false },
                            sharedScope = sharedScope,
                            animatedScope = animatedScope,
                        )
                        // 添加到歌单的面板常驻组合树，显隐交给它内部的 AnimatedVisibility，
                        // 否则关掉的那一瞬间整块被移除，退出动画根本没机会播。
                        AddToPlaylistPanel(viewModel)
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            nowPlaying?.let { song ->
                                CapsuleMiniPlayer(
                                    title = song.title,
                                    subtitle = song.artist,
                                    artwork = song.artwork,
                                    isPlaying = viewModel.isPlaying,
                                    onOpen = { showNowPlaying = true },
                                    onToggle = { viewModel.togglePlayPause() },
                                    onNext = { viewModel.next() },
                                    modifier = Modifier.padding(
                                        bottom = navPadding + TabBarHeight + 10.dp,
                                    ),
                                    backdrop = backdrop,
                                    sharedScope = sharedScope,
                                    animatedScope = animatedScope,
                                )
                            }
                        }
                    }
                }

                // 错误提示要压在最上面（包括 mini player 之上），否则会被悬浮层挡住看不见。
                val playbackError = viewModel.playbackError
                if (playbackError != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp)
                            .padding(
                                bottom = navPadding + TabBarHeight + 8.dp +
                                    if (nowPlaying != null) 74.dp else 0.dp,
                            ),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = playbackError,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 14.dp, top = 8.dp, bottom = 8.dp),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            TextButton(onClick = { viewModel.consumePlaybackError() }) {
                                Text("关闭", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        if (showLogin) {
            LoginScreen(
                viewModel = viewModel,
                onClose = { showLogin = false },
                onCompleted = {
                    showLogin = false
                    viewModel.refreshHome()
                },
            )
        }
    }
}

private fun rootOf(tab: Tab): Destination = when (tab) {
    Tab.HOME -> Destination.Home
    Tab.QUEUE -> Destination.Queue
    Tab.LIBRARY -> Destination.Library
    Tab.SEARCH -> Destination.Search
}

/** 只有这四个根页面算「切 tab」；详情页进出走更短的纯淡入淡出。 */
private fun tabRootOf(destination: Destination): Tab? = when (destination) {
    Destination.Home -> Tab.HOME
    Destination.Queue -> Tab.QUEUE
    Destination.Library -> Tab.LIBRARY
    Destination.Search -> Tab.SEARCH
    else -> null
}

// 300ms 的轻推比整屏横移克制：既有方向感，又不会像翻页器。
private val slideSpec = tween<IntOffset>(durationMillis = 300, easing = FastOutSlowInEasing)
private val fadeSpec = tween<Float>(durationMillis = 240)
private val fadeOutSpec = tween<Float>(durationMillis = 190)

@Composable
private fun BottomTabBar(
    selected: Tab,
    onSelect: (Tab) -> Unit,
    backdrop: GlassBackdrop?,
) {
    Box(
        modifier = Modifier
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .fillMaxWidth(),
    ) {
        GlassPanel(
            backdrop = backdrop,
            // 原版是胶囊（两端半圆），不是圆角矩形。
            shape = CapsuleShape,
            tint = MaterialTheme.colorScheme.surface,
            alpha = glassAlpha(light = 0.86f, dark = 0.93f),
            modifier = Modifier.fillMaxWidth().height(TabBarHeight),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(horizontal = 5.dp)) {
                val slot = maxWidth / Tab.entries.size
                // 胶囊基本占满槽位，只留一点边——这是原先看着最舒服的尺寸。
                // 「方框」的观感来自 clickable 的矩形指示，那个已经关掉了，不需要靠缩小胶囊来解决。
                val pillInset = 3.dp
                // 选中胶囊是「同一枚在滑动」，而不是一个消失一个出现——切换时才有连续感。
                val highlight by animateDpAsState(
                    targetValue = slot * selected.ordinal + pillInset,
                    animationSpec = spring(
                        dampingRatio = 0.86f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "tabHighlight",
                )
                Box(
                    modifier = Modifier
                        .offset(x = highlight)
                        .width(slot - pillInset * 2)
                        .fillMaxHeight()
                        .padding(vertical = 6.dp)
                        .clip(CapsuleShape)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Tab.entries.forEach { tab ->
                        val active = tab == selected
                        // 未选中用 onBackground（高对比），只有选中才上主色；
                        // 之前用 onSurfaceVariant，深色下和背后内容糊在一起。
                        val tint by animateColorAsState(
                            targetValue = if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.92f),
                            animationSpec = tween(180),
                            label = "tabTint",
                        )
                        // indication = null：Material 默认的 ripple / hover 会画成矩形色块，
                        // 叠在胶囊上就是用户看到的那个「方框阴影」。iOS 本来也没有 ripple。
                        val interaction = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) { onSelect(tab) },
                            contentAlignment = Alignment.Center,
                        ) {
                            // 固定几何：图标槽 23dp、文字行高 13dp、间隔 3dp，总高 39dp。
                            // 之前用自适应 Column，图标矢量内部留白不同会让整组高度不同，
                            // 于是「搜索」那一格的图标与文字看起来比其它三个低。
                            Column(
                                modifier = Modifier.height(39.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Box(modifier = Modifier.height(23.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(23.dp),
                                        tint = tint,
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Box(modifier = Modifier.height(13.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = tab.label,
                                        fontSize = 10.sp,
                                        lineHeight = 13.sp,
                                        color = tint,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 读取外部已配置音源域名的登录 Cookie（域名列表由 MusicSourceConfig.cookieHosts 注入）。 */
private fun collectQQCookies(): String {
    val manager = CookieManager.getInstance()
    return MusicSourceConfig.cookieHosts
        .mapNotNull { host -> manager.getCookie(host)?.takeIf { it.isNotBlank() } }
        .distinct()
        .joinToString("; ")
}

/**
 * 登录页。
 *
 * QQ 音乐的网页登录会在 iframe 里完成，落地后票据才写进 Cookie，所以这里不再依赖用户
 * 手动点「完成」：每 1.5 秒读取一次 Cookie，解析出 uin + 票据就自动登录；
 * 同时保留手动粘贴 Cookie 的入口，并在失败时说明是哪个字段缺失。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(viewModel: AppViewModel, onClose: () -> Unit, onCompleted: () -> Unit) {
    var manualCookie by remember { mutableStateOf("") }
    var showManual by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("正在等待网页登录…") }
    var detected by remember { mutableStateOf<QQCredential?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
            webView = null
        }
    }

    LaunchedEffect(showManual) {
        if (showManual) return@LaunchedEffect
        while (true) {
            delay(1500)
            val cookie = collectQQCookies()
            val credential = QQCredential.fromCookie(cookie)
            if (credential != null) {
                detected = credential
                status = "已检测到登录，正在校验…"
                break
            }
            val missing = QQCredential.missingFields(cookie)
            status = if (cookie.isBlank()) "正在等待网页登录…" else "等待票据：$missing"
        }
    }

    LaunchedEffect(detected) {
        val credential = detected ?: return@LaunchedEffect
        viewModel.loginWithCredential(credential)
        if (viewModel.accountError == null) onCompleted()
        else status = viewModel.accountError ?: "登录校验失败"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text("关闭") }
            Text(
                text = "登录 QQ 音乐",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showManual = !showManual }) {
                Text(if (showManual) "网页登录" else "粘贴")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
            Spacer(Modifier.width(8.dp))
            Text(status, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }

        if (showManual) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    "在浏览器打开已配置的音源网页登录后，复制任意请求的 Cookie 头粘贴到下面。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = manualCookie,
                    onValueChange = { manualCookie = it },
                    label = { Text("Cookie") },
                    modifier = Modifier.fillMaxWidth().height(150.dp),
                )
                Spacer(Modifier.height(8.dp))
                val scope = rememberCoroutineScope()
                Button(onClick = {
                    scope.launch {
                        val parsed = QQCredential.fromCookie(manualCookie)
                        if (parsed == null) {
                            status = QQCredential.missingFields(manualCookie) ?: "Cookie 解析失败"
                        } else if (viewModel.loginWithCredential(parsed)) {
                            onCompleted()
                        } else {
                            status = viewModel.accountError ?: "登录校验失败"
                        }
                    }
                }) { Text("用此 Cookie 登录") }
                ErrorLine(viewModel.accountError)
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = true
                        // 手机 UA 下部分音源网页会引导下载 App、不展示登录表单；
                        // 用桌面 UA 打开网页版才能扫码登录，落地后 Cookie 一样写进 CookieManager。
                        settings.userAgentString =
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        webViewClient = WebViewClient()
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        val loginUrl = MusicSourceConfig.loginPageUrl.trim()
                        if (loginUrl.isNotEmpty()) loadUrl(loginUrl)
                        webView = this
                    }
                },
                update = { view ->
                    webView = view
                    CookieManager.getInstance().flush()
                },
            )
        }
    }
}

@Composable
fun AccountScreen(viewModel: AppViewModel, onLogin: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            // 自检会追加十几行结果，必须能滚，否则被底部玻璃条挡掉。
            .verticalScroll(rememberScrollState())
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ScreenTitle("账号", modifier = Modifier.weight(1f))
            TextButton(onClick = onLogin) { Text("登录") }
        }

        if (viewModel.credential == null) {
            Column(modifier = Modifier.padding(horizontal = ScreenPadding)) {
                Text(
                    "未登录。登录后可播放需要权限的歌曲、读取喜爱歌曲与收藏歌单。",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = onLogin) { Text("登录 QQ 音乐") }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(url = viewModel.profile?.avatar, size = 64)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(viewModel.profile?.nickname ?: viewModel.credential?.uin.orEmpty(),
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text("uin ${viewModel.credential?.uin}",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { viewModel.restartAccount() }) { Text("刷新") }
                TextButton(onClick = { viewModel.logout() }) { Text("退出") }
            }
        }
        ErrorLine(viewModel.accountError)

        SectionHeading("音质")
        listOf(
            com.neomusic.qq.data.qq.Quality.STANDARD,
            com.neomusic.qq.data.qq.Quality.HIGH,
            com.neomusic.qq.data.qq.Quality.LOSSLESS,
        ).forEach { quality ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.selectQuality(quality) }
                    .padding(horizontal = ScreenPadding, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(quality.label, fontSize = 15.sp, modifier = Modifier.weight(1f))
                if (viewModel.quality == quality) {
                    Text("使用中", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        SectionHeading("歌词背景")
        AmbientStyle.entries.forEach { style ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.selectAmbient(style) }
                    .padding(horizontal = ScreenPadding, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(style.label, fontSize = 15.sp, modifier = Modifier.weight(1f))
                if (viewModel.ambientStyle == style) {
                    Text("使用中", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        SectionHeading("歌曲缓存")
        listOf(0 to "关闭", 1024 to "1 GB", 2048 to "2 GB").forEach { (mb, label) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.updateCacheLimit(mb) }
                    .padding(horizontal = ScreenPadding, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, fontSize = 15.sp, modifier = Modifier.weight(1f))
                if (viewModel.cacheLimitMb == mb) {
                    Text("使用中", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Text(
            "已用 ${viewModel.cacheUsedBytes() / 1024 / 1024} MB" +
                if (viewModel.cacheLimitMb == 0) "（缓存已关闭）" else "（下次启动生效）",
            modifier = Modifier.padding(horizontal = ScreenPadding),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(8.dp))
        SectionHeading("播放动效")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { viewModel.updateFadeEnabled(!viewModel.fadeEnabled) }
                .padding(horizontal = ScreenPadding, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("播放/暂停淡入淡出", fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(
                if (viewModel.fadeEnabled) "已开启" else "已关闭",
                fontSize = 12.sp,
                color = if (viewModel.fadeEnabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(8.dp))
        LyricEffectSettingsSection(viewModel)

        Spacer(Modifier.height(8.dp))
        SectionHeading("应用更新")
        val updateCtx = androidx.compose.ui.platform.LocalContext.current
        LibraryRow(
            icon = Icons.Filled.CloudDownload,
            title = "检查更新 (v${BuildConfig.VERSION_NAME})",
            onClick = { GitHubUpdater.checkManual(updateCtx as? Activity) },
        )

        Spacer(Modifier.height(8.dp))
        SectionHeading("接口自检")
        Text(
            "登录后各接口的返回码与条数。播放不出声、我喜欢为空时，先看这里。",
            modifier = Modifier.padding(horizontal = ScreenPadding),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = { viewModel.runDiagnostics() },
                enabled = !viewModel.diagnosticsBusy && viewModel.credential != null,
            ) { Text(if (viewModel.diagnosticsBusy) "检测中…" else "运行自检") }
            Spacer(Modifier.width(10.dp))
            Text(
                "uin=${viewModel.credential?.uin ?: "-"}  " +
                    "key=${viewModel.credential?.musicKey?.length ?: 0}B",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        viewModel.diagnostics.forEach { line ->
            Text(
                text = line,
                modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 1.dp),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = if (line.contains("✗")) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "数据来自 QQ 音乐的公开 Web 接口。本地音乐与播放不依赖登录，凭据只保存在本机加密存储中。",
            modifier = Modifier.padding(horizontal = ScreenPadding),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(ContentBottomInset))
    }
}

@Composable
fun Avatar(url: String?, size: Int) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNullOrBlank()) {
            Icon(Icons.Default.AccountCircle, null, tint = Color.Gray,
                modifier = Modifier.size((size * 0.7f).dp))
        } else {
            coil.compose.AsyncImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
        }
    }
}