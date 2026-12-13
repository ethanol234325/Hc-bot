package com.hcchess

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.hcchess.core.ChessBot
import kotlin.math.abs
import kotlin.math.max

/** Taps the moves and owns the floating panel + calibration screen. */
class BotAccessibilityService : AccessibilityService() {

    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val dp get() = resources.displayMetrics.density

    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var body: LinearLayout? = null
    private var statusTv: TextView? = null
    private val buttons = HashMap<String, TextView>()
    private var calibRoot: FrameLayout? = null
    @Volatile private var busyUntil = 0L

    // ---------- lifecycle ----------
    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Hub.load(this)
        Hub.service = this
        showPanel()
        ui.post(statusLoop)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { cleanup(); return super.onUnbind(intent) }
    override fun onDestroy() { cleanup(); super.onDestroy() }

    private fun cleanup() {
        Hub.bot.setPlaying(false)
        ui.removeCallbacksAndMessages(null)
        for (v in listOf<View?>(panel, calibRoot)) v?.let { runCatching { wm.removeView(it) } }
        panel = null; calibRoot = null
        if (Hub.service === this) Hub.service = null
    }

    fun screenSize(): Pair<Float, Float> {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            return Pair(b.width().toFloat(), b.height().toFloat())
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return Pair(dm.widthPixels.toFloat(), dm.heightPixels.toFloat())
    }

    private fun overlayParams(w: Int, h: Int, touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT,
        ).also {
            it.gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) {
                it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    // ---------- tapping moves ----------
    /** Called from the capture thread with the move to play. */
    fun performMove(a: ChessBot.Action) {
        ui.post {
            val now = SystemClock.elapsedRealtime()
            if (now < busyUntil) return@post
            val (sw, sh) = screenSize()
            val r = Hub.bot.reader
            val f = r.center(a.from); val t = r.center(a.to)
            val fx = (f[0] * sw).toFloat(); val fy = (f[1] * sh).toFloat()
            val tx = (t[0] * sw).toFloat(); val ty = (t[1] * sh).toFloat()
            if (Hub.dragMode) {
                busyUntil = now + 1500
                val p = Path().apply { moveTo(fx, fy); lineTo(tx, ty) }
                gesture(p, 350) { if (a.promotion) ui.postDelayed({ tap(tx, ty) }, 700) }
            } else {
                busyUntil = now + 1500
                tap(fx, fy) {
                    ui.postDelayed({
                        tap(tx, ty) { if (a.promotion) ui.postDelayed({ tap(tx, ty) }, 700) }
                    }, 220)
                }
            }
        }
    }

    private fun tap(x: Float, y: Float, then: (() -> Unit)? = null) {
        gesture(Path().apply { moveTo(x, y) }, 60, then)
    }

    private fun gesture(path: Path, ms: Long, then: (() -> Unit)?) {
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val cb = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { then?.invoke() }
            override fun onCancelled(gestureDescription: GestureDescription?) { then?.invoke() }
        }
        val ok = try { dispatchGesture(g, cb, ui) } catch (e: Exception) { false }
        if (!ok) then?.invoke()
    }

