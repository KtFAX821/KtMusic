package com.neomusic.qq.data.qq

/** 歌手引用。QQ 音乐的歌手主键是数字 singerid，接口调用需要 singermid。 */
data class ArtistRef(
    val id: Long,
    val mid: String?,
    val name: String,
    val artwork: String? = null,
)

data class Song(
    val id: Long,
    val mid: String,
    val title: String,
    val subtitle: String = "",
    val artists: List<ArtistRef> = emptyList(),
    val albumId: Long = 0,
    val albumMid: String? = null,
    val albumName: String = "",
    val durationMs: Long = 0,
    val mediaMid: String? = null,
    val unavailable: Boolean = false,
) {
    val artist: String get() = artists.joinToString(" / ") { it.name }.ifEmpty { "未知艺人" }

    val artwork: String?
        get() = albumMid
            ?.takeIf { it.isNotEmpty() }
            ?.let { mid ->
                val base = MusicSourceConfig.artworkBaseUrl.trim().trimEnd('/')
                if (base.isEmpty()) null else "$base/T002R500x500M000$mid.jpg"
            }
}

data class Playlist(
    val id: Long,
    val title: String,
    val creator: String = "",
    val creatorId: Long = 0,
    val artwork: String? = null,
    val trackCount: Int = 0,
    val isFavorites: Boolean = false,
    val isSubscribed: Boolean = false,
    val dirid: Long = 0,
    /** 播放次数。热推歌单的 `creator` 是账号 uin（数字），卡片上展示播放量更有意义。 */
    val playCount: Long = 0,
)

data class PlaylistDetail(
    val playlist: Playlist,
    val songs: List<Song>,
)

data class Album(
    val id: Long,
    val mid: String,
    val title: String,
    val artist: String = "",
    val artwork: String? = null,
    val publishDate: String? = null,
    val trackCount: Int = 0,
)

data class AlbumDetail(
    val album: Album,
    val songs: List<Song>,
)

data class SingerDetail(
    val artist: ArtistRef,
    val biography: String = "",
    val songs: List<Song> = emptyList(),
    val albumCount: Int = 0,
)

data class Lyric(
    val original: String = "",
    val translation: String = "",
)

/** 播放直链与到期时间。QQ 音乐的 vkey 有效期约 20 分钟，提前 4 分钟视为过期。 */
data class StreamUrl(
    val url: String,
    val quality: Quality,
    val expiresAt: Long,
)

data class TopList(
    val id: Int,
    val title: String,
    val subtitle: String = "",
    val cover: String? = null,
    val updateTime: String? = null,
    val trackCount: Int = 0,
)

data class Category(
    val id: Int,
    val name: String,
    val group: String,
)

enum class SearchKind(val t: Int) {
    COMBINED(0),
    SONG(0),
    SINGER(9),
    ALBUM(8),
    PLAYLIST(2),
}

data class SearchItem(
    val kind: SearchKind,
    val id: Long,
    val mid: String?,
    val title: String,
    val subtitle: String = "",
    val artwork: String? = null,
    val song: Song? = null,
)

data class SearchResult(
    val items: List<SearchItem>,
    val page: Int,
    val hasMore: Boolean,
)

/**
 * QQ 音乐按文件名前缀区分音质。
 *
 * 只有这三档是实测能真拿到的（下载文件验过码率与文件头）：
 * `M500`=128k MP3、`M800`=320k MP3、`F000`=FLAC（约 943kbps）。
 * 曾经写的 `A000`(APE)、`RS01`/`O801`(Hi-Res) 实测全部 404，公开接口没有这两档，
 * 所以界面上不再提供「Hi-Res」这种拿不到的选项。
 */
enum class Quality(
    val prefix: String,
    val ext: String,
    val label: String,
    val shortLabel: String,
) {
    STANDARD("M500", ".mp3", "标准（128k MP3）", "标准"),
    HIGH("M800", ".mp3", "高品质（320k MP3）", "高品质"),
    LOSSLESS("F000", ".flac", "无损（FLAC）", "无损");

    val fallbacks: List<Quality>
        get() = when (this) {
            STANDARD -> listOf(STANDARD)
            HIGH -> listOf(HIGH, STANDARD)
            LOSSLESS -> listOf(LOSSLESS, HIGH, STANDARD)
        }

    fun filename(songmid: String, mediaMid: String?): String =
        prefix + songmid + (mediaMid?.takeIf { it.isNotEmpty() } ?: songmid) + ext
}

sealed class QQMusicException(message: String) : Exception(message) {
    class NotLoggedIn : QQMusicException("请先登录 QQ 音乐。")
    class Unavailable(detail: String = "") :
        QQMusicException(if (detail.isEmpty()) "此歌曲当前没有可用的完整音源。" else detail)

    class Server(val code: Int, message: String? = null) :
        QQMusicException(message?.takeIf { it.isNotEmpty() } ?: "QQ 音乐请求失败（$code），请稍后重试。")

    class Http(val status: Int) : QQMusicException("QQ 音乐连接失败（HTTP $status），请稍后重试。")

    class Malformed : QQMusicException("QQ 音乐返回的数据无法读取，请重试。")
}
