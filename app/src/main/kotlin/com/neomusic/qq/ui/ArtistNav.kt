package com.neomusic.qq.ui

import com.neomusic.qq.data.qq.Song

/**
 * 歌手名 → 打开歌手页的统一入口。
 *
 * 列表行只拿到「歌手名」字符串，拿不到 mid，所以用这张注册表注入回调：
 * `AppRoot` 注册，`SongLine` 消费。
 * - [openSong]：有整首歌对象时优先用（可用单曲详情兜底解析 singermid）；
 * - [open]：只有名字时用（按名字反查，公开接口目前取不到 id，仅作兜底）。
 */
object ArtistNavigator {
    var open: ((String) -> Unit)? = null
    var openSong: ((Song) -> Unit)? = null
}