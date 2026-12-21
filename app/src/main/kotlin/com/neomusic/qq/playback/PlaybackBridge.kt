package com.neomusic.qq.playback

/**
 * 播放器与界面之间的桥。
 *
 * 系统媒体卡片（ColorOS 流体云、锁屏、耳机按键）的「上一首 / 下一首」是走
 * `Player.seekToPrevious/NextMediaItem` 的，而我们的播放队列由 [com.neomusic.qq.ui.AppViewModel]
 * 自己维护（一次只给 ExoPlayer 一首歌）。所以这里放三个回调，由 ViewModel 注册，
 * 服务里的转发播放器收到系统指令时回调到界面层。
 */
object PlaybackBridge {
    /** 系统要求下一首 / 上一首。 */
    var onNext: (() -> Unit)? = null
    var onPrevious: (() -> Unit)? = null

    /** 系统卡片「收藏」按钮被点了（点击后转到界面层的 toggleLiked）。 */
    var onLike: (() -> Unit)? = null

    /** 当前正在唱的那一句歌词，同步给系统卡片（流体云）显示。 */
    @Volatile
    var currentLyric: String? = null

    /** 当前是否已经有歌曲在播（服务据此决定要不要进前台）。 */
    @Volatile
    var hasSession: Boolean = false
}