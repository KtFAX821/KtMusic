package com.neomusic.qq.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.core.graphics.drawable.IconCompat
import com.google.common.collect.ImmutableList
import com.neomusic.qq.MainActivity

/**
 * 媒体通知 + Android 16 Live Updates（ColorOS 17 的流体云吃的就是这一层）。
 *
 * Media3 自带的 DefaultMediaNotificationProvider 的 createNotification 是 final，
 * 没法在它产出的通知上追加 setRequestPromotedOngoing(true)，而 ColorOS 16/17
 * 正是靠这个标志把媒体通知升级成流体云。所以这里自己拼一条 MediaStyle 通知。
 *
 * 封面优先用 MediaItem 里带的 artworkData；文本第一行歌名、第二行当前歌词；
 * 按钮：上一首 / 播放暂停 / 下一首 / 收藏。任何一步异常都退回 Media3 默认实现。
 */
class LiveMediaNotificationProvider(private val context: Context) : MediaNotification.Provider {

    private val fallback = androidx.media3.session.DefaultMediaNotificationProvider(context)

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification = runCatching {
        build(mediaSession, actionFactory)
    }.getOrElse {
        fallback.createNotification(mediaSession, customLayout, actionFactory, onNotificationChangedCallback)
    }

    override fun handleCustomCommand(
        session: MediaSession,
        action: String,
        extras: android.os.Bundle,
    ): Boolean = false

    private fun build(mediaSession: MediaSession, actionFactory: MediaNotification.ActionFactory): MediaNotification {
        android.util.Log.d("MediaNotif", "build title=${mediaSession.player.mediaMetadata.title} artist=${mediaSession.player.mediaMetadata.artist}")
        val player = mediaSession.player
        val meta = player.mediaMetadata
        val title = meta.title ?: "正在播放"
        val line = meta.artist ?: meta.subtitle ?: ""
        val openApp = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val likeIntent = PendingIntent.getBroadcast(
            context, 1,
            Intent(context, MediaActionReceiver::class.java).setAction(MediaActionReceiver.ACTION_LIKE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        ensureChannel()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(line)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(
                actionFactory.createMediaAction(mediaSession, IconCompat.createWithResource(context, android.R.drawable.ic_media_previous), "上一首", androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
            )
            .addAction(
                actionFactory.createMediaAction(mediaSession, IconCompat.createWithResource(context, android.R.drawable.ic_media_play), "播放/暂停", androidx.media3.common.Player.COMMAND_PLAY_PAUSE),
            )
            .addAction(
                actionFactory.createMediaAction(mediaSession, IconCompat.createWithResource(context, android.R.drawable.ic_media_next), "下一首", androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
            )
            .addAction(
                NotificationCompat.Action.Builder(
                    com.neomusic.qq.R.drawable.ic_like,
                    "收藏",
                    likeIntent,
                ).build(),
            )

        meta.artworkData?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                .getOrNull()
                ?.let(builder::setLargeIcon)
        }

        // Media3 提供的 MediaStyle 助手：内部会挂好 session token，不用自己取 compat token。
        builder.setStyle(
            MediaStyleNotificationHelper.MediaStyle(mediaSession).setShowActionsInCompactView(0, 1, 2),
        )

        var built = builder.build()
        if (Build.VERSION.SDK_INT >= 36) {
            built = promoted(built, title) ?: built
        }
        return MediaNotification(NOTIFICATION_ID, built)
    }

    /** Android 16：标记为「实时活动」，ColorOS 17 据此显示流体云。 */
    private fun promoted(base: Notification, title: CharSequence): Notification? = runCatching {
        val b = Notification.Builder.recoverBuilder(context, base)
        // setRequestPromotedOngoing 是 Android 16 新增的，个别 SDK 快照里签名还没暴露，
        // 用反射调用：拿到就走实时活动（流体云），拿不到就保持普通媒体通知。
        runCatching {
            Notification.Builder::class.java
                .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                .invoke(b, true)
        }
        runCatching {
            Notification.Builder::class.java
                .getMethod("setShortCriticalText", String::class.java)
                .invoke(b, title.toString())
        }
        val style = Notification.ProgressStyle()
        style.setStyledByProgress(false)
        b.setStyle(style)
        b.build()
    }.getOrNull()

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "播放控制", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                description = "系统媒体卡片与流体云"
            },
        )
    }

    private companion object {
        const val CHANNEL_ID = "neomusic_media"
        const val NOTIFICATION_ID = 1001
    }
}