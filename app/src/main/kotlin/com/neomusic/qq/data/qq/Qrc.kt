package com.neomusic.qq.data.qq

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/** 逐字歌词里的一小段文字（一个词/一个字），时间为绝对毫秒。 */
data class QrcWord(val startMs: Long, val endMs: Long, val text: String)

/** 逐字歌词的一行：整行时间 + 词级时间轴。 */
data class QrcLine(val startMs: Long, val endMs: Long, val words: List<QrcWord>) {
    val text: String get() = words.joinToString("") { it.text }

    /**
     * 在 [positionMs] 时刻，这一行应该被高亮到第几个字符。
     *
     * 整行按「已唱完的词」整段点亮，正在唱的那个词内部再做线性插值。
     */
    fun revealedChars(positionMs: Long): Float {
        if (words.isEmpty()) return 0f
        var done = 0
        for (word in words) {
            when {
                positionMs >= word.endMs -> done += word.text.length
                positionMs <= word.startMs -> return done.toFloat()
                else -> {
                    val span = (word.endMs - word.startMs).coerceAtLeast(1)
                    val part = (positionMs - word.startMs).toFloat() / span
                    return done + part * word.text.length
                }
            }
        }
        return done.toFloat()
    }

    val totalChars: Int get() = words.sumOf { it.text.length }
}

/**
 * 逐字歌词载荷解码与解压（已脱敏）。
 *
 * - 若传入本身为明文 XML 或逐字歌词文本，直接解包返回；
 * - 若传入为十六进制加密载荷，则委托给 [MusicSourceConfig.qrcDecryptor]（由外部插件提供）
 *   解密后再尝试 raw deflate / zlib 解压；未注册插件时返回 null 并由上层优雅回退到 LRC。
 */
fun decodeQrcPayload(hex: String): String? {
    val trimmed = hex.trim()
    if (trimmed.isEmpty()) return null

    // 已是明文 XML 或标准逐字歌词格式时直接解包
    if (trimmed.contains("LyricContent=") || trimmed.startsWith("[")) {
        return unwrapLyricXml(stripBom(trimmed))
    }

    val clean = trimmed.filter { it != '\n' && it != '\r' && it != ' ' }
    if (clean.isEmpty() || clean.length % 2 != 0) return null

    // 委托外部可插拔解码器（开源版不内置专有密钥）
    val plain = runCatching { QrcDes.decryptBytes(clean) }.getOrNull() ?: return null
    inflate(plain, nowrap = true)?.let { return unwrapLyricXml(stripBom(it)) }
    inflate(plain, nowrap = false)?.let { return unwrapLyricXml(stripBom(it)) }
    return null
}

private fun stripBom(text: String): String = text.removePrefix("\uFEFF")

/**
 * 提取 Lyric_1 LyricContent="..." 中的歌词正文并反转义 XML 实体；
 * 若无外层 XML 包装则原样返回。
 */
private fun unwrapLyricXml(text: String): String {
    val marker = "LyricContent=\""
    val startIdx = text.indexOf(marker)
    if (startIdx < 0) return text
    val contentStart = startIdx + marker.length
    // QQ 音乐 QRC XML 的 LyricContent 属性值内部经常包含未转义的英文双引号 "（例如 "I rent a place on Cornelia Street"）。
    // 不能用 [^"]* 匹配，否则会在第一个引号处截断整首后续歌词；改为定位 Lyric_1 结束标签前的最后一个闭合引号。
    val closeTagMatch = Regex("""\"\s*/?>""").findAll(text, contentStart).lastOrNull()
    val contentEnd = closeTagMatch?.range?.first
        ?: text.lastIndexOf('"').takeIf { it >= contentStart }
        ?: return text
    return text.substring(contentStart, contentEnd)
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&#10;", "\n")
        .replace("&#13;", "\r")
        .replace("&amp;", "&")
}

