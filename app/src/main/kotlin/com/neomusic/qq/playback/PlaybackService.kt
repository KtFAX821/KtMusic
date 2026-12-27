package com.neomusic.qq.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.neomusic.qq.MainActivity
import com.neomusic.qq.NeoMusicApplication

/**
 * 后台播放服务：系统媒体卡片（ColorOS 流体云、锁屏、通知栏）的数据源。
 *
 * 之前这个服务几乎是个空壳——只有 `MediaSession.Builder(this, player).build()`，
 * 没有 sessionActivity、没有把「上一首 / 下一首」暴露给系统，系统拿到的可用指令里
 * 没有切歌能力，媒体卡片就退化成「只有标题和进度」，也谈不上流体云。
 *
 * 这里补三件事：
 * 1. [ForwardingPlayer] 把队列指令补上，并把系统发来的切歌回调到 [PlaybackBridge]（界面层维护队列）；
 * 2. `setSessionActivity`：点卡片回到播放页；
 * 3. 前台通知：由 Media3 的默认 provider 生成，封面/歌名/歌手/进度取自 MediaItem 的元数据。
 */
class PlaybackService : MediaSessionService() {
    private companion object {
        const val ACTION_LIKE = "com.neomusic.qq.action.LIKE"
    }
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val raw = (application as NeoMusicApplication).container.player
        val player = QueueForwardingPlayer(raw)
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val built = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .build()
        // 注意：不要用 setCustomLayout 加自定义按钮。实测系统在构建通知时会抛
        // IllegalArgumentException("You must specify an icon resource id to build a CustomAction")，
        // 用户看到的就是「一点播放直接退回桌面」。「收藏」改成由
        // LiveMediaNotificationProvider 自己拼一条带图标的通知动作来实现。
        setMediaNotificationProvider(LiveMediaNotificationProvider(this))
        session = built
        PlaybackBridge.hasSession = true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        com.neomusic.qq.ui.PlaybackResumeStore.saveNowSync(player)
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        // 播放器由 Application 持有、全进程共用，这里绝对不能 release()。
        session?.release()
        session = null
        PlaybackBridge.hasSession = false
        super.onDestroy()
    }

    /** 卡片上的「收藏」按钮回调。 */
    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // 用默认命令集再补一条自定义命令：不要拿 super 的结果去 buildUpon，
            // 也不要漏掉 player commands，否则部分系统版本会在 build() 时抛异常（表现为一播放就闪退）。
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon()
                .add(androidx.media3.session.SessionCommand(ACTION_LIKE, android.os.Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: androidx.media3.session.SessionCommand,
            args: android.os.Bundle,
        ): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
            if (customCommand.customAction == ACTION_LIKE) {
                PlaybackBridge.onLike?.invoke()
            }
            return com.google.common.util.concurrent.Futures.immediateFuture(
                androidx.media3.session.SessionResult(
                    androidx.media3.session.SessionResult.RESULT_SUCCESS,
                ),
            )
        }
    }

    /**
     * 让系统媒体卡片认为「可以上一首 / 下一首」，并把这两个动作转给界面层。
     * 不这么做的话，系统只会看到一首歌，切歌按钮是灰的。
     */
    private class QueueForwardingPlayer(player: Player) : ForwardingPlayer(player) {
        override fun getAvailableCommands(): Player.Commands {
            val extra = Player.Commands.Builder()
                .addAll(super.getAvailableCommands())
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .build()
            return extra
        }

        override fun hasNextMediaItem(): Boolean = true
        override fun hasPreviousMediaItem(): Boolean = true
        override fun hasNext(): Boolean = true

        /**
         * 把「当前歌词」叠到元数据上。系统媒体卡片（ColorOS 流体云）只显示 title 与 artist 两行，
         * 所以歌词占用 artist 那一行；没有歌词时退回歌手名。
         * 这里只改返回的元数据，不动播放器本身，避免 replaceMediaItem 触发重新 prepare。
         */



        private fun prepareLockScreenSwitch() {
            com.neomusic.qq.ui.LockScreenGuard.acquireTransitionWakeLock()
        }

        override fun play() {
            if (com.neomusic.qq.ui.LockScreenGaplessQueue.handleLockScreenPlayCommand(this)) {
                return
            }
            super.play()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady && com.neomusic.qq.ui.LockScreenGaplessQueue.handleLockScreenPlayCommand(this)) {
                return
            }
            super.setPlayWhenReady(playWhenReady)
        }

        override fun seekToNext() {
            prepareLockScreenSwitch()
            PlaybackBridge.onNext?.invoke()
        }

        override fun seekToNextMediaItem() {
            prepareLockScreenSwitch()
            PlaybackBridge.onNext?.invoke()
        }

        override fun seekToPrevious() {
            prepareLockScreenSwitch()
            PlaybackBridge.onPrevious?.invoke()
        }

        override fun seekToPreviousMediaItem() {
            prepareLockScreenSwitch()
            PlaybackBridge.onPrevious?.invoke()
        }


    }
}