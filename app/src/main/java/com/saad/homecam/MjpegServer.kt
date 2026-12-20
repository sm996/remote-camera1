package com.saad.homecam

import android.util.Base64
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tiny HTTP server (no external libraries).
 *   /            -> web page with the live view
 *   /stream      -> MJPEG live stream
 *   /snapshot.jpg-> single picture
 * Everything needs HTTP Basic auth: user "admin" + the password set in the app.
 */
class MjpegServer(
    private val port: Int,
    private val password: String,
    private val onError: (String) -> Unit = {}
) {

    private val lock = Object()
    private var latest: ByteArray? = null
    private var frameId = 0L

    @Volatile private var running = false
    @Volatile private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val clientCount = AtomicInteger(0)

    /** Number of people currently watching /stream. */
    val clients: Int get() = clientCount.get()

    fun start() {
        running = true
        pool.execute {
            var ss: ServerSocket? = null
            try {
                ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                serverSocket = ss
                // stop() may have been called before we got here
                while (running) {
                    val s = ss.accept()
                    pool.execute { handle(s) }
                }
            } catch (e: Exception) {
                // socket closed on stop(), or port busy
                if (running) onError("Could not open port $port (already in use?)")
            } finally {
                try { ss?.close() } catch (e: Exception) {}
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (e: Exception) {}
        synchronized(lock) { lock.notifyAll() }
        watchdog.shutdownNow()
        pool.shutdownNow()
    }

    fun push(jpeg: ByteArray) {
        synchronized(lock) {
            latest = jpeg
            frameId++
            lock.notifyAll()
        }
    }

    private fun authorized(header: String?): Boolean {
        if (password.isEmpty()) return false
        val h = header ?: return false
        if (!h.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = try {
            String(Base64.decode(h.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Exception) {
            return false
        }
        return MessageDigest.isEqual(decoded.toByteArray(), "admin:$password".toByteArray())
    }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 15000
            val input = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = input.readLine() ?: return
            var auth: String? = null
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Authorization:", ignoreCase = true)) auth = line.substring(14).trim()
            }
            val path = requestLine.split(" ").getOrNull(1)?.substringBefore("?") ?: "/"
            val out = BufferedOutputStream(s.getOutputStream())

            if (!authorized(auth)) {
                respond(out, "401 Unauthorized", "text/plain", "Login required".toByteArray(),
                    "WWW-Authenticate: Basic realm=\"HomeCam\"\r\n")
                return
            }

            when (path) {
                "/", "/index.html" -> respond(out, "200 OK", "text/html; charset=utf-8", PAGE.toByteArray())
                "/snapshot.jpg" -> {
                    val f = synchronized(lock) { latest }
                    if (f == null) respond(out, "503 Service Unavailable", "text/plain", "No frame yet".toByteArray())
                    else respond(out, "200 OK", "image/jpeg", f)
                }
                "/stream" -> stream(out, s)
                else -> respond(out, "404 Not Found", "text/plain", "Not found".toByteArray())
            }
        } catch (e: Exception) {
            // client went away
        } finally {
            try { s.close() } catch (e: Exception) {}
        }
    }

    private fun stream(out: OutputStream, s: Socket) {
        clientCount.incrementAndGet()
        // Java sockets have no write timeout: close the socket if a write hangs > 10 s
        // (viewer vanished without closing the connection).
        val writeStart = AtomicLong(0)
        val guard = watchdog.scheduleWithFixedDelay({
            val t = writeStart.get()
            if (t != 0L && System.currentTimeMillis() - t > 10000) {
                try { s.close() } catch (e: Exception) {}
            }
        }, 5, 5, TimeUnit.SECONDS)
        try {
            writeStart.set(System.currentTimeMillis())
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray()
            )
            writeStart.set(0)
            var last = -1L
            while (running) {
                var frame: ByteArray? = null
                synchronized(lock) {
                    while (running && frameId == last) lock.wait(2000)
                    frame = latest
                    last = frameId
                }
                val f = frame ?: continue
                writeStart.set(System.currentTimeMillis())
                out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n".toByteArray())
                out.write(f)
                out.write("\r\n".toByteArray())
                out.flush()
                writeStart.set(0)
            }
        } finally {
            guard.cancel(false)
            clientCount.decrementAndGet()
        }
    }

    private fun respond(out: OutputStream, code: String, type: String, body: ByteArray, extra: String = "") {
        out.write(
            ("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n$extra\r\n").toByteArray()
        )
        out.write(body)
        out.flush()
    }

    companion object {
        private const val PAGE = """<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>HomeCam</title>
<style>body{margin:0;background:#111;color:#eee;font-family:sans-serif;text-align:center}
img{width:100%;max-width:960px}a{color:#8cf}</style></head>
<body><img src="/stream"><p><a href="/snapshot.jpg" target="_blank">Save snapshot</a></p></body></html>"""
    }
}
