package com.ssbot

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import kotlin.math.hypot

/** Presses the buttons (via TouchEngine) and owns the floating GUI. */
class BotAccessibilityService : AccessibilityService() {

    var engine: TouchEngine? = null; private set
    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val dp get() = resources.displayMetrics.density

    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var body: LinearLayout? = null
    private var statusTv: TextView? = null
    private val buttons = HashMap<String, TextView>()
    private var debugView: DebugView? = null
    private var calibRoot: FrameLayout? = null

    // ---------- lifecycle ----------
    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        BotHub.load(this)
        BotHub.service = this
        engine = TouchEngine(this).also { it.start() }
        showPanel()
        ui.post(statusLoop)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean { cleanup(); return super.onUnbind(intent) }
    override fun onDestroy() { cleanup(); super.onDestroy() }

    private fun cleanup() {
        BotHub.playing = false
        engine?.stopLoop(); engine = null
        ui.removeCallbacksAndMessages(null)
        for (v in listOf<View?>(panel, debugView, calibRoot)) v?.let { runCatching { wm.removeView(it) } }
        panel = null; debugView = null; calibRoot = null
        if (BotHub.service === this) BotHub.service = null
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

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- floating panel ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(Color.argb(215, 20, 22, 28)) }
            val p = (6 * dp).toInt(); setPadding(p, p, p, p)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = TextView(this).apply {
            text = "✥ SS Bot"; textSize = 14f; setTextColor(Color.rgb(255, 210, 90))
            val p = (6 * dp).toInt(); setPadding(p, p, p * 2, p)
        }
        header.addView(title)
        header.addView(chip("–") { body?.let { it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE }; ui.postDelayed({ updatePanelMask() }, 100) })
        root.addView(header)

        val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusTv = TextView(this).apply {
            textSize = 12f; setTextColor(Color.rgb(200, 205, 215))
            val p = (6 * dp).toInt(); setPadding(p, 0, p, p / 2)
        }
        b.addView(statusTv)
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons["start"] = chip("▶ Start", Color.rgb(30, 140, 70)) { toggleStart() }.also { row1.addView(it) }
        buttons["map"] = chip("") { cycleMap() }.also { row1.addView(it) }
        buttons["team"] = chip("") { cycleTeam() }.also { row1.addView(it) }
        buttons["style"] = chip("") { cycleStyle() }.also { row2.addView(it) }
        buttons["setup"] = chip("⚙ Setup") { openCalibration() }.also { row2.addView(it) }
        buttons["debug"] = chip("👁 Debug") { toggleDebug() }.also { row2.addView(it) }
        buttons["app"] = chip("☰") { openApp() }.also { row2.addView(it) }
        b.addView(row1); b.addView(row2)
        root.addView(b)
        body = b

