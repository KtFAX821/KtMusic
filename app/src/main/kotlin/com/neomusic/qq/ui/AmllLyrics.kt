package com.neomusic.qq.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 原生 Jetpack Compose 逐字流体歌词视图。
 *
 * 视觉交互风格受 Apple Music-like Lyrics（AMLL）启发，全部布局、弹簧滚动、
 * 逐词排版与渐变扫光逻辑均为基于 Compose 的独立实现：
 * - 当前行锚定在容器高度的 35% 处；
 * - 远处歌词行按距离逐级降低不透明度并支持可选模糊；
 * - 支持带过冲回弹的弹簧换行滚动与逐词扫光渐变。
 */
private const val ANCHOR = 0.35f

/** 逐字推进的调试日志开关；日常必须关掉。 */
private const val SHOW_STEPPER_LOG = false

data class AmllLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    /** 逐字时间轴；为空时退回「整行按时间匀速推进」。 */
    val words: List<com.neomusic.qq.data.qq.QrcWord> = emptyList(),
) {
    val totalChars: Int get() = words.sumOf { it.text.length }.takeIf { it > 0 } ?: text.length

    /**
     * 这一行在 [positionMs] 时刻被点亮到第几个字符（0..1）。
     * 有逐字时间轴时按词推进、词内插值；否则整行线性。
     */
    fun revealAt(positionMs: Long): Float {
        if (words.isEmpty()) {
            val span = (endMs - startMs).coerceAtLeast(1L)
            return ((positionMs - startMs).toFloat() / span).coerceIn(0f, 1f)
        }
        var done = 0
        for (w in words) {
            when {
                positionMs >= w.endMs -> done += w.text.length
                positionMs <= w.startMs -> return done.toFloat() / totalChars
                else -> {
                    val span = (w.endMs - w.startMs).coerceAtLeast(1L)
                    val part = (positionMs - w.startMs).toFloat() / span
                    return (done + part * w.text.length) / totalChars
                }
            }
        }
        return 1f
    }
}

