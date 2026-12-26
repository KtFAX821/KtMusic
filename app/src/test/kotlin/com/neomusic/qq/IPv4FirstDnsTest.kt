package com.neomusic.qq

import com.neomusic.qq.data.qq.FastAudioDataSource
import com.neomusic.qq.data.qq.IPv4FirstDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress

class IPv4FirstDnsTest {

    @Before
    fun setUp() {
        IPv4FirstDns.sCache.clear()
        IPv4FirstDns.sBadIps.clear()
        IPv4FirstDns.sFailedHost = null
    }

    @Test
    fun `parses dnspod semicolon-separated ipv4 response`() {
        val out = ArrayList<InetAddress>()
        IPv4FirstDns.parseDnspodText("112.90.246.10;112.90.246.11;invalid;999.1.1.1", out)
        assertEquals(2, out.size)
        assertEquals("112.90.246.10", out[0].hostAddress)
        assertEquals("112.90.246.11", out[1].hostAddress)
    }

    @Test
    fun `parses doh json answer array filtering by record type`() {
        val sample = """
            {
              "Status": 0,
              "Answer": [
                {"name": "example.com", "type": 5, "data": "alias.example.com."},
                {"name": "alias.example.com", "type": 1, "data": "203.0.113.10"},
                {"name": "alias.example.com", "type": 1, "data": "203.0.113.11"}
              ]
            }
        """.trimIndent()
        val out = ArrayList<InetAddress>()
        IPv4FirstDns.parseDohJson(sample, 1, out)
        assertEquals(2, out.size)
        assertEquals("203.0.113.10", out[0].hostAddress)
        assertEquals("203.0.113.11", out[1].hostAddress)
    }

    @Test
    fun `builds and parses rfc1035 udp dns query and compressed response`() {
        val txId = 0x42AB
        val query = IPv4FirstDns.buildUdpDnsQuery("u.y.qq.com", txId, qtype = 1)
        assertEquals(0x42, query[0].toInt() and 0xFF)
        assertEquals(0xAB, query[1].toInt() and 0xFF)
        assertEquals(0x01, query[2].toInt() and 0xFF) // RD=1
        assertEquals(0x01, query[5].toInt() and 0xFF) // QDCOUNT=1

        // Build a synthetic RFC 1035 DNS response with 1 question, 1 CNAME answer, and 2 A answers (using 0xC0 compression pointers)
        val resp = ByteArrayOutputStream()
        // Header: txId, flags=0x8180 (QR=1, RD=1, RA=1, NOERROR), QD=1, AN=3, NS=0, AR=0
        resp.write(byteArrayOf(
            0x42, 0xAB.toByte(),
            0x81.toByte(), 0x80.toByte(),
            0x00, 0x01,
            0x00, 0x03,
            0x00, 0x00,
            0x00, 0x00,
        ))
        // Question: u.y.qq.com IN A
        resp.write(query.copyOfRange(12, query.size))
        // Answer 1: CNAME (type 5) with compression pointer 0xC0 0x0C -> skipped
        resp.write(byteArrayOf(
            0xC0.toByte(), 0x0C,
            0x00, 0x05, 0x00, 0x01,
            0x00, 0x00, 0x00, 0x3C,
            0x00, 0x02, 0xC0.toByte(), 0x0C,
        ))
        // Answer 2: A record 203.205.255.185
        resp.write(byteArrayOf(
            0xC0.toByte(), 0x0C,
            0x00, 0x01, 0x00, 0x01,
            0x00, 0x00, 0x02, 0x58,
            0x00, 0x04,
            203.toByte(), 205.toByte(), 255.toByte(), 185.toByte(),
        ))
        // Answer 3: A record 203.205.255.186
        resp.write(byteArrayOf(
            0xC0.toByte(), 0x0C,
            0x00, 0x01, 0x00, 0x01,
            0x00, 0x00, 0x02, 0x58,
            0x00, 0x04,
            203.toByte(), 205.toByte(), 255.toByte(), 186.toByte(),
        ))

        val raw = resp.toByteArray()
        val out = ArrayList<InetAddress>()
        IPv4FirstDns.parseUdpDnsResponse(raw, raw.size, txId, expectedType = 1, out = out)
        assertEquals(2, out.size)
        assertEquals("203.205.255.185", out[0].hostAddress)
        assertEquals("203.205.255.186", out[1].hostAddress)

        // Mismatched txId must be ignored
        val wrongTx = ArrayList<InetAddress>()
        IPv4FirstDns.parseUdpDnsResponse(raw, raw.size, 0x9999, expectedType = 1, out = wrongTx)
        assertTrue(wrongTx.isEmpty())
    }