private fun inflate(src: ByteArray, nowrap: Boolean): String? = runCatching {
    val inflater = Inflater(nowrap)
    inflater.setInput(src)
    val out = ByteArrayOutputStream(src.size * 4)
    val chunk = ByteArray(8192)
    var guard = 0
    while (!inflater.finished() && guard++ < 8192) {
        val n = inflater.inflate(chunk)
        if (n == 0) {
            if (inflater.needsInput() || inflater.needsDictionary()) break
            continue
        }
        out.write(chunk, 0, n)
    }
    inflater.end()
    out.toByteArray().toString(Charsets.UTF_8).takeIf { it.isNotBlank() }
}.getOrNull()

/**
 * 解析逐字歌词正文。
 *
 * 行格式：[行起始ms,行时长ms]词(词起始ms,词时长ms)...
 * 自动识别词时间是相对行首偏移还是绝对毫秒，并跳过元信息标签行。
 */
fun parseQrc(text: String): List<QrcLine> {
    if (text.isBlank()) return emptyList()
    val offsetTag = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    val lineHead = Regex("""^\[(\d+),(\d+)]""")
    val tag = Regex("""\((\d+),(\d+)\)""")
    var offsetMs = 0L
    val rawLines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    for (raw in rawLines) {
        val m = offsetTag.find(raw.trim()) ?: continue
        offsetMs = m.groupValues[1].toLongOrNull() ?: 0L
        break
    }
    val lines = ArrayList<QrcLine>()
    for (raw in rawLines) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("[ti:") || line.startsWith("[ar:") ||
            line.startsWith("[al:") || line.startsWith("[by:") || line.startsWith("[offset:")
        ) {
            continue
        }
        val head = lineHead.find(line) ?: continue
        val start = head.groupValues[1].toLongOrNull() ?: continue
        val dur = head.groupValues[2].toLongOrNull() ?: 0L
        val body = line.substring(head.range.last + 1)

        val parsed = ArrayList<Triple<String, Long, Long>>()
        var cursor = 0
        while (true) {
            val m = tag.find(body, cursor) ?: break
            val textPart = body.substring(cursor, m.range.first)
            val ws = m.groupValues[1].toLongOrNull() ?: 0L
            val wd = m.groupValues[2].toLongOrNull() ?: 0L
            if (textPart.isNotEmpty()) parsed += Triple(textPart, ws, wd)
            cursor = m.range.last + 1
        }

        // 仅当词首时间戳显著小于行首 start（相对行首偏移）时才加 base=start，
        // 避免前几句 start < dur 时把绝对时间戳误判为相对时间戳而重复叠加 start。
        val firstWs = parsed.firstOrNull()?.second ?: 0L
        val asRelative = start > 0L &&
            parsed.all { it.second <= dur + 50 } &&
            firstWs < start &&
            (start - firstWs) > 200L
        val base = if (asRelative) start else 0L
        val adjLineStart = (start - offsetMs).coerceAtLeast(0L)
        var words = parsed.map { (wordText, ws, wd) ->
            val wStart = (base + ws - offsetMs).coerceAtLeast(0L)
            val wEnd = (base + ws + wd.coerceAtLeast(1L) - offsetMs).coerceAtLeast(wStart + 1L)
            QrcWord(wStart, wEnd, wordText)
        }
        if (cursor < body.length && words.isNotEmpty()) {
            val tail = body.substring(cursor)
            if (tail.isNotEmpty()) {
                val last = words.last()
                words = words.dropLast(1) + last.copy(text = last.text + tail)
            }
        }
        val adjLineEnd = ((start + dur) - offsetMs).coerceAtLeast(
            words.lastOrNull()?.endMs ?: (adjLineStart + 1L),
        )
        if (words.isEmpty()) {
            val plainBody = tag.replace(body, "").trim()
            if (plainBody.isEmpty()) continue
            words = listOf(QrcWord(adjLineStart, adjLineEnd.coerceAtLeast(adjLineStart + 1L), plainBody))
        }
        lines += QrcLine(adjLineStart, adjLineEnd, words)
    }
    return lines.sortedBy { it.startMs }
}
