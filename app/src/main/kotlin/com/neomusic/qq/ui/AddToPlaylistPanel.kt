package com.neomusic.qq.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「添加到歌单」浮层（紧凑版）。
 *
 * 尺寸比上一版小一圈：宽度上限 300dp（原来 360）、圆角 22dp（原来 28）、内边距 16dp（原来 22）、
 * 标题 17sp（原来 22）、歌单行 14sp、行内上下留白 9dp（原来 13），列表高度上限 200dp（原来 260）。
 *
 * 每行右侧有「移除」：点整行是加入，点右侧小字是从该歌单移除。
 * 两者都以「重新读一次歌单内容」判定成败，不信写接口的返回码。
 */
@Composable
fun AddToPlaylistPanel(viewModel: AppViewModel) {
    val song = viewModel.nowPlaying
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = viewModel.addToPlaylistOpen
    if (!visible.currentState && !visible.targetState) return

    val scrim by animateFloatAsState(
        targetValue = if (viewModel.addToPlaylistOpen) 1f else 0f,
        animationSpec = tween(if (viewModel.addToPlaylistOpen) 140 else 90),
        label = "addToPlaylistScrim",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.26f * scrim))
            .clickable(enabled = scrim > 0.5f) { viewModel.closeAddToPlaylist() },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visibleState = visible,
            enter = fadeIn(tween(140)) +
                scaleIn(initialScale = 0.92f, animationSpec = spring(dampingRatio = 0.78f, stiffness = 520f)) +
                slideInVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f)) { it / 26 },
            exit = fadeOut(tween(120)) +
                scaleOut(targetScale = 0.94f, animationSpec = tween(120)) +
                slideOutVertically(animationSpec = tween(120)) { it / 30 },
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clickable(enabled = false) {}
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xF21C1C1E))
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    text = "添加到歌单",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFF5F5F5),
                )
                Text(
                    text = song?.let { "${it.title} · ${it.artist}" } ?: "当前没有播放歌曲",
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = Color(0xFF9A9AA0),
                )

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Color(0xFF2A2A2D))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                    ) {
                        if (viewModel.newPlaylistName.isEmpty()) {
                            Text("新建歌单名称", fontSize = 13.sp, color = Color(0xFF77777D))
                        }
                        BasicTextField(
                            value = viewModel.newPlaylistName,
                            onValueChange = { viewModel.newPlaylistName = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                color = Color(0xFFF5F5F5),
                            ),
                            cursorBrush = SolidColor(Color(0xFF30C060)),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "新建",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF30C060),
                        modifier = Modifier
                            .clip(RoundedCornerShape(11.dp))
                            .clickable { viewModel.createPlaylistAndAdd() }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                    )
                }

                viewModel.addToPlaylistHint?.let { hint ->
                    Text(
                        text = hint,
                        modifier = Modifier.padding(top = 8.dp),
                        fontSize = 11.sp,
                        color = if (hint.startsWith("已")) Color(0xFF30C060) else Color(0xFFFF6B6B),
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(text = "我的歌单", fontSize = 11.sp, color = Color(0xFF8E8E93))
                Spacer(Modifier.height(2.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                    items(viewModel.myPlaylists, key = { it.id }) { playlist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { viewModel.addToPlaylist(playlist) }
                                .padding(horizontal = 4.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = playlist.title,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = Color(0xFFF5F5F5),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${playlist.trackCount} 首",
                                fontSize = 11.sp,
                                color = Color(0xFF8E8E93),
                            )
                            // 只有这首歌确实在该歌单里时才显示「移除」。
                            val dirId = if (playlist.dirid > 0) playlist.dirid else playlist.id
                            if (dirId in viewModel.playlistsContainingSong) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "移除",
                                    fontSize = 12.sp,
                                    color = Color(0xFFFF6B6B),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { viewModel.removeFromPlaylist(playlist) }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
