package com.neomusic.qq.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 本地音乐条目。本地能力不依赖 QQ 音乐登录，退出账号后仍然可用。 */
data class LocalTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: Uri,
    val albumId: Long,
    val trackNumber: Int,
) {
    val artwork: String? get() = "content://media/external/audio/albumart/$albumId"
}

class LocalMusicLibrary(private val context: Context) {

    suspend fun scan(): List<LocalTrack> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TRACK,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val tracks = ArrayList<LocalTrack>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.ARTIST} COLLATE NOCASE ASC, "
                    + "${MediaStore.Audio.Media.ALBUM} COLLATE NOCASE ASC, "
                    + "${MediaStore.Audio.Media.TRACK} ASC",
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val albumIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val trackColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    tracks += LocalTrack(
                        id = id,
                        title = cursor.getString(titleColumn) ?: "未知曲目",
                        artist = cursor.getString(artistColumn) ?: "未知艺人",
                        album = cursor.getString(albumColumn) ?: "未知专辑",
                        durationMs = cursor.getLong(durationColumn),
                        uri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id,
                        ),
                        albumId = cursor.getLong(albumIdColumn),
                        trackNumber = cursor.getInt(trackColumn),
                    )
                }
            }
        }
        tracks
    }
}
