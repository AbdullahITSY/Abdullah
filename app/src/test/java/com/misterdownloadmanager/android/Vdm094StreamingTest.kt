package com.misterdownloadmanager.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.misterdownloadmanager.android.data.DownloadEntity
import com.misterdownloadmanager.android.data.DownloadStatus
import com.misterdownloadmanager.android.data.StreamKind
import com.misterdownloadmanager.android.engine.CastConnectionMode
import com.misterdownloadmanager.android.engine.HotspotCredentialStore
import com.misterdownloadmanager.android.engine.WifiQrHelper
import com.misterdownloadmanager.android.engine.WifiStreamServer
import com.misterdownloadmanager.android.engine.WifiStreamTarget
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.File
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class Vdm094StreamingTest {

    @Test
    fun `WifiStreamServer streams multi-slice zero-copy 206 ranges, handles 416 and HEAD, and reports session telemetry`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempVideo = File.createTempFile("vdm_4k_range_", ".mp4")
        val payloadSize = 1_600 * 1024 // > 1.5 MB so FileChannel.transferTo loops through multiple 512 KB slices
        val payloadBytes = ByteArray(payloadSize) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        tempVideo.writeBytes(payloadBytes)

        val server = WifiStreamServer(
            context = context,
            initialTarget = WifiStreamTarget(
                downloadId = "dl-4k-test",
                title = "4K HDR Sample.mkv",
                directOrCompletedPath = tempVideo.absolutePath,
                subtitleVtt = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello World\n",
                startOffsetMs = 0L,
            ),
            downloadLookup = { null },
            connectionModeProvider = { CastConnectionMode.DIRECT_HOTSPOT },
        )

        try {
            val port = server.start(0)
            assertEquals(8, server.sessionToken.length)
            assertEquals("http://192.168.43.1:$port/s/${server.sessionToken}", server.buildStreamUrl("192.168.43.1"))
            assertEquals("/", WifiStreamServer.normalizeCastRoute("/s/${server.sessionToken}"))
            assertEquals("/video", WifiStreamServer.normalizeCastRoute("/s/${server.sessionToken}/video"))
            assertEquals("/api/now-playing", WifiStreamServer.normalizeCastRoute("/s/${server.sessionToken}/api/now-playing"))

            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5000
                val out = socket.getOutputStream()
                val input = BufferedInputStream(socket.getInputStream())

                // 1) HEAD /video returns exact Content-Length & immutable cache header with 0 body bytes
                out.write("HEAD /s/${server.sessionToken}/video HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n".toByteArray())
                out.flush()
                val headResp = readHttpResponse(input, expectBody = false)
                assertTrue(headResp.statusLine.contains("200 OK"))
                assertEquals(payloadSize.toString(), headResp.headers["content-length"])
                assertEquals("bytes", headResp.headers["accept-ranges"])
                assertTrue(headResp.headers["cache-control"].orEmpty().contains("immutable"))
                assertEquals(0, headResp.body.size)

                // 2) Multi-slice 206 Partial Content > 1.1 MB
                val sliceStart = 123_456
                val sliceEnd = sliceStart + 1_150_000 - 1
                out.write(
                    "GET /s/${server.sessionToken}/video HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nRange: bytes=$sliceStart-$sliceEnd\r\n\r\n"
                        .toByteArray(),
                )
                out.flush()
                val rangeResp = readHttpResponse(input, expectBody = true)
                assertTrue(rangeResp.statusLine.contains("206 Partial Content"))
                assertEquals("bytes $sliceStart-$sliceEnd/$payloadSize", rangeResp.headers["content-range"])
                assertEquals(1_150_000, rangeResp.body.size)
                assertEquals(
                    payloadBytes.copyOfRange(sliceStart, sliceEnd + 1).toList(),
                    rangeResp.body.toList(),
                )

                // 3) Out-of-bounds range triggers strict 416
                out.write(
                    "GET /s/${server.sessionToken}/video HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nRange: bytes=${payloadSize + 10}-\r\n\r\n"
                        .toByteArray(),
                )
                out.flush()
                val badRangeResp = readHttpResponse(input, expectBody = true)
                assertTrue(badRangeResp.statusLine.contains("416 Range Not Satisfiable"))
                assertEquals("bytes */$payloadSize", badRangeResp.headers["content-range"])

                // 4) Now Playing telemetry includes HOTSPOT mode, connectedClients >= 1, and sessionToken
                out.write(
                    "GET /s/${server.sessionToken}/api/now-playing?cid=laptop1 HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                        .toByteArray(),
                )
                out.flush()
                val statusResp = readHttpResponse(input, expectBody = true)
                val statusJson = JSONObject(statusResp.body.toString(Charsets.UTF_8))
                assertEquals("HOTSPOT", statusJson.getString("connectionMode"))
                assertEquals(server.sessionToken, statusJson.getString("sessionToken"))
                assertTrue(statusJson.getInt("connectedClients") >= 1)
                assertTrue(statusJson.getBoolean("hasSubtitles"))
            }
        } finally {
            server.stop()
            tempVideo.delete()
        }
    }

    @Test
    fun `Live HLS playlist uses no-store while downloading and emits ENDLIST with immutable cache on completion`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tsFile = File.createTempFile("vdm_live_stream_", ".ts")
        val idxFile = File("${tsFile.absolutePath}.hlsindex")
        tsFile.writeBytes(ByteArray(2048))
        idxFile.writeText("0,4.000,0,1024\n1,4.000,1024,1024\n")

        val currentStatus = AtomicReference(DownloadStatus.RUNNING)
        val entityTemplate = DownloadEntity(
            id = "dl-hls-1",
            url = "https://cdn.example.com/master.m3u8",
            fileName = "Movie.mp4",
            displayTitle = "Movie.mp4",
            localTempPath = tsFile.absolutePath,
            streamKind = StreamKind.HLS_M3U8,
            status = DownloadStatus.RUNNING,
            partialFilePath = tsFile.absolutePath,
            segmentsTotal = 4,
            segmentsDone = 2,
            lastAppendedSegmentIndex = 1,
        )

        val server = WifiStreamServer(
            context = context,
            initialTarget = WifiStreamTarget(
                downloadId = "dl-hls-1",
                title = "Movie.mp4",
                directOrCompletedPath = tsFile.absolutePath,
                subtitleVtt = null,
            ),
            downloadLookup = { entityTemplate.copy(status = currentStatus.get()) },
        )

        try {
            val port = server.start(0)
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5000
                val out = socket.getOutputStream()
                val input = BufferedInputStream(socket.getInputStream())

                // While downloading: Cache-Control: no-store, NO #EXT-X-ENDLIST
                out.write("GET /s/${server.sessionToken}/playlist.m3u8 HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n".toByteArray())
                out.flush()
                val liveResp = readHttpResponse(input, expectBody = true)
                assertTrue(liveResp.statusLine.contains("200 OK"))
                assertEquals("no-store", liveResp.headers["cache-control"])
                val liveM3u8 = liveResp.body.toString(Charsets.UTF_8)
                assertFalse(liveM3u8.contains("#EXT-X-ENDLIST"))

                // Completed: emits #EXT-X-ENDLIST and immutable cache header
                currentStatus.set(DownloadStatus.COMPLETED)
                out.write("GET /s/${server.sessionToken}/playlist.m3u8 HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                val doneResp = readHttpResponse(input, expectBody = true)
                assertTrue(doneResp.statusLine.contains("200 OK"))
                assertTrue(doneResp.headers["cache-control"].orEmpty().contains("immutable"))
                val doneM3u8 = doneResp.body.toString(Charsets.UTF_8)
                assertTrue(doneM3u8.contains("#EXT-X-ENDLIST"))
            }
        } finally {
            server.stop()
            tsFile.delete()
            idxFile.delete()
        }
    }

    @Test
    fun `WifiQrHelper formats WPA QR payload with proper escaping and HotspotCredentialStore persists values`() {
        assertEquals(
            """WIFI:T:WPA;S:My\;Hotspot\:5G;P:pass\,word\\123;;""",
            WifiQrHelper.buildWifiQrPayload("My;Hotspot:5G", """pass,word\123"""),
        )
        assertEquals(
            "WIFI:T:nopass;S:OpenNet;;",
            WifiQrHelper.buildWifiQrPayload("OpenNet", ""),
        )
        assertEquals("", WifiQrHelper.buildWifiQrPayload("   ", "secret"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        HotspotCredentialStore.save(context, "Galaxy-A55-Cast", "vdm998877")
        val loaded = HotspotCredentialStore.load(context)
        assertEquals("Galaxy-A55-Cast", loaded.ssid)
        assertEquals("vdm998877", loaded.password)
    }

    private data class HttpTestResp(
        val statusLine: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private fun readHttpResponse(input: BufferedInputStream, expectBody: Boolean): HttpTestResp {
        fun readLine(): String {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b == -1 || b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
            }
            return sb.toString()
        }
        val statusLine = readLine()
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        val len = if (expectBody) (headers["content-length"]?.toIntOrNull() ?: 0) else 0
        val body = ByteArray(len)
        var readTotal = 0
        while (readTotal < len) {
            val r = input.read(body, readTotal, len - readTotal)
            if (r <= 0) break
            readTotal += r
        }
        return HttpTestResp(statusLine, headers, body.copyOf(readTotal))
    }
}
