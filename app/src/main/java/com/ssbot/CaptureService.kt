package com.ssbot

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager

/** Captures the screen at low resolution and runs vision + brain on every frame. */
class CaptureService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val CAP_W = 960          // capture width; height follows the screen's aspect
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null

    private var net: Net? = null
    private var vision: Vision? = null
    private var brain: Brain? = null
    private var pixels = IntArray(0)
    private var bytes = ByteArray(0)
    private val t0 = SystemClock.elapsedRealtimeNanos()
    private var lastFrame = 0L
    private var fpsCount = 0
    private var fpsT = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null || projection != null) return START_NOT_STICKY

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return START_NOT_STICKY }
        projection = proj

        val th = HandlerThread("ssbot-capture").also { it.start() }
        thread = th
        val handler = Handler(th.looper)
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        // Always capture in landscape: Sideswipe is landscape.
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val big = maxOf(dm.widthPixels, dm.heightPixels)
        val small = minOf(dm.widthPixels, dm.heightPixels)
        val w = CAP_W
        val h = (CAP_W.toLong() * small / big).toInt() and 1.inv()

        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        BotHub.load(this)
        val n = Net(assets.open("net.bin"))
        net = n
        vision = Vision(BotHub.cfg, n)
        brain = Brain(BotHub.cfg)
        r.setOnImageAvailableListener({ onFrame(it, w, h) }, handler)
        display = proj.createVirtualDisplay(
            "ssbot", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        BotHub.captureActive = true
        return START_NOT_STICKY
    }

    private fun onFrame(r: ImageReader, w: Int, h: Int) {
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrame < 33) return          // ~30 fps max
            lastFrame = now
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pxStride = plane.pixelStride
            buf.rewind()
            if (bytes.size < buf.remaining()) bytes = ByteArray(buf.remaining())
            val len = buf.remaining()
            buf.get(bytes, 0, len)
            if (pixels.size != w * h) pixels = IntArray(w * h)
            for (y in 0 until h) {
                var idx = y * rowStride
                val row = y * w
                for (x in 0 until w) {
                    if (idx + 2 >= len) break
                    pixels[row + x] = ((bytes[idx].toInt() and 0xff) shl 16) or
                        ((bytes[idx + 1].toInt() and 0xff) shl 8) or (bytes[idx + 2].toInt() and 0xff)
                    idx += pxStride
                }
            }
        } finally {
            img.close()
        }

        if (BotHub.resetBrain) {
            BotHub.resetBrain = false
            net?.let { vision = Vision(BotHub.cfg, it) }; brain = Brain(BotHub.cfg)
        }
        val t = (SystemClock.elapsedRealtimeNanos() - t0) / 1e9
        val state = vision!!.process(pixels, w, h, t)
        val ctrl = brain!!.tick(state)
        BotHub.lastState = state
        BotHub.mode = brain!!.mode
        BotHub.service?.engine?.target = if (BotHub.playing) ctrl else Controls()

        fpsCount++
        val now = SystemClock.elapsedRealtime()
        if (now - fpsT > 1000) { BotHub.fps = fpsCount * 1000f / (now - fpsT); fpsCount = 0; fpsT = now }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("ssbot", "SS Bot", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "ssbot")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SS Bot is watching the screen")
            .setContentText("Open Sideswipe and press Start on the panel")
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    override fun onDestroy() {
        BotHub.captureActive = false
        BotHub.playing = false
        BotHub.service?.engine?.target = Controls()
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.stop(); projection = null
        thread?.quitSafely(); thread = null
        net?.close(); net = null
        BotHub.service?.refreshPanel()
        super.onDestroy()
    }
}
