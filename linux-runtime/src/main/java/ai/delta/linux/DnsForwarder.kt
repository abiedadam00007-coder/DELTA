package ai.delta.linux

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * DELTA's in-app DNS forwarder.
 *
 * Android devices with Private DNS / app firewall policies refuse
 * outbound port 53 from app processes, so the glibc guest resolver cannot
 * reach public DNS. This forwarder listens on a high loopback port
 * (default 25353), answers DNS queries by resolving names through the
 * Android system resolver (netd, via InetAddress), and the guest-side
 * LD_PRELOAD hook (assets/delta-src/dns_hook.c) sends all getaddrinfo
 * traffic here.
 *
 * Protocol: plain DNS over UDP (query in, answer out). Supports A and
 * AAAA questions; everything else gets NXDOMAIN/empty answers.
 * Results are cached for DNS_CACHE_MS to survive bursts (apt, npm).
 */
class DnsForwarder(private val port: Int = DEFAULT_PORT) {

    @Volatile
    private var running = false
    private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    private data class CacheEntry(val expiresAt: Long, val v4: List<InetAddress>, val v6: List<InetAddress>)

    private val cache = LinkedHashMap<String, CacheEntry>()
    private val cacheLock = Any()

    fun isRunning(): Boolean = running

    /** Starts the forwarder. Returns false if the port is already taken. */
    fun start(): Boolean {
        if (running) return true
        return try {
            val s = DatagramSocket()
            s.reuseAddress = true
            s.bind(InetSocketAddress("127.0.0.1", port))
            socket = s
            running = true
            thread = Thread({ serve(s) }, "delta-dns-forwarder").apply {
                isDaemon = true
                start()
            }
            true
        } catch (t: Throwable) {
            running = false
            false
        }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        thread?.interrupt()
        thread = null
    }

    private fun serve(s: DatagramSocket) {
        val buf = ByteArray(2048)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                s.receive(packet)
                val query = buf.copyOfRange(0, packet.length)
                val response = handleQuery(query)
                if (response != null) {
                    s.send(DatagramPacket(response, response.size, packet.address, packet.port))
                }
            } catch (_: Exception) {
                // socket closed or transient error: keep serving while running
            }
        }
    }

    /** Returns the DNS response packet, or null to ignore the query. */
    internal fun handleQuery(query: ByteArray): ByteArray? {
        if (query.size < 12) return null
        val id = ((query[0].toInt() and 0xFF) shl 8) or (query[1].toInt() and 0xFF)
        val qdCount = ((query[4].toInt() and 0xFF) shl 8) or (query[5].toInt() and 0xFF)
        if (qdCount != 1) return null

        // Parse QNAME
        var off = 12
        val nameLabels = mutableListOf<String>()
        while (off < query.size) {
            val len = query[off].toInt() and 0xFF
            if (len == 0) { off++; break }
            if (len and 0xC0 != 0) { off += 2; break } // compression in question: bail
            if (off + 1 + len > query.size) return null
            nameLabels.add(String(query, off + 1, len, Charsets.ISO_8859_1))
            off += 1 + len
        }
        if (off + 4 > query.size) return null
        val qType = ((query[off].toInt() and 0xFF) shl 8) or (query[off + 1].toInt() and 0xFF)
        off += 4
        val questionSection = query.copyOfRange(12, off)
        val name = nameLabels.joinToString(".")

        if (qType != TYPE_A && qType != TYPE_AAAA) {
            // Not our business: answer with no records (NOERROR).
            return buildResponse(id, questionSection, emptyList(), emptyList(), qType)
        }

        val (v4, v6) = resolve(name)
        val answers = when (qType) {
            TYPE_A -> v4
            else -> v6
        }
        return buildResponse(id, questionSection, answers, emptyList(), qType)
    }

    private fun resolve(name: String): Pair<List<InetAddress>, List<InetAddress>> {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            cache[name]?.let { if (it.expiresAt > now) return it.v4 to it.v6 }
        }
        var v4: List<InetAddress> = emptyList()
        var v6: List<InetAddress> = emptyList()
        try {
            val all = InetAddress.getAllByName(name)
            v4 = all.filter { it is java.net.Inet4Address }
            v6 = all.filter { it is java.net.Inet6Address }
        } catch (_: Exception) {
            // NXDOMAIN / unresolvable: empty answer
        }
        synchronized(cacheLock) {
            if (cache.size > 256) {
                val it = cache.entries.iterator()
                while (it.hasNext() && cache.size > 128) it.next().let { e -> if (e.value.expiresAt <= now) it.remove() }
            }
            cache[name] = CacheEntry(now + DNS_CACHE_MS, v4, v6)
        }
        return v4 to v6
    }

    private fun buildResponse(
        id: Int,
        question: ByteArray,
        v4: List<InetAddress>,
        v6: List<InetAddress>,
        qType: Int
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        // Header
        out.write((id shr 8) and 0xFF); out.write(id and 0xFF)
        out.write(0x81); out.write(0x80) // response, recursion available, no error
        out.write(0x00); out.write(0x01) // QDCOUNT
        val anCount = (if (qType == TYPE_A) v4.size else v6.size)
        out.write((anCount shr 8) and 0xFF); out.write(anCount and 0xFF)
        out.write(0x00); out.write(0x00) // NSCOUNT
        out.write(0x00); out.write(0x00) // ARCOUNT
        // Question
        out.write(question)
        // Answers
        val addrs = if (qType == TYPE_A) v4 else v6
        val rdType = if (qType == TYPE_A) 1 else 28
        for (addr in addrs) {
            out.write(0xC0); out.write(0x00) // name pointer to question QNAME
            out.write((rdType shr 8) and 0xFF); out.write(rdType and 0xFF)
            out.write(0x00); out.write(0x01) // CLASS IN
            out.write(0x00); out.write(0x00); out.write(0x00) ; out.write(0x3C) // TTL 60
            val bytes = addr.address
            out.write((bytes.size shr 8) and 0xFF); out.write(bytes.size and 0xFF)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    companion object {
        const val DEFAULT_PORT = 25353
        const val DNS_CACHE_MS = 60_000L
        private const val TYPE_A = 1
        private const val TYPE_AAAA = 28
    }
}