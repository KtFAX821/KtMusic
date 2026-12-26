package com.neomusic.qq.data.qq

import android.os.SystemClock
import okhttp3.Dns
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 高可用 IPv4 优先多协议并发 DNS 解析器（深度兼容 VPN 隧道 tun0 / 私人 DNS / 弱网环境）：
 * 1. 启动预热核心 API & CDN 域名（warmUpAsync），10 分钟新鲜缓存 0ms 命中，显著降低首播耗时；
 * 2. 系统 DNS 短超时快速路径（450ms），避免 VPN / Private DNS 卡死拖慢请求；
 * 3. 多协议并发竞速：
 *    - 原生 UDP DNS（RFC 1035 直连 223.5.5.5 / 119.29.29.29 / 1.1.1.1:53，绕过系统私人 DNS 与 HTTP 代理，10~40ms 极速响应）
 *    - DNSPod HTTPDNS（http://119.29.29.29/d，直连 Proxy.NO_PROXY）
 *    - AliDNS HTTP & HTTPS JSON（223.5.5.5 / 223.6.6.6，直连 Proxy.NO_PROXY）
 *    - Cloudflare & Google DoH（1.1.1.1 / 8.8.8.8，直连 Proxy.NO_PROXY）
 *    - 系统 DNS 兜底
 * 4. 坏 IP 5 分钟冷却表（sBadIps）+ 历史陈旧缓存兜底（sCache），断流/切网瞬间绝不轻易抛 UnknownHostException。
 */
