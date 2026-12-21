package com.neomusic.qq.data.qq

/**
 * QQ 音乐网页登录态。
 *
 * 请求只需要三件东西：`uin`（QQ 号，微信登录时取 wxuin）、
 * `musicKey`（`qm_keyst` / `qqmusic_key`）、以及完整 Cookie 串
 * （播放地址与收藏接口还依赖其中的 `psrf_*` 票据）。
 *
 * 网页登录给的 `uin` 可能带 `o` 前缀（`uin=o0123456789`），因此只取数字部分。
 */
data class QQCredential(
    val uin: String,
    val musicKey: String,
    val cookie: String,
    /** 加密 uin：账号类接口（收藏歌单等）要的是这个，不是数字 uin。登录后补取。 */
    val encryptUin: String = "",
) {
    val userID: Long get() = uin.toLongOrNull() ?: 0L
    val isValid: Boolean get() = uin.isNotEmpty() && musicKey.isNotEmpty()

    companion object {
        internal fun pairsForDebug(raw: String): Map<String, String> = pairs(raw)

        private fun pairs(raw: String): Map<String, String> = raw
            .split(';')
            .mapNotNull { part ->
                val index = part.indexOf('=')
                if (index <= 0) return@mapNotNull null
                val name = part.substring(0, index).trim()
                val value = part.substring(index + 1).trim()
                if (name.isEmpty() || value.isEmpty()) null else name to value
            }
            .toMap()

        /**
         * 网页登录给的 uin 形如 `o0123456789`（`o` + 补齐的数字）。
         * 去掉前缀与前导 0，否则账号接口按 userid 查询会匹配不到。
         */
        private fun digits(raw: String?): String? {
            val cleaned = raw?.trim()?.removePrefix("o")?.removePrefix("O")?.filter { it.isDigit() }
                ?: return null
            val value = cleaned.toLongOrNull() ?: return null
            return value.toString().takeIf { it.length in 5..20 }
        }

        private fun ticket(values: Map<String, String>): String? =
            (values["qm_keyst"] ?: values["qqmusic_key"] ?: values["musickey"])
                ?.takeIf { it.length > 8 }

        /** 从 WebView / 浏览器复制的 Cookie 串解析，缺失账号或票据时返回 null。 */
        fun fromCookie(raw: String): QQCredential? {
            val values = pairs(raw)
            val uin = digits(values["uin"] ?: values["wxuin"]) ?: return null
            val key = ticket(values) ?: return null
            // 有些登录页会把 encrypt_uin 一起写进 cookie，能拿到就先存着，省一次请求。
            val euin = values["encrypt_uin"] ?: values["euin"]
            return QQCredential(uin = uin, musicKey = key, cookie = raw.trim(), encryptUin = euin.orEmpty())
        }

        /**
         * 登录页用来解释失败原因：返回缺失字段的说明，齐全时返回 null。
         * 只暴露字段名，不暴露票据内容。
         */
        fun missingFields(raw: String): String? {
            if (raw.isBlank()) return "没有读取到 Cookie"
            val values = pairs(raw)
            val uin = digits(values["uin"] ?: values["wxuin"])
            val key = ticket(values)
            return when {
                uin == null && key == null -> "缺少 uin 与 qm_keyst"
                uin == null -> "缺少 uin"
                key == null -> "缺少 qm_keyst / qqmusic_key"
                else -> null
            }
        }
    }
}

/** 从 cookie 里取加密 uin（`euin`，QQ 音乐就是这么存的）。 */
internal fun encryptUinFromCookie(raw: String): String? {
    val values = QQCredential.pairsForDebug(raw)
    return (values["euin"] ?: values["encrypt_uin"] ?: values["encryptUin"])
        ?.takeIf { it.isNotEmpty() }
}

/** 调试用：只列出 cookie 的键名，不含值，用来确认有没有 encrypt_uin 之类的字段。 */
internal fun cookieKeysForDebug(raw: String): List<String> =
    QQCredential.pairsForDebug(raw).keys.sorted()