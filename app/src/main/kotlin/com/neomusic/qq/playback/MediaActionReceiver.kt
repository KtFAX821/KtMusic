package com.neomusic.qq.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 系统媒体卡片上的自定义按钮（目前是「收藏」）落到这里。 */
class MediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_LIKE) PlaybackBridge.onLike?.invoke()
    }

    companion object {
        const val ACTION_LIKE = "com.neomusic.qq.action.LIKE"
    }
}