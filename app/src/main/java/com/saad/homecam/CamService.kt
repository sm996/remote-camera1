package com.saad.homecam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.saad.homecam.relay.CloudRelayClient
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class CamService : LifecycleService(), ImageAnalysis.Analyzer {

    companion object {
        @Volatile var running = false
        @Volatile var lastError: String? = null
        @Volatile var relayStatus: String? = null
        const val PORT = 8080
        private const val CHANNEL = "homecam"
        private const val NOTIF_ID = 1
    }

    private var server: MjpegServer? = null
    private var relay: CloudRelayClient? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val exec = Executors.newSingleThreadExecutor()
    private var lastEncode = 0L
    private var lastRemoteSend = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (running) return START_STICKY
        lastError = null
        relayStatus = null

        try {
            startInForeground()
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences("homecam", Context.MODE_PRIVATE)
        val password = prefs.getString("password", "") ?: ""
        server = MjpegServer(PORT, password) { msg -> lastError = msg }.also { it.start() }
        if (prefs.getBoolean("relayEnabled", false)) {
            try {
                relay = CloudRelayClient(
                    prefs.getString("relayUrl", "") ?: "",
                    prefs.getString("relayPairingCode", "") ?: "",
                    CloudRelayClient.Role.CAMERA,
                    onState = { relayStatus = it }
                ).also { it.start() }
            } catch (e: Exception) {
                relayStatus = "Relay setup failed: ${e.message ?: "check relay settings"}"
            }
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homecam:cpu").apply { acquire() }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "homecam:wifi").apply { acquire() }
        } catch (e: Exception) {}

        running = true
        val rotation = when (prefs.getInt("rotation", 0)) {
            1 -> Surface.ROTATION_90
            2 -> Surface.ROTATION_180
            3 -> Surface.ROTATION_270
            else -> Surface.ROTATION_0
        }
        bindCamera(prefs.getBoolean("front", false), rotation)
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "HomeCam", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val piFlags = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), piFlags)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = builder
            .setContentTitle("HomeCam is streaming")
            .setContentText("Camera is live on port $PORT")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun bindCamera(front: Boolean, rotation: Int) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(exec, this)
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA
                if (provider.hasCamera(selector)) {
                    provider.unbindAll()
                    provider.bindToLifecycle(this, selector, analysis)
                } else {
                    lastError = if (front) "This phone has no front camera" else "No camera found"
                    stopSelf()
                }
            } catch (e: Exception) {
                lastError = "Camera failed: ${e.message}"
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // Runs on the background thread for every camera frame.
    override fun analyze(image: ImageProxy) {
        try {
            val srv = server ?: return
            val now = SystemClock.elapsedRealtime()
            // Local viewers get up to 10 fps; cloud relay is capped at 5 fps.
            val remoteViewer = relay?.viewerConnected == true
            val interval = when {
                srv.clients > 0 -> 100L
                remoteViewer -> 200L
                else -> 1000L
            }
            if (now - lastEncode < interval) return
            lastEncode = now
            val jpeg = toJpeg(image)
            srv.push(jpeg)
            if (remoteViewer && now - lastRemoteSend >= 200L) {
                lastRemoteSend = now
                relay?.sendFrame(jpeg)
            }
        } catch (e: Throwable) {
        } finally {
            image.close()
        }
    }

    private fun toJpeg(image: ImageProxy): ByteArray {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val nv21 = ByteArray(w * h * 3 / 2)

        val yBuf = yPlane.buffer
        yBuf.position(0)
        var pos = 0
        for (row in 0 until h) {
            yBuf.position(row * yPlane.rowStride)
            for (col in 0 until w) nv21[pos++] = yBuf.get()
        }
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        uBuf.position(0)
        vBuf.position(0)
        pos = w * h
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                val uIdx = row * uPlane.rowStride + col * uPlane.pixelStride
                val vIdx = row * vPlane.rowStride + col * vPlane.pixelStride
                nv21[pos++] = vBuf.get(vIdx)
                nv21[pos++] = uBuf.get(uIdx)
            }
        }

        val baos = ByteArrayOutputStream()
        val rot = image.imageInfo.rotationDegrees
        // rotated frames are encoded twice, so use higher quality on the first pass
        val firstQuality = if (rot == 0) 70 else 90
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), firstQuality, baos)
        val jpeg = baos.toByteArray()

        if (rot == 0) return jpeg
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val m = Matrix().apply { postRotate(rot.toFloat()) }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val out = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, 70, out)
        bmp.recycle()
        rotated.recycle()
        return out.toByteArray()
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        running = false
        server?.stop()
        relay?.stop()
        relay = null
        relayStatus = null
        try { wake?.release() } catch (e: Exception) {}
        try { wifi?.release() } catch (e: Exception) {}
        exec.shutdown()
    }
}