/** LRC 解析：多时间戳合并、去掉空行、给每行补 endMs。拿不到 QRC 时的退化路径。 */
fun parseAmllLyrics(raw: String, durationMs: Long): List<AmllLine> {
    if (raw.isBlank()) return emptyList()
    val offsetTag = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    val stamp = Regex("""\[(\d{1,2}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    val rawLines = raw.split('\n')
    var offsetMs = 0L
    for (line in rawLines) {
        val m = offsetTag.find(line.trim()) ?: continue
        offsetMs = m.groupValues[1].toLongOrNull() ?: 0L
        break
    }
    val out = ArrayList<AmllLine>()
    for (line in rawLines) {
        val times = stamp.findAll(line).map {
            val m = it.groupValues[1].toLongOrNull() ?: 0
            val s = it.groupValues[2].toLongOrNull() ?: 0
            val frac = it.groupValues[3].ifEmpty { "0" }.padEnd(3, '0').take(3).toLongOrNull() ?: 0
            (m * 60_000 + s * 1_000 + frac - offsetMs).coerceAtLeast(0L)
        }.toList()
        if (times.isEmpty()) continue
        val text = stamp.replace(line, "").trim()
        if (text.isEmpty()) continue
        times.forEach { out += AmllLine(it, 0, text) }
    }
    val sorted = out.sortedBy { it.startMs }
    return sorted.mapIndexed { i, line ->
        val next = sorted.getOrNull(i + 1)?.startMs ?: (durationMs.coerceAtLeast(line.startMs + 4_000))
        line.copy(endMs = next.coerceAtLeast(line.startMs + 400))
    }
}

@Composable
fun AmllLyrics(
    lines: List<AmllLine>,
    positionMs: androidx.compose.runtime.State<Long>,
    effects: LyricEffects = LyricEffects(),
    modifier: Modifier = Modifier,
    /** 点击某一句歌词 → 跳到这句的开始时间。 */
    onSeek: (Long) -> Unit = {},
) {
    if (lines.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无歌词", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        }
        return
    }
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    // 只有「当前行变了」才需要重组；进度每帧变化不应该引起重组。
    val activeIndex by remember(lines) {
        androidx.compose.runtime.derivedStateOf {
            lines.indexOfLast { it.startMs <= positionMs.value }.coerceAtLeast(0)
        }
    }

    var boxTop by remember { mutableStateOf(0) }
    BoxWithConstraints(
        modifier.fillMaxSize().onGloballyPositioned { pos ->
            boxTop = pos.positionInWindow().y.toInt()
        },
    ) {
        val anchorPx = with(density) { maxHeight.toPx() * ANCHOR }
        androidx.compose.runtime.LaunchedEffect(anchorPx, boxTop) {
            android.util.Log.d(
                "LyricAnchor",
                "boxTop=$boxTop boxHeight=${maxHeight.value.toInt()} anchor=${anchorPx.toInt()} " +
                    "expectScreenY=${boxTop + anchorPx.toInt()}",
            )
        }
        // 换行用**带过冲的弹簧**驱动：
        // 所以换行会略微越过目标再回弹。这里用 Animatable 逐帧 dispatchRawDelta，
        // 把 overshoot 做出来；dampingRatio 取 0.62 才看得见回弹。
        val shift = remember { Animatable(0f) }
        // 拉伸效果：滚动动画进行中给当前行一点纵向拉伸，结束后弹回
        var pulling by remember { androidx.compose.runtime.mutableStateOf(false) }
        // 首次对齐：直接跳到目标位置（没有动画），对齐前列表不可见，所以看不到「往上移」。
        var aligned by remember { androidx.compose.runtime.mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(lines) { aligned = false }
        LaunchedEffect(activeIndex, anchorPx) {
            if (anchorPx <= 0f) return@LaunchedEffect
            val target = activeIndex.coerceIn(0, lines.lastIndex)
            if (!aligned) {
                // 首帧：不做动画，直接量一次并对齐，然后把列表显出来。
                var item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                if (item == null) {
                    runCatching { listState.scrollToItem(target, 0) }
                    item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                }
                val d = (item?.offset ?: 0) - anchorPx
                if (kotlin.math.abs(d) >= 1f) listState.dispatchRawDelta(d.toFloat())
                aligned = true
                return@LaunchedEffect
            }
            var item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            if (item == null) {
                // 目标行不在可见范围：先无动画靠近，再算需要的位移。
                runCatching { listState.scrollToItem(target, 0) }
                item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            }
            val delta = (item?.offset ?: 0) - anchorPx
            if (kotlin.math.abs(delta) < 3f) return@LaunchedEffect
            shift.snapTo(0f)
            var last = 0f
            var maxAbs = 0f
            // 符号：dispatchRawDelta 正值会让 item.offset 变小（内容上移）。
            // 把 item.offset 从 o 推到 anchor，需要滚 o - anchor，也就是 delta 本身。
            val scrollSpec = if (effects.nativeScroll) {
                spring(dampingRatio = 0.62f, stiffness = 260f)
            } else {
                tween<Float>(durationMillis = 240, easing = FastOutSlowInEasing)
            }
            pulling = true
            shift.animateTo(targetValue = delta, animationSpec = scrollSpec) {
                val step = value - last
                last = value
                if (kotlin.math.abs(value) > maxAbs) maxAbs = kotlin.math.abs(value)
                listState.dispatchRawDelta(step)
            }
            // 弹簧落定后再量一次：换行瞬间行高/间距可能有 1~2px 误差，这里直接补掉，
            // 避免误差逐行累积（累积起来就是「一会儿太下、一会儿太上」）。
            pulling = false
            val settled = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            val residual = (settled?.offset ?: 0) - anchorPx
            if (kotlin.math.abs(residual) > 1f) listState.dispatchRawDelta(residual.toFloat())
            val finalItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            android.util.Log.d(
                "LyricSpring",
                "anchor=${anchorPx.toInt()} delta=${delta.toInt()} peak=${maxAbs.toInt()} overshoot=${(maxAbs - kotlin.math.abs(delta)).toInt()} " +
                    "residual=${residual.toInt()} finalOffset=${finalItem?.offset}",
            )
        }
        // 底部留出「锚点以下」的空白：否则最后几行没有足够内容可滚，永远上不到 35%。
        // 之前只留了 12dp，放到结尾时最后两句就卡在下面，和中间段落的位置对不上。
        val topSpace = if (lines.size == 1 && maxHeight.value > 0f) maxHeight * ANCHOR else 12.dp
        val bottomSpace = if (maxHeight.value <= 0f) 12.dp else maxHeight * (1f - ANCHOR) + 12.dp
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (aligned) 1f else 0f },
            contentPadding = PaddingValues(top = topSpace, bottom = bottomSpace),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(lines, key = { index, _ -> index }) { index, line ->
                val distance = index - activeIndex
                val active = distance == 0

                val alpha = when {
                    active -> 1f
                    kotlin.math.abs(distance) == 1 -> 0.35f
                    kotlin.math.abs(distance) == 2 -> 0.20f
                    else -> 0.10f
                }
                // 行缩放恒为 1.0。以前非当前行用 0.94，换行瞬间会整行缩一圈，
                // 用户看到的就是「播到一半突然小一号」。强调改为只靠亮度与字重。
                val rowScale = 1f
                val pullScaleY = if (effects.advanced && effects.pull && active && pulling) 1.07f else 1f
                val radius = effects.blurRadiusFor(distance)
                Box(
                    modifier = Modifier.maybeBlur(radius),
                ) {
                    // 加亮 / HDR / 中日文发光：在当前行下方先铺一层模糊同色副本。
                    if (active && (effects.lighterAlpha > 0f || effects.hdrAlpha > 0f || effects.glowAlpha(line.text) > 0f)) {
                        val glow = maxOf(effects.lighterAlpha, effects.hdrAlpha, effects.glowAlpha(line.text))
                        LyricRow(
                            line = line,
                            active = true,
                            positionMs = positionMs,
                            alpha = glow * 0.9f,
                            scale = rowScale,
                            pullScale = pullScaleY,
                            onSeek = {},
                            effects = effects,
                            glowLayer = true,
                        )
                    }
                    LyricRow(
                        line = line,
                        active = active,
                        positionMs = positionMs,
                        alpha = alpha,
                        scale = rowScale,
                        pullScale = pullScaleY,
                        onSeek = onSeek,
                        effects = effects,
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricRow(
    line: AmllLine,
    active: Boolean,
    positionMs: androidx.compose.runtime.State<Long>,
    alpha: Float,
    scale: Float,
    onSeek: (Long) -> Unit,
    effects: LyricEffects = LyricEffects(),
    glowLayer: Boolean = false,
    pullScale: Float = 1f,
) {
    // 所有行同字号同 lineHeight：行高恒定，锚点才不会被换行改变的行高带偏。
    val style = remember {
        TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold)
    }
    val dimColor = if (active) {
        MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val litColor = if (active) MaterialTheme.colorScheme.onBackground
    else MaterialTheme.colorScheme.onSurfaceVariant

    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val words = remember(line) { line.words.ifEmpty { synthesizeWords(line) } }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val widths = remember(line, style) {
        words.map { measurer.measure(it.text, style, softWrap = false).size.width.toFloat() }
    }
    val fadePx = with(density) { 12.dp.toPx() }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (glowLayer) Modifier.maybeBlur(GlowBlurRadius) else Modifier)
            // 只改透明度，不做任何缩放：
            // 同一句里字形大小必须完全一致（截图里两个 F 一个 25×39、一个 28×45，
            // 就是行缩放/pull 叠出来的）。需要强调就只动亮度与字重。
            .graphicsLayer { this.alpha = alpha }
            .pointerInput(line.startMs) { detectTapGestures { onSeek(line.startMs) } }
            .padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }
        if (active && words.isNotEmpty()) {
            val posMs = positionMs.value
            // 按词排版：先按词宽自己断行，断行后的顺序就是演唱顺序，
            // 这样换行的那一句不会出现「上下两行一起亮」（之前用横向渐变整段刷，
            // 渐变按 x 坐标取色，换行后两行各自从左边开始亮，看起来就是两行同时推进）。
            val rows = remember(words, widths, maxWidthPx) {
                val result = mutableListOf<MutableList<Int>>()
                var acc = 0f
                var current = mutableListOf<Int>()
                widths.forEachIndexed { index, w ->
                    if (current.isNotEmpty() && acc + w > maxWidthPx) {
                        result += current
                        current = mutableListOf()
                        acc = 0f
                    }
                    current += index
                    acc += w
                }
                if (current.isNotEmpty()) result += current
                result
            }
            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
                rows.forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                        row.forEach { i ->
                            val w = words[i]
                            val wordWidth = widths[i]
                            val litPx = when {
                                posMs >= w.endMs -> wordWidth
                                posMs <= w.startMs -> 0f
                                else -> wordWidth * ((posMs - w.startMs).toFloat() /
                                    (w.endMs - w.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                            }
                            if (litPx <= 0f) {
                                Text(w.text, style = style, color = dimColor, softWrap = false, maxLines = 1)
                            } else if (litPx >= wordWidth) {
                                Text(w.text, style = style, color = litColor, softWrap = false, maxLines = 1)
                            } else {
                                val (a, b) = wordFadeStops(litPx, wordWidth, fadePx)
                                // WordShineEffect：唱到这个词时，亮区前沿扫过一条白亮带。
                                val shine = if (effects.shineEnabled) {
                                    val p = (litPx / wordWidth).coerceIn(0f, 1f)
                                    val w0 = (p - 0.12f).coerceIn(0f, 1f)
                                    val w1 = p.coerceIn(0f, 1f)
                                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                                        0f to litColor,
                                        w0 to litColor,
                                        w1 to androidx.compose.ui.graphics.Color.White,
                                        (p + 0.06f).coerceIn(0f, 1f) to dimColor,
                                        1f to dimColor,
                                    )
                                } else {
                                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                                        0f to litColor, a to litColor, b to dimColor, 1f to dimColor,
                                    )
                                }
                                Text(
                                    w.text,
                                    style = style.copy(brush = shine),
                                    softWrap = false,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        } else if (active) {
            // 没有逐词时间轴：按**字符顺序**着色（一个字一个字推进），
            // 这样跨行也是按阅读顺序走，不会两行同时亮。
            val chars = remember(line) { line.totalChars }
            val revealed = androidx.compose.runtime.derivedStateOf {
                (line.revealAt(positionMs.value) * chars).toInt().coerceIn(0, chars)
            }
            val annotated = remember(line.text, revealed.value, dimColor, litColor) {
                androidx.compose.ui.text.buildAnnotatedString {
                    val split = revealed.value.coerceIn(0, line.text.length)
                    withStyle(androidx.compose.ui.text.SpanStyle(color = litColor)) {
                        append(line.text.substring(0, split))
                    }
                    withStyle(androidx.compose.ui.text.SpanStyle(color = dimColor)) {
                        append(line.text.substring(split))
                    }
                }
            }
            Text(
                text = annotated,
                style = style,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = line.text,
                style = style,
                color = litColor,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 间奏区间：当前行结束到下一行开始之间的空档达到 [thresholdMs] 时返回这段时间，
 * 这段时间界面不做任何额外装饰：刚唱完的那一句保持高亮直到下一句开始（「高亮等待」）。
 */
internal fun interludeRange(
    lines: List<AmllLine>,
    index: Int,
    thresholdMs: Long = 2_500,
): LongRange? {
    val current = lines.getOrNull(index) ?: return null
    val next = lines.getOrNull(index + 1) ?: return null
    val gap = next.startMs - current.endMs
    if (gap < thresholdMs) return null
    return current.endMs..next.startMs
}

/**
 * 逐词渐变的两个停靠点：亮色一直铺到 [a]，从 [a] 到 [b] 过渡，[b] 之后是暗色。
 *
 * 过渡带取「12dp 对应的像素」与「词宽的 25%」中的较大者——短词（比如 like 只有五六十像素）
 * 如果按固定像素算过渡带，两个停靠点会挤在一起甚至退化，渲染出来就是整词一个亮度，
 * 唱完才突然变亮（用户反馈的「闪一下」）。
 */
internal fun wordFadeStops(localLitPx: Float, wordWidthPx: Float, fadePx: Float): Pair<Float, Float> {
    if (wordWidthPx <= 0f) return 0f to 1f
    val fadeFrac = (fadePx / wordWidthPx).coerceAtLeast(0.25f)
    val localFrac = (localLitPx / wordWidthPx).coerceIn(0f, 1f)
    val a = (localFrac - fadeFrac).coerceIn(0f, 1f)
    val b = localFrac.coerceIn(0f, 1f)
    return a to b
}

/**
 * 为纯音乐提示或普通 LRC 行（无逐字 QRC 时间轴）按词/字合成连续的虚拟 QrcWord 时间轴，
 * 让纯音乐歌词与普通逐字歌词完全复用同一套平滑渐变扫光、WordShineEffect 与发光渲染管线。
 */
internal fun synthesizeWords(line: AmllLine): List<com.neomusic.qq.data.qq.QrcWord> {
    val text = line.text
    if (text.isEmpty()) return emptyList()
    val tokens = ArrayList<String>(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (isLatinWordChar(ch)) {
            val start = i
            while (i < text.length && isLatinWordChar(text[i])) i += 1
            if (i < text.length && text[i] == ' ') i += 1
            tokens.add(text.substring(start, i))
        } else {
            tokens.add(text.substring(i, i + 1))
            i += 1
        }
    }
    if (tokens.isEmpty()) return emptyList()
    val totalLen = tokens.sumOf { it.length }.coerceAtLeast(1)
    val span = (line.endMs - line.startMs).coerceAtLeast(1L)
    val out = ArrayList<com.neomusic.qq.data.qq.QrcWord>(tokens.size)
    var acc = 0
    for (idx in tokens.indices) {
        val tok = tokens[idx]
        val wStart = line.startMs + (span * acc) / totalLen
        acc += tok.length
        val wEnd = if (idx == tokens.lastIndex) {
            maxOf(line.endMs, wStart + 1L)
        } else {
            maxOf(line.startMs + (span * acc) / totalLen, wStart + 1L)
        }
        out.add(com.neomusic.qq.data.qq.QrcWord(wStart, wEnd, tok))
    }
    return out
}

private fun isLatinWordChar(ch: Char): Boolean =
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '\'' || ch == '-'
