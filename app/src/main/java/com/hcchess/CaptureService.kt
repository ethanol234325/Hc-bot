package com.hcchess

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.MediaStore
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
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager

/** Captures the screen a few times a second and feeds it to the chess bot. */
class CaptureService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val CAP_W = 720          // capture width; height follows the screen's aspect
        const val FRAME_MS = 150L
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private val main = Handler(Looper.getMainLooper())

    private var pixels = IntArray(0)
    private var bytes = ByteArray(0)
    private var lastFrame = 0L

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

        val th = HandlerThread("hcchess-capture").also { it.start() }
        thread = th
        val handler = Handler(th.looper)
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        // Capture in the screen's current orientation (chess apps are portrait).
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val w = CAP_W
        val h = (CAP_W.toLong() * dm.heightPixels / dm.widthPixels).toInt() and 1.inv()

        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        Hub.load(this)
        r.setOnImageAvailableListener({ onFrame(it, w, h) }, handler)
        display = proj.createVirtualDisplay(
            "hcchess", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        Hub.captureActive = true
        return START_NOT_STICKY
    }

    private fun onFrame(r: ImageReader, w: Int, h: Int) {
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrame < FRAME_MS) return
            lastFrame = now
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pxStride = plane.pixelStride
            buf.rewind()
            val len = buf.remaining()
            if (bytes.size < len) bytes = ByteArray(len)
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

        val now = SystemClock.elapsedRealtime()
        val bot = Hub.bot

        // calibration request from the setup overlay (the overlay is hidden by now)
        val calAt = Hub.calibrateAt
        if (calAt > 0 && now >= calAt) {
            Hub.calibrateAt = 0
            val ok = bot.reader.calibrate(pixels, w, h)
            if (ok) { bot.newGame(); Hub.save(this) }
            else saveSnapshot(w, h, "calibration failed: " + bot.reader.lastError)
            val msg = if (ok) {
                "Learned the pieces ✓  I'm " + (if (bot.reader.flipped) "Black" else "White") + " (bottom side)"
            } else bot.reader.lastError
            val cb = Hub.calibrateResult
            main.post { cb?.invoke(ok, msg) }
            return
        }
        if (calAt > 0) return     // overlay may still be on screen: don't read the board

        val snapAt = Hub.snapshotAt
        if (snapAt > 0 && now >= snapAt) { Hub.snapshotAt = 0; saveSnapshot(w, h, "manual") }

        val action = try { bot.onFrame(pixels, w, h, now) } catch (e: Exception) { null }
        if (action != null) Hub.service?.performMove(action)
    }

    /** Saves the captured frame with the grid and what was read on each square, to Pictures/HCChess. */
    private fun saveSnapshot(w: Int, h: Int, why: String) {
        try {
            val bot = Hub.bot
            val r = bot.reader
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val arr = IntArray(w * h) { pixels[it] or -0x1000000 }
            bmp.setPixels(arr, 0, w, 0, 0, w, h)
            val c = Canvas(bmp)
            val line = Paint().apply { color = Color.CYAN; strokeWidth = 1f; style = Paint.Style.STROKE }
            val l = (r.left * w).toFloat(); val t = (r.top * h).toFloat()
            val rr = (r.right * w).toFloat(); val bb = (r.bottom * h).toFloat()
            for (i in 0..8) {
                val x = l + (rr - l) * i / 8; val y = t + (bb - t) * i / 8
                c.drawLine(x, t, x, bb, line); c.drawLine(l, y, rr, y, line)
            }
            val sqW = (rr - l) / 8; val sqH = (bb - t) / 8
            val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = maxOf(10f, sqH * 0.28f); isFakeBoldText = true }
            val bg = Paint().apply { color = Color.argb(200, 0, 0, 0) }
            val counts = r.debugCounts(pixels, w, h)
            val grid = if (r.calibrated) r.readGrid(pixels, w, h) else null
            for (row in 0 until 8) for (col in 0 until 8) {
                val i = row * 8 + col
                val pc = grid?.get(i) ?: 0
                val name = if (pc == 0) "·" else {
                    val ch = "?PNBRQK"[pc and 7]
                    if ((pc shr 3) == 0) ch.toString() else ch.lowercaseChar().toString()
                }
                val label = "$name ${counts[i]}"
                val x = l + col * sqW + 2; val y = t + row * sqH + txt.textSize + 1
                c.drawRect(x - 1, y - txt.textSize, x + txt.measureText(label) + 2, y + 3, bg)
                txt.color = if (counts[i] >= r.occThreshold) Color.YELLOW else Color.WHITE
                c.drawText(label, x, y, txt)
            }
            val info = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 22f }
            val lines = listOf(
                "HC Chess snapshot ($why)",
                "capture ${w}x$h  calibrated=${r.calibrated}  blackBottom=${r.flipped}  threshold=${r.occThreshold}",
                "grid %.3f %.3f %.3f %.3f".format(r.left, r.top, r.right, r.bottom),
                "status: ${bot.status}",
            )
            c.drawRect(0f, 0f, w.toFloat(), 30f * lines.size + 10, bg)
            lines.forEachIndexed { k, s -> c.drawText(s, 8f, 28f + 30f * k, info) }

            val name = "hcchess_" + System.currentTimeMillis() + ".png"
            val saved: String
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/HCChess")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
                    ?: throw IllegalStateException("gallery refused the file")
                contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                saved = "Pictures/HCChess/$name"
            } else {
                val f = java.io.File(getExternalFilesDir(null), name)
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                saved = f.absolutePath
            }
            bmp.recycle()
            Hub.service?.showToast("Snapshot saved: $saved")
        } catch (e: Exception) {
            Hub.service?.showToast("Snapshot failed: ${e.message}")
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("hcchess", "HC Chess Bot", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "hcchess")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("HC Chess Bot is watching the board")
            .setContentText("Open the chess app and press Start on the panel")
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    override fun onDestroy() {
        Hub.captureActive = false
        Hub.bot.setPlaying(false)
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.stop(); projection = null
        thread?.quitSafely(); thread = null
        Hub.service?.refreshPanel()
        super.onDestroy()
    }
}