    @Test
    fun `extracts bad ip from exception message and filters cooled-down ip`() {
        val a1 = InetAddress.getByName("198.51.100.1")
        val a2 = InetAddress.getByName("198.51.100.2")

        IPv4FirstDns.markIpFailed("Failed to connect to dl.stream.qqmusic.qq.com/198.51.100.1:443")
        val filtered = IPv4FirstDns.filterBadIps(arrayListOf(a1, a2))
        assertEquals(1, filtered.size)
        assertEquals("198.51.100.2", filtered[0].hostAddress)

        // When all IPs are marked bad, filterBadIps falls back to returning original list rather than empty
        IPv4FirstDns.markIpFailed("198.51.100.2")
        val allBad = IPv4FirstDns.filterBadIps(arrayListOf(a1, a2))
        assertEquals(2, allBad.size)
    }

    @Test
    fun `returns ip literal directly without network lookup`() {
        val dns = IPv4FirstDns()
        val res = dns.lookup("127.0.0.1")
        assertEquals(1, res.size)
        assertEquals("127.0.0.1", res[0].hostAddress)
        assertTrue(IPv4FirstDns.isIpLiteral("127.0.0.1"))
        assertFalse(IPv4FirstDns.isIpLiteral("dl.stream.qqmusic.qq.com"))
    }

    @Test
    fun `builds ipv4 fallback cdn hosts when ws6 or dl6 fails`() {
        val candidates = FastAudioDataSource.buildCandidateHosts("ws6.stream.qqmusic.qq.com")
        assertEquals(3, candidates.size)
        assertEquals("ws6.stream.qqmusic.qq.com", candidates[0])
        assertEquals("dl.stream.qqmusic.qq.com", candidates[1])
        assertEquals("ws.stream.qqmusic.qq.com", candidates[2])

        val other = FastAudioDataSource.buildCandidateHosts("cdn.example.com")
        assertEquals(listOf("cdn.example.com"), other)
    }

    @Test
    fun `network change clears bad ips while preserving stale cache`() {
        val addr = InetAddress.getByName("198.51.100.9")
        IPv4FirstDns.sCache["stale-test.example.invalid"] = listOf(addr)
        IPv4FirstDns.markIpFailed("198.51.100.9")
        assertTrue(IPv4FirstDns.sBadIps.containsKey("198.51.100.9"))

        IPv4FirstDns.onNetworkChanged()
        assertTrue(IPv4FirstDns.sBadIps.isEmpty())
        assertEquals(listOf(addr), IPv4FirstDns.sCache["stale-test.example.invalid"])
    }

    @Test
    fun `mid-stream failover excludes failed cdn host and picks healthy ipv4 fallback`() {
        val candidates = FastAudioDataSource.buildCandidateHosts(
            initialHost = "isure.stream.qqmusic.qq.com",
            excludeHost = "isure.stream.qqmusic.qq.com",
        )
        assertEquals(3, candidates.size)
        assertFalse(candidates.contains("isure.stream.qqmusic.qq.com"))
        assertEquals("dl.stream.qqmusic.qq.com", candidates[0])
        assertEquals("ws.stream.qqmusic.qq.com", candidates[1])
    }
}