        val lp = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, true)
        lp.x = (20 * dp).toInt(); lp.y = (20 * dp).toInt()
        // drag by the title
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        title.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                    runCatching { wm.updateViewLayout(root, lp) }
                }
                MotionEvent.ACTION_UP -> updatePanelMask()
            }
            true
        }
        wm.addView(root, lp)
        panel = root; panelLp = lp
        refreshPanel()
        ui.postDelayed({ updatePanelMask() }, 300)
    }

    private fun updatePanelMask() {
        val p = panel ?: return
        val (sw, sh) = screenSize()
        val loc = IntArray(2); p.getLocationOnScreen(loc)
        BotHub.cfg.panelMask = floatArrayOf(
            loc[0] / sw, loc[1] / sh, (loc[0] + p.width) / sw, (loc[1] + p.height) / sh,
        )
    }

    fun refreshPanel() {
        ui.post {
            val c = BotHub.cfg
            buttons["start"]?.apply {
                text = if (BotHub.playing) "■ Stop" else "▶ Start"
                (background as GradientDrawable).setColor(if (BotHub.playing) Color.rgb(170, 40, 40) else Color.rgb(30, 140, 70))
            }
            buttons["map"]?.text = "Map: " + c.mapMode.replaceFirstChar { it.uppercase() }
            buttons["team"]?.apply {
                text = "Car: " + c.team.replaceFirstChar { it.uppercase() }
                (background as GradientDrawable).setColor(if (c.team == "blue") Color.rgb(30, 90, 190) else Color.rgb(210, 110, 20))
            }
            buttons["style"]?.text = when (c.aggro) { -1 -> "Style: Calm"; 1 -> "Style: Aggro"; else -> "Style: Normal" }
            buttons["debug"]?.alpha = if (debugView != null) 1f else 0.6f
        }
    }

    private val statusLoop = object : Runnable {
        override fun run() {
            val s = BotHub.lastState
            statusTv?.text = if (!BotHub.captureActive) "Capture off – tap ☰ to start it"
            else {
                fun f(o: Obj?) = if (o?.found == true) "✓" else "✗"
                "${s?.mapName ?: "-"} • ${BotHub.mode} • ${BotHub.fps.toInt()}fps\nball ${f(s?.ball)}  me ${f(s?.me)}  opp ${f(s?.opp)}"
            }
            debugView?.invalidate()
            ui.postDelayed(this, if (debugView != null) 66 else 250)
        }
    }

    // ---------- panel actions ----------
    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toggleStart() {
        if (!BotHub.captureActive) { toast("Start screen capture first"); openApp(); return }
        BotHub.playing = !BotHub.playing
        if (BotHub.playing) BotHub.resetBrain = true else engine?.target = Controls()
        refreshPanel()
    }

    private fun cycleMap() {
        val c = BotHub.cfg
        c.mapMode = when (c.mapMode) { "auto" -> "short"; "short" -> "large"; else -> "auto" }
        BotHub.save(this); refreshPanel()
    }

    private fun cycleTeam() {
        val c = BotHub.cfg
        c.team = if (c.team == "blue") "orange" else "blue"
        BotHub.resetBrain = true
        BotHub.save(this); refreshPanel()
    }

    private fun cycleStyle() {
        val c = BotHub.cfg
        c.aggro = when (c.aggro) { -1 -> 0; 0 -> 1; else -> -1 }
        BotHub.save(this); refreshPanel()
    }

    private fun toggleDebug() {
        val d = debugView
        if (d != null) {
            runCatching { wm.removeView(d) }; debugView = null
        } else {
            val v = DebugView(this)
            wm.addView(v, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false))
            debugView = v
            panel?.let { p -> panelLp?.let { runCatching { wm.removeView(p); wm.addView(p, it) } } }  // keep panel on top
        }
        refreshPanel()
    }

    // ---------- calibration ----------
    private fun openCalibration() {
        if (calibRoot != null) return
        val wasPlaying = BotHub.playing
        BotHub.playing = false; engine?.target = Controls(); refreshPanel()
        panel?.visibility = View.GONE

        val root = FrameLayout(this)
        val canvas = CalibView(this)
        root.addView(canvas, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(Color.argb(220, 20, 22, 28)) }
            val p = (4 * dp).toInt(); setPadding(p, p, p, p)
        }
        val fieldBtn = chip("Field: Short") {}
        fieldBtn.setOnClickListener {
            canvas.map = if (canvas.map == "short") "large" else "short"
            fieldBtn.text = "Field: " + canvas.map.replaceFirstChar { it.uppercase() }
            canvas.invalidate()
        }
        bar.addView(fieldBtn)
        bar.addView(chip("Stick −") { BotHub.cfg.stickRadius = (BotHub.cfg.stickRadius - 0.005f).coerceAtLeast(0.02f); canvas.invalidate() })
        bar.addView(chip("Stick +") { BotHub.cfg.stickRadius = (BotHub.cfg.stickRadius + 0.005f).coerceAtMost(0.15f); canvas.invalidate() })
        bar.addView(chip("Learn ball") {
            val s = BotHub.lastState
            if (!BotHub.captureActive) toast("Start screen capture first")
            else if (s == null || !s.ball.found) toast("Can't see the ball right now")
            else {
                BotHub.cfg.ballRadius[canvas.map] = s.ball.r.toFloat()
                toast("Ball size saved for ${canvas.map}: %.3f".format(s.ball.r))
            }
        })
        bar.addView(chip("Test") { runInputTest(root) })
        bar.addView(chip("✓ Done", Color.rgb(30, 140, 70)) {
            BotHub.save(this)
            runCatching { wm.removeView(root) }; calibRoot = null
            panel?.visibility = View.VISIBLE
            BotHub.playing = wasPlaying && BotHub.captureActive
            BotHub.resetBrain = true
            refreshPanel(); ui.postDelayed({ updatePanelMask() }, 200)
        })
        root.addView(bar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).also { it.topMargin = (8 * dp).toInt() })

        wm.addView(root, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, true))
        calibRoot = root
        toast("Drag the circles onto the game buttons and the green box onto the field")
    }

    /** Hides the setup screen, presses jump, boost, then moves the stick each way. */
    private fun runInputTest(root: View) {
        val e = engine ?: return
        root.visibility = View.GONE
        val seq = listOf(
            300L to Controls(jump = true), 300L to Controls(),
            300L to Controls(boost = true), 300L to Controls(),
            600L to Controls(1f, 0f), 600L to Controls(-1f, 0f),
            600L to Controls(0f, 1f), 600L to Controls(0f, -1f), 200L to Controls(),
        )
        var t = 400L   // give the overlay time to disappear
        for ((dur, c) in seq) { ui.postDelayed({ e.override = c }, t); t += dur }
        ui.postDelayed({ e.override = null; root.visibility = View.VISIBLE }, t)
    }

    // ---------- views ----------
    private fun normToView(v: View, nx: Float, ny: Float): Pair<Float, Float> {
        val (sw, sh) = screenSize(); val loc = IntArray(2); v.getLocationOnScreen(loc)
        return Pair(nx * sw - loc[0], ny * sh - loc[1])
    }

    private fun viewToNorm(v: View, x: Float, y: Float): Pair<Float, Float> {
        val (sw, sh) = screenSize(); val loc = IntArray(2); v.getLocationOnScreen(loc)
        return Pair(((x + loc[0]) / sw).coerceIn(0f, 1f), ((y + loc[1]) / sh).coerceIn(0f, 1f))
    }

    private inner class DebugView(ctx: Context) : View(ctx) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14 * dp; color = Color.YELLOW }

        override fun onDraw(c: Canvas) {
            val s = BotHub.lastState ?: return
            val (sw, _) = screenSize()
            val f = BotHub.cfg.field[s.mapName]!!
            val (x0, y0) = normToView(this, f[0], f[1]); val (x1, y1) = normToView(this, f[2], f[3])
            stroke.color = Color.GREEN; c.drawRect(x0, y0, x1, y1, stroke)
            for ((o, col, name) in listOf(
                Triple(s.ball, Color.MAGENTA, "ball"), Triple(s.me, Color.GREEN, "me"), Triple(s.opp, Color.RED, "opp"),
            )) {
                if (!o.found) continue
                val (x, y) = normToView(this, o.sx.toFloat(), o.sy.toFloat())
                stroke.color = col
                c.drawCircle(x, y, maxOf(10 * dp, (o.r * sw).toFloat()), stroke)
                c.drawText(name, x + 14 * dp, y - 14 * dp, text)
            }
            val ctl = engine?.target ?: Controls()
            c.drawText("${s.mapName}  ${BotHub.mode}  stick(%.1f,%.1f) J=${if (ctl.jump) 1 else 0} B=${if (ctl.boost) 1 else 0}"
                .format(ctl.stickX, ctl.stickY), x0 + 8 * dp, y1 - 8 * dp, text)
        }
    }

    private inner class CalibView(ctx: Context) : View(ctx) {
        var map = "short"
        private var drag: String? = null
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14 * dp; color = Color.YELLOW; isFakeBoldText = true }

        private fun handles(): Map<String, Pair<Float, Float>> {
            val c = BotHub.cfg; val f = c.field[map]!!
            return mapOf(
                "stick" to normToView(this, c.stick.x, c.stick.y),
                "jump" to normToView(this, c.jump.x, c.jump.y),
                "boost" to normToView(this, c.boost.x, c.boost.y),
                "tl" to normToView(this, f[0], f[1]),
                "br" to normToView(this, f[2], f[3]),
            )
        }

        override fun onDraw(c: Canvas) {
            val h = handles(); val (sw, _) = screenSize()
            val (x0, y0) = h["tl"]!!; val (x1, y1) = h["br"]!!
            stroke.color = Color.GREEN; c.drawRect(x0, y0, x1, y1, stroke)
            text.color = Color.GREEN
            c.drawText("field ($map) – drag the corners", x0 + 10 * dp, y0 + 22 * dp, text)
            fill.color = Color.GREEN
            c.drawCircle(x0, y0, 12 * dp, fill); c.drawCircle(x1, y1, 12 * dp, fill)

            val (scx, scy) = h["stick"]!!
            stroke.color = Color.CYAN
            c.drawCircle(scx, scy, BotHub.cfg.stickRadius * sw, stroke)
            c.drawLine(scx - 12 * dp, scy, scx + 12 * dp, scy, stroke); c.drawLine(scx, scy - 12 * dp, scx, scy + 12 * dp, stroke)
            text.color = Color.CYAN; c.drawText("STICK", scx - 20 * dp, scy - BotHub.cfg.stickRadius * sw - 6 * dp, text)

            for ((k, col) in listOf("jump" to Color.YELLOW, "boost" to Color.rgb(255, 120, 255))) {
                val (x, y) = h[k]!!
                stroke.color = col; c.drawCircle(x, y, 26 * dp, stroke)
                text.color = col; c.drawText(k.uppercase(), x - 20 * dp, y - 32 * dp, text)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    drag = handles().entries.minByOrNull { hypot(it.value.first - e.x, it.value.second - e.y) }
                        ?.takeIf { hypot(it.value.first - e.x, it.value.second - e.y) < 60 * dp }?.key
                }
                MotionEvent.ACTION_MOVE -> {
                    val k = drag ?: return true
                    val (nx, ny) = viewToNorm(this, e.x, e.y)
                    val c = BotHub.cfg; val f = c.field[map]!!
                    when (k) {
                        "stick" -> c.stick = Pt(nx, ny)
                        "jump" -> c.jump = Pt(nx, ny)
                        "boost" -> c.boost = Pt(nx, ny)
                        "tl" -> { f[0] = minOf(nx, f[2] - 0.1f); f[1] = minOf(ny, f[3] - 0.1f) }
                        "br" -> { f[2] = maxOf(nx, f[0] + 0.1f); f[3] = maxOf(ny, f[1] + 0.1f) }
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = null
            }
            return true
        }
    }
}