class IPv4FirstDns : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.trim()
        if (host.isEmpty()) throw UnknownHostException(hostname)

        // 纯 IP 字面量直接返回，不走外部 DNS
        if (isIpLiteral(host)) {
            return runCatching { listOf(InetAddress.getByName(host)) }
                .getOrElse { throw UnknownHostException(host) }
        }

        val now = elapsedMs()
        val forceRefresh = consumeFailedHost(host)

        // 1. 命中新鲜缓存（且未被标记失败）：0ms 直接返回
        if (!forceRefresh) {
            val fresh = getFreshCached(host, now)
            if (fresh != null) return fresh
        }

        // 2. 非强制刷新时，先尝试短超时系统 DNS（450ms）
        if (!forceRefresh) {
            val sysFast = filterBadIps(resolveSysWithTimeout(host, SYS_FAST_TIMEOUT_MS))
            if (sysFast.any { it is Inet4Address }) {
                saveCache(host, sysFast, now)
                return sysFast
            }
        }

        // 3. 多协议并发竞速（UDP DNS + DNSPod HTTPDNS + AliDNS HTTP/HTTPS + Cloudflare/Google DoH + 系统 DNS）
        val racedV4 = filterBadIps(raceIpv4Sources(host, RACE_WAIT_MS))
        if (racedV4.isNotEmpty()) {
            saveCache(host, racedV4, now)
            return racedV4
        }

        // 4. 全部 IPv4 源无结果时，兜底尝试 IPv6 DoH + 系统 DNS
        val fallbackV6 = filterBadIps(raceIpv6Fallback(host, IPV6_WAIT_MS))
        if (fallbackV6.isNotEmpty()) {
            saveCache(host, fallbackV6, now)
            return fallbackV6
        }

        // 5. 终极兜底：使用历史缓存（即使已过新鲜 TTL），防止 VPN 瞬断触发 DNS 报错
        val stale = sCache[host]
        if (!stale.isNullOrEmpty()) {
            return filterBadIps(ArrayList(stale))
        }

        throw UnknownHostException(host)
    }

    companion object {
        private const val FRESH_TTL_MS = 600_000L // 10 分钟新鲜缓存
        private const val BAD_IP_COOLDOWN_MS = 300_000L // 5 分钟坏 IP 冷却
        private const val SYS_FAST_TIMEOUT_MS = 450L
        private const val UDP_TIMEOUT_MS = 1_200
        private const val RACE_WAIT_MS = 3_500L
        private const val IPV6_WAIT_MS = 1_800L
        private const val HTTP_CONNECT_TIMEOUT_MS = 2_500
        private const val HTTP_READ_TIMEOUT_MS = 2_500

        private val WARMUP_HOSTS = listOf(
            "u.y.qq.com",
            "u6.y.qq.com",
            "c.y.qq.com",
            "shc.y.qq.com",
            "y.qq.com",
            "y.gtimg.cn",
            "ws.stream.qqmusic.qq.com",
            "dl.stream.qqmusic.qq.com",
            "isure.stream.qqmusic.qq.com",
            "dl6.stream.qqmusic.qq.com",
            "ws6.stream.qqmusic.qq.com",
            "aqqmusic.tc.qq.com",
        )

        @JvmField
        val sCache: ConcurrentHashMap<String, List<InetAddress>> = ConcurrentHashMap()

        @JvmField
        val sBadIps: ConcurrentHashMap<String, Long> = ConcurrentHashMap()

        @JvmField
        @Volatile
        var sFailedHost: String? = null

        private val sCacheTime = ConcurrentHashMap<String, Long>()
        private val sWarmUpStarted = AtomicBoolean(false)
        private val sUdpTxId = AtomicInteger(0x1357)
        private val sLastNetChangeMs = AtomicLong(0L)
        private const val NET_CHANGE_DEBOUNCE_MS = 3_000L

        private val dnsExecutor = Executors.newCachedThreadPool(
            ThreadFactory { r ->
                Thread(r, "KtMusic-SmartDns").apply { isDaemon = true }
            },
        )

        /**
         * 异步预热核心 API / CDN / 封面域名到内存缓存，让首播与切歌阶段 DNS 耗时降至 0ms。
         */
        @JvmStatic
        fun warmUpAsync() {
            warmUpAsync(force = false)
        }

        @JvmStatic
        fun warmUpAsync(force: Boolean) {
            if (!force && !sWarmUpStarted.compareAndSet(false, true)) return
            sWarmUpStarted.set(true)
            val resolver = IPv4FirstDns()
            for (host in WARMUP_HOSTS) {
                dnsExecutor.execute {
                    runCatching { resolver.lookup(host) }
                }
            }
        }

        /**
         * 网络切换（Wi-Fi <-> 5G / VPN 重连）时调用：
         * 1. 清除坏 IP 冷却表（原网络不可达的 IP 在新运营商网络下可能正常）；
         * 2. 使新鲜缓存过期（保留 sCache 作为陈旧兜底），并立即在后台重新预热新网络的最优 IP。
         */
        @JvmStatic
        fun onNetworkChanged() {
            val now = elapsedMs()
            val prev = sLastNetChangeMs.get()
            if (prev > 0L && now - prev < NET_CHANGE_DEBOUNCE_MS) return
            if (!sLastNetChangeMs.compareAndSet(prev, now)) return
            sBadIps.clear()
            sCacheTime.clear()
            sFailedHost = null
            warmUpAsync(force = true)
        }

        @JvmStatic
        fun markHostFailed(host: String?) {
            val h = host?.trim()
            if (!h.isNullOrEmpty()) {
                sFailedHost = h
                sCacheTime.remove(h)
            }
        }

        @JvmStatic
        fun markIpFailed(msg: String?) {
            if (msg.isNullOrBlank()) return
            runCatching {
                val ip = extractIpFromMessage(msg) ?: return
                sBadIps[ip] = elapsedMs() + BAD_IP_COOLDOWN_MS
            }
        }

        @JvmStatic
        fun filterBadIps(list: ArrayList<InetAddress>?): ArrayList<InetAddress> {
            if (list == null || list.isEmpty() || sBadIps.isEmpty()) {
                return list ?: ArrayList()
            }
            val now = elapsedMs()
            val filtered = ArrayList<InetAddress>(list.size)
            for (addr in list) {
                val ip = addr.hostAddress
                if (ip != null) {
                    val until = sBadIps[ip]
                    if (until != null) {
                        if (now < until) continue
                        sBadIps.remove(ip)
                    }
                }
                filtered.add(addr)
            }
            return if (filtered.isNotEmpty()) filtered else list
        }

        @JvmStatic
        fun mergeUnique(target: ArrayList<InetAddress>, source: List<InetAddress>?) {
            if (source == null) return
            for (addr in source) {
                if (!target.contains(addr)) target.add(addr)
            }
        }

        @JvmStatic
        fun resolveSys(hostname: String): ArrayList<InetAddress> {
            val out = ArrayList<InetAddress>()
            runCatching {
                val all = InetAddress.getAllByName(hostname)
                val v6 = ArrayList<InetAddress>()
                for (addr in all) {
                    if (addr is Inet4Address) out.add(addr) else v6.add(addr)
                }
                out.addAll(v6)
            }
            return out
        }

        @JvmStatic
        fun resolveDoh(baseUrl: String, hostname: String, type: Int): ArrayList<InetAddress> {
            val out = ArrayList<InetAddress>()
            runCatching {
                val encoded = URLEncoder.encode(hostname, "UTF-8")
                val urlStr = "${baseUrl}${encoded}&type=$type"
                val text = fetchText(urlStr, acceptJson = true) ?: return out
                parseDohJson(text, type, out)
            }
            return out
        }

        internal fun resolveDnspod(hostname: String): ArrayList<InetAddress> {
            val out = ArrayList<InetAddress>()
            runCatching {
                val encoded = URLEncoder.encode(hostname, "UTF-8")
                val text = fetchText("http://119.29.29.29/d?dn=$encoded", acceptJson = false) ?: return out
                parseDnspodText(text, out)
            }
            return out
        }

        /**
         * 直接通过 UDP 53 端口发送标准 RFC 1035 A 记录查询，绕过系统 Private DNS 与 HTTP 代理。
         */
        internal fun resolveUdpDns(serverIp: String, hostname: String): ArrayList<InetAddress> {
            val out = ArrayList<InetAddress>()
            runCatching {
                val txId = sUdpTxId.incrementAndGet() and 0xFFFF
                val query = buildUdpDnsQuery(hostname, txId, qtype = 1)
                val server = InetAddress.getByName(serverIp)
                DatagramSocket().use { socket ->
                    socket.soTimeout = UDP_TIMEOUT_MS
                    val req = DatagramPacket(query, query.size, server, 53)
                    socket.send(req)
                    val buf = ByteArray(512)
                    val resp = DatagramPacket(buf, buf.size)
                    socket.receive(resp)
                    parseUdpDnsResponse(buf, resp.length, txId, expectedType = 1, out = out)
                }
            }
            return out
        }

        internal fun buildUdpDnsQuery(hostname: String, txId: Int, qtype: Int = 1): ByteArray {
            val baos = ByteArrayOutputStream(64)
            // Header: ID, Flags (RD=1 -> 0x0100), QDCOUNT=1, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
            baos.write((txId ushr 8) and 0xFF)
            baos.write(txId and 0xFF)
            baos.write(0x01)
            baos.write(0x00)
            baos.write(0x00)
            baos.write(0x01)
            baos.write(0x00); baos.write(0x00)
            baos.write(0x00); baos.write(0x00)
            baos.write(0x00); baos.write(0x00)
            // QNAME
            for (label in hostname.trimEnd('.').split('.')) {
                val bytes = label.toByteArray(Charsets.US_ASCII)
                if (bytes.isEmpty() || bytes.size > 63) continue
                baos.write(bytes.size)
                baos.write(bytes)
            }
            baos.write(0x00) // root terminator
            // QTYPE & QCLASS (IN = 1)
            baos.write((qtype ushr 8) and 0xFF)
            baos.write(qtype and 0xFF)
            baos.write(0x00)
            baos.write(0x01)
            return baos.toByteArray()
        }

        internal fun parseUdpDnsResponse(
            buf: ByteArray,
            length: Int,
            expectedTxId: Int,
            expectedType: Int,
            out: ArrayList<InetAddress>,
        ) {
            if (length < 12) return
            val txId = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
            if (txId != (expectedTxId and 0xFFFF)) return
            val flags = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
            // QR must be 1 (response), RCODE must be 0 (NOERROR)
            if ((flags and 0x8000) == 0 || (flags and 0x000F) != 0) return

            val qdCount = ((buf[4].toInt() and 0xFF) shl 8) or (buf[5].toInt() and 0xFF)
            val anCount = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
            if (anCount <= 0) return

            var pos = 12
            // Skip Question section
            repeat(qdCount) {
                pos = skipDnsName(buf, length, pos)
                if (pos < 0 || pos + 4 > length) return
                pos += 4 // QTYPE + QCLASS
            }
            // Parse Answer section
            repeat(anCount) {
                pos = skipDnsName(buf, length, pos)
                if (pos < 0 || pos + 10 > length) return
                val rtype = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                val rclass = ((buf[pos + 2].toInt() and 0xFF) shl 8) or (buf[pos + 3].toInt() and 0xFF)
                val rdLen = ((buf[pos + 8].toInt() and 0xFF) shl 8) or (buf[pos + 9].toInt() and 0xFF)
                pos += 10
                if (pos + rdLen > length) return
                if (rclass == 1 && rtype == expectedType) {
                    if ((expectedType == 1 && rdLen == 4) || (expectedType == 28 && rdLen == 16)) {
                        val raw = buf.copyOfRange(pos, pos + rdLen)
                        runCatching { InetAddress.getByAddress(raw) }.getOrNull()?.let { addr ->
                            if (!out.contains(addr)) out.add(addr)
                        }
                    }
                }
                pos += rdLen
            }
        }

        private fun skipDnsName(buf: ByteArray, length: Int, start: Int): Int {
            var pos = start
            var steps = 0
            while (pos < length && steps < 128) {
                val len = buf[pos].toInt() and 0xFF
                if (len == 0) return pos + 1
                if ((len and 0xC0) == 0xC0) {
                    return if (pos + 2 <= length) pos + 2 else -1
                }
                pos += 1 + len
                steps += 1
            }
            return -1
        }

        internal fun parseDnspodText(text: String, out: ArrayList<InetAddress>) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            for (part in clean.split(';')) {
                val ip = part.trim()
                if (isIpv4Literal(ip)) {
                    runCatching { InetAddress.getByName(ip) }.getOrNull()?.let { addr ->
                        if (!out.contains(addr)) out.add(addr)
                    }
                }
            }
        }

        internal fun parseDohJson(text: String, expectedType: Int, out: ArrayList<InetAddress>) {
            val root = Json.parseToJsonElement(text).jsonObject
            val answers = root["Answer"] as? JsonArray ?: return
            for (el in answers) {
                val item = el as? JsonObject ?: continue
                if (item["type"]?.jsonPrimitive?.intOrNull != expectedType) continue
                val data = item["data"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (data.isEmpty() || !isIpLiteral(data)) continue
                runCatching { InetAddress.getByName(data) }.getOrNull()?.let { addr ->
                    if (!out.contains(addr)) out.add(addr)
                }
            }
        }

        internal fun extractIpFromMessage(msg: String): String? {
            val slash = msg.indexOf('/')
            if (slash >= 0) {
                val start = slash + 1
                var end = start
                while (end < msg.length) {
                    val ch = msg[end]
                    if (ch == ' ' || ch == ')' || ch == ',' || ch == ':') break
                    end += 1
                }
                val candidate = msg.substring(start, end)
                if (candidate.length >= 7 && isIpLiteral(candidate)) return candidate
            }
            val trimmed = msg.trim()
            if (trimmed.length >= 7 && isIpLiteral(trimmed)) return trimmed
            return null
        }

        internal fun isIpv4Literal(s: String): Boolean {
            val parts = s.split('.')
            if (parts.size != 4) return false
            for (p in parts) {
                if (p.isEmpty() || p.length > 3) return false
                val n = p.toIntOrNull() ?: return false
                if (n !in 0..255) return false
            }
            return true
        }

        internal fun isIpLiteral(s: String): Boolean {
            if (isIpv4Literal(s)) return true
            if (s.contains(':')) {
                return s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
            }
            return false
        }

        private fun consumeFailedHost(host: String): Boolean {
            val failed = sFailedHost
            if (failed != null && failed.equals(host, ignoreCase = true)) {
                sFailedHost = null
                return true
            }
            return false
        }

        private fun getFreshCached(host: String, now: Long): List<InetAddress>? {
            val ts = sCacheTime[host] ?: return null
            if (now - ts >= FRESH_TTL_MS) return null
            val cached = sCache[host] ?: return null
            if (cached.isEmpty()) return null
            val filtered = filterBadIps(ArrayList(cached))
            return if (filtered.isNotEmpty()) filtered else null
        }

        private fun saveCache(host: String, addrs: List<InetAddress>, now: Long) {
            if (addrs.isEmpty()) return
            sCache[host] = ArrayList(addrs)
            sCacheTime[host] = now
        }

        private fun resolveSysWithTimeout(host: String, timeoutMs: Long): ArrayList<InetAddress> {
            val result = AtomicReference<ArrayList<InetAddress>?>(null)
            val latch = CountDownLatch(1)
            dnsExecutor.execute {
                try {
                    result.set(resolveSys(host))
                } finally {
                    latch.countDown()
                }
            }
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            return result.get() ?: ArrayList()
        }

        private fun raceIpv4Sources(host: String, maxWaitMs: Long): ArrayList<InetAddress> {
            val tasks: List<() -> ArrayList<InetAddress>> = listOf(
                { resolveUdpDns("223.5.5.5", host) },
                { resolveUdpDns("119.29.29.29", host) },
                { resolveUdpDns("1.1.1.1", host) },
                { resolveDnspod(host) },
                { resolveDoh("http://223.5.5.5/resolve?name=", host, 1) },
                { resolveDoh("https://223.5.5.5/resolve?name=", host, 1) },
                { resolveDoh("https://223.6.6.6/resolve?name=", host, 1) },
                { resolveDoh("https://1.1.1.1/dns-query?name=", host, 1) },
                { resolveDoh("https://8.8.8.8/resolve?name=", host, 1) },
                { resolveSys(host) },
            )
            val firstHit = AtomicReference<ArrayList<InetAddress>?>(null)
            val firstLatch = CountDownLatch(1)
            val allLatch = CountDownLatch(tasks.size)

            for (task in tasks) {
                dnsExecutor.execute {
                    try {
                        val raw = task()
                        val filtered = filterBadIps(raw)
                        val v4 = ArrayList<InetAddress>()
                        for (addr in filtered) {
                            if (addr is Inet4Address) v4.add(addr)
                        }
                        if (v4.isNotEmpty()) {
                            if (firstHit.compareAndSet(null, v4)) {
                                firstLatch.countDown()
                            } else {
                                // 后台将其他源的可用 IP 合并入缓存
                                val merged = ArrayList(sCache[host].orEmpty())
                                mergeUnique(merged, v4)
                                if (merged.isNotEmpty()) {
                                    sCache[host] = merged
                                    sCacheTime[host] = elapsedMs()
                                }
                            }
                        }
                    } finally {
                        allLatch.countDown()
                    }
                }
            }

            // 等待任意一个源成功，或全部任务结束（不超过 maxWaitMs）
            val deadline = elapsedMs() + maxWaitMs
            while (firstHit.get() == null && allLatch.count > 0L) {
                val remain = deadline - elapsedMs()
                if (remain <= 0L) break
                runCatching { firstLatch.await(minOf(remain, 100L), TimeUnit.MILLISECONDS) }
            }
            return firstHit.get() ?: ArrayList()
        }

        private fun raceIpv6Fallback(host: String, maxWaitMs: Long): ArrayList<InetAddress> {
            val tasks: List<() -> ArrayList<InetAddress>> = listOf(
                { resolveDoh("http://223.5.5.5/resolve?name=", host, 28) },
                { resolveDoh("https://223.5.5.5/resolve?name=", host, 28) },
                { resolveDoh("https://1.1.1.1/dns-query?name=", host, 28) },
                { resolveSys(host) },
            )
            val firstHit = AtomicReference<ArrayList<InetAddress>?>(null)
            val firstLatch = CountDownLatch(1)
            val allLatch = CountDownLatch(tasks.size)
            for (task in tasks) {
                dnsExecutor.execute {
                    try {
                        val filtered = filterBadIps(task())
                        if (filtered.isNotEmpty() && firstHit.compareAndSet(null, filtered)) {
                            firstLatch.countDown()
                        }
                    } finally {
                        allLatch.countDown()
                    }
                }
            }
            val deadline = elapsedMs() + maxWaitMs
            while (firstHit.get() == null && allLatch.count > 0L) {
                val remain = deadline - elapsedMs()
                if (remain <= 0L) break
                runCatching { firstLatch.await(minOf(remain, 100L), TimeUnit.MILLISECONDS) }
            }
            return firstHit.get() ?: ArrayList()
        }

        private fun fetchText(urlStr: String, acceptJson: Boolean): String? {
            val conn = (URL(urlStr).openConnection(Proxy.NO_PROXY) as? HttpURLConnection) ?: return null
            return try {
                conn.connectTimeout = HTTP_CONNECT_TIMEOUT_MS
                conn.readTimeout = HTTP_READ_TIMEOUT_MS
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "KtMusic/4.4.10 (Android)")
                if (acceptJson) {
                    conn.setRequestProperty("Accept", "application/dns-json")
                }
                if (conn.responseCode !in 200..299) return null
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
                    val sb = StringBuilder()
                    var line = br.readLine()
                    while (line != null) {
                        sb.append(line)
                        line = br.readLine()
                    }
                    sb.toString()
                }
            } finally {
                runCatching { conn.disconnect() }
            }
        }

        private fun elapsedMs(): Long = runCatching { SystemClock.elapsedRealtime() }
            .getOrElse { System.currentTimeMillis() }
    }
}