    // ---------- small UI helpers ----------
    private fun chip(label: String, color: Int = Color.rgb(55, 60, 72), onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; setTextColor(Color.WHITE)
        val p = (8 * dp).toInt(); setPadding(p, p / 2 + 2, p, p / 2 + 2)
        background = GradientDrawable().apply { cornerRadius = 8 * dp; setColor(color) }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { lp -> lp.setMargins((3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt()) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    fun showToast(s: String) { ui.post { toast(s) } }

    // ---------- floating panel ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(Color.argb(225, 20, 22, 28)) }
            val p = (6 * dp).toInt(); setPadding(p, p, p, p)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "✥ HC Chess"; textSize = 14f; setTextColor(Color.rgb(255, 210, 90))
            val p = (6 * dp).toInt(); setPadding(p, p, p * 2, p)
        }
        header.addView(title)
        header.addView(chip("–") { body?.let { it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE } })
        root.addView(header)

        val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusTv = TextView(this).apply {
            textSize = 12f; setTextColor(Color.rgb(200, 205, 215)); maxWidth = (300 * dp).toInt()
            val p = (6 * dp).toInt(); setPadding(p, 0, p, p / 2)
        }
        b.addView(statusTv)
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons["start"] = chip("▶ Start", Color.rgb(30, 140, 70)) { toggleStart() }.also { row1.addView(it) }
        buttons["level"] = chip("") { cycleLevel() }.also { row1.addView(it) }
        buttons["style"] = chip("") { cycleStyle() }.also { row1.addView(it) }
        chip("⚙ Calibrate") { openCalibration() }.also { row2.addView(it) }
        chip("Sync: my move") { Hub.bot.resync(true); toast("Synced from the screen – my move") }.also { row2.addView(it) }
        chip("Sync: theirs") { Hub.bot.resync(false); toast("Synced from the screen – their move") }.also { row2.addView(it) }
        buttons["tap"] = chip("") { Hub.dragMode = !Hub.dragMode; Hub.save(this); refreshPanel() }.also { row3.addView(it) }
        chip("New game") { Hub.bot.newGame() }.also { row3.addView(it) }
        chip("☰") { openApp() }.also { row3.addView(it) }
        val row4 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chip("📷 Snapshot") {
            if (!Hub.captureActive) { toast("Start screen capture first"); openApp() }
            else { Hub.snapshotAt = SystemClock.elapsedRealtime() + 300; toast("Saving what the bot sees…") }
        }.also { row4.addView(it) }
        b.addView(row1); b.addView(row2); b.addView(row3); b.addView(row4)
        root.addView(b)
        body = b

        val lp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true)
        lp.x = (8 * dp).toInt(); lp.y = (40 * dp).toInt()
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        title.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                    runCatching { wm.updateViewLayout(root, lp) }
                }
            }
            true
        }
        wm.addView(root, lp)
        panel = root; panelLp = lp
        refreshPanel()
    }

    fun refreshPanel() {
        ui.post {
            val bot = Hub.bot
            buttons["start"]?.apply {
                text = if (bot.playing) "■ Stop" else "▶ Start"
                (background as GradientDrawable).setColor(if (bot.playing) Color.rgb(170, 40, 40) else Color.rgb(30, 140, 70))
            }
            buttons["level"]?.text = "Elo: " + ChessBot.LEVELS[bot.level]
            buttons["style"]?.apply {
                text = ChessBot.STYLES[bot.style]
                (background as GradientDrawable).setColor(when (bot.style) {
                    0 -> Color.rgb(55, 60, 72); 1 -> Color.rgb(200, 90, 20); else -> Color.rgb(190, 30, 50)
                })
            }
            buttons["tap"]?.text = if (Hub.dragMode) "Tap mode: Drag" else "Tap mode: Tap"
        }
    }

    private val statusLoop = object : Runnable {
        override fun run() {
            val bot = Hub.bot
            statusTv?.text = when {
                !Hub.captureActive -> "Capture off – tap ☰ to start it"
                !bot.reader.calibrated -> "Open a new game, then ⚙ Calibrate"
                else -> {
                    val info = bot.info
                    bot.status + if (info.isNotEmpty()) "\n" + info.take(70) else ""
                }
            }
            ui.postDelayed(this, 300)
        }
    }

    // ---------- panel actions ----------
    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toggleStart() {
        if (!Hub.captureActive) { toast("Start screen capture first"); openApp(); return }
        if (!Hub.bot.reader.calibrated) { toast("Calibrate first (⚙)"); return }
        Hub.bot.setPlaying(!Hub.bot.playing)
        refreshPanel()
    }

    private fun cycleLevel() { Hub.bot.level = (Hub.bot.level + 1) % ChessBot.LEVELS.size; Hub.save(this); refreshPanel() }
    private fun cycleStyle() { Hub.bot.style = (Hub.bot.style + 1) % ChessBot.STYLES.size; Hub.save(this); refreshPanel() }

    // ---------- calibration ----------
    private fun normToView(v: View, nx: Double, ny: Double): Pair<Float, Float> {
        val (sw, sh) = screenSize(); val loc = IntArray(2); v.getLocationOnScreen(loc)
        return Pair((nx * sw).toFloat() - loc[0], (ny * sh).toFloat() - loc[1])
    }

    private fun viewToNorm(v: View, x: Float, y: Float): Pair<Double, Double> {
        val (sw, sh) = screenSize(); val loc = IntArray(2); v.getLocationOnScreen(loc)
        return Pair(((x + loc[0]) / sw).toDouble(), ((y + loc[1]) / sh).toDouble())
    }

    private fun openCalibration() {
        if (calibRoot != null) return
        if (!Hub.captureActive) { toast("Start screen capture first"); openApp(); return }
        Hub.bot.setPlaying(false); refreshPanel()
        panel?.visibility = View.GONE

        val r = Hub.bot.reader
        if (!Hub.rectSet) {
            val (sw, sh) = screenSize()
            val size = 0.96 * sw
            r.setRect(0.02, (sh - size) / 2 / sh, 0.98, (sh + size) / 2 / sh)
        }

        val root = FrameLayout(this)
        val box = BoxView(this)
        root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(Color.argb(230, 20, 22, 28)) }
            val p = (6 * dp).toInt(); setPadding(p, p, p, p)
        }
        val msg = TextView(this).apply {
            textSize = 13f; setTextColor(Color.WHITE); maxWidth = (320 * dp).toInt()
            text = "1. Start a NEW game in the chess app (starting position)\n" +
                "2. Drag the grid roughly over the board (drag the corners to resize) – it snaps into place by itself\n" +
                "3. Press Learn pieces"
        }
        col.addView(msg)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(chip("Learn pieces", Color.rgb(30, 140, 70)) {
            Hub.rectSet = true
            Hub.calibrateResult = { ok, text ->
                Hub.calibrateResult = null
                root.visibility = View.VISIBLE
                msg.text = text
                toast(text)
                if (ok) { Hub.save(this); closeCalibration() }
            }
            root.visibility = View.GONE          // hide so the screenshot is clean
            Hub.calibrateAt = SystemClock.elapsedRealtime() + 700
        })
        bar.addView(chip("Cancel") { Hub.calibrateAt = 0; Hub.calibrateResult = null; closeCalibration() })
        col.addView(bar)
        root.addView(col, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).also { it.topMargin = (36 * dp).toInt() })

        wm.addView(root, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, true))
        calibRoot = root
    }

    private fun closeCalibration() {
        calibRoot?.let { runCatching { wm.removeView(it) } }
        calibRoot = null
        panel?.visibility = View.VISIBLE
        Hub.save(this)
    }

    /** The board box: drag inside to move, drag a corner to resize. Kept square in real pixels. */
    private inner class BoxView(ctx: Context) : View(ctx) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(0, 230, 255) }
        private val dim = Paint().apply { color = Color.argb(90, 0, 0, 0) }
        private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 210, 90) }
        private var mode = 0          // 0 none, 1 move, 2 top-left, 3 bottom-right
        private var lx = 0f; private var ly = 0f

        private fun rectPx(): FloatArray {
            val r = Hub.bot.reader
            val (x0, y0) = normToView(this, r.left, r.top)
            val (x1, y1) = normToView(this, r.right, r.bottom)
            return floatArrayOf(x0, y0, x1, y1)
        }

        private fun setPx(x0: Float, y0: Float, x1: Float, y1: Float) {
            val (l, t) = viewToNorm(this, x0, y0)
            val (rr, bb) = viewToNorm(this, x1, y1)
            Hub.bot.reader.setRect(l, t, rr, bb)
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val (x0, y0, x1, y1) = rectPx().let { listOf(it[0], it[1], it[2], it[3]) }
            c.drawRect(0f, 0f, width.toFloat(), y0, dim)
            c.drawRect(0f, y1, width.toFloat(), height.toFloat(), dim)
            c.drawRect(0f, y0, x0, y1, dim)
            c.drawRect(x1, y0, width.toFloat(), y1, dim)
            line.strokeWidth = 1.5f * dp
            for (i in 0..8) {
                val x = x0 + (x1 - x0) * i / 8; val y = y0 + (y1 - y0) * i / 8
                c.drawLine(x, y0, x, y1, line); c.drawLine(x0, y, x1, y, line)
            }
            c.drawCircle(x0, y0, 14 * dp, handle)
            c.drawCircle(x1, y1, 14 * dp, handle)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val p = rectPx()
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    val near = 36 * dp
                    mode = when {
                        abs(e.x - p[0]) < near && abs(e.y - p[1]) < near -> 2
                        abs(e.x - p[2]) < near && abs(e.y - p[3]) < near -> 3
                        e.x in p[0]..p[2] && e.y in p[1]..p[3] -> 1
                        else -> 0
                    }
                    lx = e.x; ly = e.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - lx; val dy = e.y - ly
                    lx = e.x; ly = e.y
                    when (mode) {
                        1 -> setPx(p[0] + dx, p[1] + dy, p[2] + dx, p[3] + dy)
                        2 -> { val s = max(40 * dp, p[2] - (p[0] + (dx + dy) / 2)); setPx(p[2] - s, p[3] - s, p[2], p[3]) }
                        3 -> { val s = max(40 * dp, (p[2] - p[0]) + (dx + dy) / 2); setPx(p[0], p[1], p[0] + s, p[1] + s) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
            }
            return true
        }
    }
}
