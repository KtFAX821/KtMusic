package com.neomusic.qq.data.qq

import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream

/**
 * 加密逐字歌词解码适配层（已脱敏）。
 *
 * 开源版已移除所有硬编码专有密钥与第三方私有解密算法实现。
 * 如需支持加密歌词载荷，请通过 [MusicSourceConfig.qrcDecryptor] 注入外部解码器实现。
 */
object QrcDes {

    /**
     * 将十六进制加密载荷交给已注册的外部解码器解密并执行 zlib 解压。
     * 未注册外部解码器时抛出 [UnsupportedOperationException]。
     */
    fun decrypt(hex: String): String {
        val plain = decryptBytes(hex)
        val out = ByteArrayOutputStream()
        InflaterInputStream(plain.inputStream()).use { it.copyTo(out) }
        return out.toByteArray().decodeToString().removePrefix("\uFEFF")
    }

    /** 仅执行解码阶段（返回待解压字节流）；未配置外部插件时抛出异常由调用方优雅回退。 */
    internal fun decryptBytes(hex: String): ByteArray {
        val decryptor = MusicSourceConfig.qrcDecryptor
            ?: throw UnsupportedOperationException(
                "No external QRC decryptor registered in MusicSourceConfig.qrcDecryptor",
            )
        return decryptor(hex)
            ?: throw IllegalStateException("Registered QRC decryptor returned null")
    }
}
