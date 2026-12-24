package com.misterdownloadmanager.android.engine

import android.content.Context
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight RFC 6762 mDNS responder answering A / ANY queries for `vdm.local.`
 * across both Router Wi-Fi (`wlan*`) and Direct Phone Hotspot (`swlan*`, `ap*`, `softap*`).
 */
class MdnsResponder(
    private val context: Context? = null,
    val hostName: String = "vdm.local",
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var socket: MulticastSocket? = null
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var currentIpProvider: () -> String? = { null }
    private val announceExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vdm-mdns-announce").apply { isDaemon = true }
    }

    fun isRunning(): Boolean = running.get()

    fun start(ipv4Provider: () -> String?) {
        currentIpProvider = ipv4Provider
        if (running.getAndSet(true)) {
            announceNow()
            return
        }
        val thread = Thread({
            runLoop()
        }, "vdm-mdns-responder").apply { isDaemon = true }
        workerThread = thread
        thread.start()
    }

    fun announceNow() {
        val ip = currentIpProvider() ?: return
        val sock = socket ?: return
        announceExecutor.execute {
            runCatching {
                val payload = buildMdnsARecordResponse(0, hostName, ip)
                val group = InetAddress.getByName(MDNS_MULTICAST_IP)
                sock.send(DatagramPacket(payload, payload.size, group, MDNS_PORT))
            }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { socket?.close() }
        socket = null
        workerThread = null
    }

    private fun runLoop() {
        var sock: MulticastSocket? = null
        try {
            sock = MulticastSocket(null).apply {
                reuseAddress = true
                timeToLive = 255
                bind(InetSocketAddress(MDNS_PORT))
            }
            socket = sock

            val groupAddr = InetAddress.getByName(MDNS_MULTICAST_IP)
            joinEligibleInterfaces(sock, groupAddr)

            // Send unsolicited mDNS announcement on startup
            currentIpProvider()?.let { ip ->
                runCatching {
                    val announce = buildMdnsARecordResponse(0, hostName, ip)
                    sock.send(DatagramPacket(announce, announce.size, groupAddr, MDNS_PORT))
                }
            }

            val buf = ByteArray(1500)
            var consecutiveErrors = 0
            while (running.get() && !sock.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(packet)
                    consecutiveErrors = 0
                } catch (_: SocketException) {
                    break
                } catch (_: Throwable) {
                    consecutiveErrors++
                    if (!running.get() || sock.isClosed || consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) break
                    val backoffMs = minOf(100L shl (consecutiveErrors - 1).coerceAtMost(5), 2_000L)
                    runCatching { Thread.sleep(backoffMs) }
                    continue
                }

                val parsed = parseDnsQuery(packet.data, packet.length) ?: continue
                if (!parsed.isQuery) continue
                val matchesHost = parsed.questions.any { q ->
                    q.name.equals(hostName, ignoreCase = true) &&
                        (q.qType == TYPE_A || q.qType == TYPE_ANY)
                }
                if (!matchesHost) continue

                val senderIp = (packet.address as? Inet4Address)?.hostAddress
                val replyIp = resolveBestReplyIp(senderIp) ?: currentIpProvider() ?: continue
                val txId = if (parsed.unicastRequested) parsed.transactionId else 0
                val response = buildMdnsARecordResponse(txId, hostName, replyIp)

                val destAddr = if (parsed.unicastRequested) packet.address else groupAddr
                val destPort = if (parsed.unicastRequested) packet.port else MDNS_PORT
                runCatching {
                    sock.send(DatagramPacket(response, response.size, destAddr, destPort))
                }
            }
        } catch (err: Throwable) {
            context?.let {
                VdmLogger.warn(it, "MDNS", "mDNS responder stopped (${err.javaClass.simpleName}: ${err.message})")
            }
        } finally {
            running.set(false)
            runCatching { sock?.close() }
            socket = null
        }
    }

    private fun joinEligibleInterfaces(sock: MulticastSocket, groupAddr: InetAddress) {
        val groupSock = InetSocketAddress(groupAddr, MDNS_PORT)
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || !iface.supportsMulticast()) continue
                val name = iface.name.lowercase(Locale.US)
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) continue
                runCatching {
                    sock.joinGroup(groupSock, iface)
                }
            }
        }.onFailure {
            @Suppress("DEPRECATION")
            runCatching { sock.joinGroup(groupAddr) }
        }
    }

    private fun resolveBestReplyIp(senderIp: String?): String? {
        if (senderIp.isNullOrBlank()) return currentIpProvider()
        val senderPrefix = senderIp.substringBeforeLast('.', "")
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
        if (interfaces != null && senderPrefix.isNotBlank()) {
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (host.substringBeforeLast('.', "") == senderPrefix) {
                            return host
                        }
                    }
                }
            }
        }
        return currentIpProvider()
    }

    companion object {
        const val MDNS_MULTICAST_IP = "224.0.0.251"
        const val MDNS_PORT = 5353
        const val TYPE_A = 1
        const val TYPE_ANY = 255
        const val CLASS_IN = 1
        private const val MAX_CONSECUTIVE_ERRORS = 10

        internal data class DnsQuestion(
            val name: String,
            val qType: Int,
            val qClass: Int,
        )

        internal data class ParsedDnsPacket(
            val transactionId: Int,
            val isQuery: Boolean,
            val unicastRequested: Boolean,
            val questions: List<DnsQuestion>,
        )

        internal fun parseDnsQuery(data: ByteArray, length: Int): ParsedDnsPacket? {
            if (length < 12 || length > data.size) return null
            val txId = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
            val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
            val isQuery = (flags and 0x8000) == 0
            val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
            if (!isQuery || qdCount <= 0 || qdCount > 16) return null

            val questions = mutableListOf<DnsQuestion>()
            var offset = 12
            var unicast = false
            for (i in 0 until qdCount) {
                val decoded = decodeDnsName(data, length, offset) ?: return null
                val name = decoded.first
                offset = decoded.second
                if (offset + 4 > length) return null
                val qType = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
                val qClassRaw = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
                offset += 4
                if ((qClassRaw and 0x8000) != 0) unicast = true
                questions.add(DnsQuestion(name = name, qType = qType, qClass = qClassRaw and 0x7FFF))
            }
            return ParsedDnsPacket(
                transactionId = txId,
                isQuery = true,
                unicastRequested = unicast,
                questions = questions,
            )
        }

        internal fun decodeDnsName(data: ByteArray, length: Int, startOffset: Int): Pair<String, Int>? {
            val labels = mutableListOf<String>()
            var offset = startOffset
            var jumped = false
            var nextOffsetAfterName = -1
            var guard = 0
            while (offset < length && guard++ < 64) {
                val len = data[offset].toInt() and 0xFF
                if (len == 0) {
                    if (!jumped) nextOffsetAfterName = offset + 1
                    return labels.joinToString(".") to nextOffsetAfterName
                }
                if ((len and 0xC0) == 0xC0) {
                    if (offset + 1 >= length) return null
                    val ptr = ((len and 0x3F) shl 8) or (data[offset + 1].toInt() and 0xFF)
                    if (!jumped) nextOffsetAfterName = offset + 2
                    jumped = true
                    offset = ptr
                } else {
                    offset++
                    if (offset + len > length) return null
                    labels.add(String(data, offset, len, Charsets.UTF_8))
                    offset += len
                }
            }
            return null
        }

        internal fun buildMdnsARecordResponse(
            transactionId: Int,
            hostName: String,
            ipv4: String,
            ttlSeconds: Int = 60,
        ): ByteArray {
            val octets = ipv4.split('.').mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
            require(octets.size == 4) { "Invalid IPv4: $ipv4" }

            val out = ByteArrayOutputStream(96)
            // Header: ID, Flags (0x8400 = QR=1, AA=1), QDCOUNT=0, ANCOUNT=1, NSCOUNT=0, ARCOUNT=0
            writeShort(out, transactionId)
            writeShort(out, 0x8400)
            writeShort(out, 0)
            writeShort(out, 1)
            writeShort(out, 0)
            writeShort(out, 0)

            // Answer RR: hostName -> A IN cache-flush(0x8001) TTL RDLENGTH=4 IPv4
            encodeDnsName(out, hostName)
            writeShort(out, TYPE_A)
            writeShort(out, CLASS_IN or 0x8000) // cache-flush bit set for mDNS A record
            writeInt(out, ttlSeconds)
            writeShort(out, 4)
            octets.forEach { out.write(it) }
            return out.toByteArray()
        }

        internal fun encodeDnsName(out: ByteArrayOutputStream, hostName: String) {
            hostName.trim('.').split('.').filter { it.isNotEmpty() }.forEach { label ->
                val bytes = label.toByteArray(Charsets.UTF_8)
                out.write(bytes.size.coerceAtMost(63))
                out.write(bytes, 0, bytes.size.coerceAtMost(63))
            }
            out.write(0)
        }

        private fun writeShort(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        private fun writeInt(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 24) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }
    }
}
