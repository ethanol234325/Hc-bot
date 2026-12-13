package com.ssbot

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the ball and both cars with the neural net, works out which car is ours,
 * and tracks everything over time. Pure Kotlin.
 *
 * Which car is ours: the game draws a green marker above your own car
 * (the boost ring, or the arrow at kickoff). Cars are told apart by team colour.
 */
class Vision(private val cfg: BotConfig, private val net: Net) {

    private class Tracker(val alpha: Double, val hold: Double) {
        val o = Obj(); var tSeen = -1e9
        fun update(x: Double?, y: Double?, score: Double, t: Double): Obj {
            if (x != null && y != null) {
                if (o.found && t - tSeen < 0.5) {
                    val dt = max(t - tSeen, 1e-3)
                    val nvx = (x - o.x) / dt; val nvy = (y - o.y) / dt
                    o.vx = alpha * nvx + (1 - alpha) * o.vx; o.vy = alpha * nvy + (1 - alpha) * o.vy
                } else { o.vx = 0.0; o.vy = 0.0 }
                o.x = x; o.y = y; o.score = score; o.found = true; tSeen = t
            } else if (t - tSeen > hold) {
                o.found = false
            } else if (o.found) {
                val dt = t - tSeen
                return o.copy().also { it.x += o.vx * dt; it.y += o.vy * dt }
            }
            return o.copy()
        }
        fun predict(t: Double): Pair<Double, Double>? =
            if (!o.found) null else Pair(o.x + o.vx * (t - tSeen), o.y + o.vy * (t - tSeen))
    }

    private val ballT = Tracker(0.5, 0.3)
    private val meT = Tracker(0.4, 0.4)
    private val oppT = Tracker(0.4, 0.4)
    private val teamVotes = ArrayDeque<String>()
    private var floorY = 0.78
    private val floorHist = ArrayDeque<DoubleArray>()   // (t, y) of cars that look grounded
    private var lastT = 0.0
    private var input = FloatArray(3 * Net.IH * Net.IW)

    var lastMarkers: List<DoubleArray> = emptyList(); private set
    var lastCars: List<Pair<Net.Peak, String?>> = emptyList(); private set

    fun myTeam(): String? {
        if (cfg.team == "blue" || cfg.team == "orange") return cfg.team
        if (teamVotes.size < 4) return null
        val b = teamVotes.count { it == "blue" }
        return if (b * 2 >= teamVotes.size) "blue" else "orange"
    }

    fun process(px: IntArray, w: Int, h: Int, t: Double): GameState {
        val dt = (t - lastT).coerceIn(0.0, 0.5); lastT = t
        net.prepare(px, w, h, input)
        val o = net.forward(input)
        val panel = cfg.panelMask
        fun inPanel(p: Net.Peak) = panel != null && p.x >= panel[0] && p.x <= panel[2] && p.y >= panel[1] && p.y <= panel[3]
        val balls = net.peaks(o, 0, 0.45, 3).filterNot { inPanel(it) }
        val cars = net.peaks(o, 1, 0.3, 4).filterNot { inPanel(it) }

        // ---- team colour of each car ----
        val teamed = cars.map { Pair(it, teamOf(px, w, h, it.x, it.y)) }
        lastCars = teamed
        // ---- our green marker (boost ring / kickoff arrow) ----
        val markers = greenMarkers(px, w, h)
        lastMarkers = markers
        for ((c, team) in teamed) {
            if (team == null) continue
            for (m in markers) {
                if (abs(m[0] - c.x) < 0.04 && c.y - m[1] in 0.02..0.16) {
                    teamVotes.addLast(team); if (teamVotes.size > 40) teamVotes.removeFirst()
                }
            }
        }
        val mine = myTeam()

        // ---- assign me / opponent ----
        // Team colour is the strongest clue once known: we can never be a car painted in the enemy colour.
        fun colourOf(p: Net.Peak) = teamed.firstOrNull { it.first === p }?.second
        val carList = teamed.map { it.first }
        val mePred = meT.predict(t); val oppPred = oppT.predict(t)
        fun nearest(list: List<Net.Peak>, pred: Pair<Double, Double>?) =
            if (pred == null) list.maxByOrNull { it.score }
            else list.minByOrNull { hypot(it.x - pred.first, it.y - pred.second) - it.score * 0.05 }
        val notEnemy = carList.filter { mine == null || colourOf(it) != (if (mine == "blue") "orange" else "blue") }
        // 1) car with our green marker right above it (and not enemy-coloured)
        var meP: Net.Peak? = notEnemy.firstOrNull { c -> markers.any { m -> abs(m[0] - c.x) < 0.04 && c.y - m[1] in 0.02..0.16 } }
        // 2) a car in our colour
        if (meP == null && mine != null) meP = nearest(notEnemy.filter { colourOf(it) == mine }, mePred)
        // 3) an unreadable car right where we just were
        if (meP == null) meP = closest(notEnemy.filter { colourOf(it) == null || mine == null }, mePred, 0.06)

        val others = carList.filter { it !== meP }
        var oppP: Net.Peak? = null
        if (mine != null) oppP = nearest(others.filter { colourOf(it) != null && colourOf(it) != mine }, oppPred)
        if (oppP == null) oppP = closest(others.filter { colourOf(it) == null || mine == null }, oppPred, 0.08)
        if (oppP == null && mine == null) oppP = others.filter { it.score > 0.6 }.maxByOrNull { it.score }

        // ---- ball: best score, but stick with the tracked ball if a rival is only slightly better ----
        var ballP = balls.firstOrNull()
        val pred = ballT.predict(t)
        if (pred != null && balls.size > 1) {
            val near = balls.minByOrNull { hypot(it.x - pred.first, it.y - pred.second) }!!
            if (near !== ballP && ballP != null && ballP.score - near.score < 0.25) ballP = near
        }
        if (ballP != null && ballP.score < 0.5 && pred == null) ballP = null   // weak + no history = ignore

        // ---- floor estimate: where cars usually sit (80th percentile of recent car heights) ----
        for (c in listOfNotNull(meP, oppP)) floorHist.addLast(doubleArrayOf(t, c.y))
        while (floorHist.isNotEmpty() && t - floorHist.first()[0] > 4.0) floorHist.removeFirst()
        if (floorHist.size >= 8) {
            val ys = floorHist.map { it[1] }.sorted()
            val target = ys[(ys.size * 0.6).toInt().coerceAtMost(ys.size - 1)].coerceIn(0.55, 0.92)
            floorY += (target - floorY) * min(1.0, dt * 3)
        }

        return GameState(
            t, cfg.mapMode,
            ballT.update(ballP?.x, ballP?.y, ballP?.score ?: 0.0, t),
            meT.update(meP?.x, meP?.y, meP?.score ?: 0.0, t),
            oppT.update(oppP?.x, oppP?.y, oppP?.score ?: 0.0, t),
            mine, w.toDouble() / h, floorY,
        )
    }

    private fun closest(list: List<Net.Peak>, p: Pair<Double, Double>?, maxD: Double): Net.Peak? {
        if (p == null) return null
        val c = list.minByOrNull { hypot(it.x - p.first, it.y - p.second) } ?: return null
        return if (hypot(c.x - p.first, c.y - p.second) < maxD) c else null
    }

    private fun hsv(c: Int): IntArray {
        val r = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val b = c and 0xff
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
        val s = if (mx == 0) 0 else 255 * d / mx
        var hh = if (d == 0) 0 else when (mx) {
            r -> 60 * (g - b) / d
            g -> 120 + 60 * (b - r) / d
            else -> 240 + 60 * (r - g) / d
        }
        if (hh < 0) hh += 360
        return intArrayOf(hh / 2, s, mx)
    }

    /** Count orange vs blue/purple paint around a car. */
    private fun teamOf(px: IntArray, w: Int, h: Int, nx: Double, ny: Double): String? {
        val r = (0.035 * h).toInt().coerceAtLeast(3)
        val cx = (nx * w).toInt(); val cy = (ny * h).toInt()
        var org = 0; var blu = 0
        var y = max(0, cy - r)
        while (y < min(h, cy + r / 2)) {
            var x = max(0, cx - r)
            while (x < min(w, cx + r)) {
                val (hh, s, v) = hsv(px[y * w + x])
                if (hh in 3..22 && s > 120 && v > 90) org++
                else if (hh in 100..145 && s > 90 && v > 60) blu++
                x += 1
            }
            y += 1
        }
        if (org + blu < 6) return null
        return if (org > blu) "orange" else "blue"
    }

    /** Bright green blobs (our boost ring / kickoff arrow). Returns [x, y] normalised centres. */
    private fun greenMarkers(px: IntArray, w: Int, h: Int): List<DoubleArray> {
        val step = 2
        val gw = w / step; val gh = h / step
        val m = BooleanArray(gw * gh)
        for (gy in (gh * 13 / 100) until (gh * 88 / 100)) for (gx in 0 until gw) {
            val (hh, s, v) = hsv(px[(gy * step) * w + gx * step])
            if (hh in 45..90 && s > 170 && v > 190) m[gy * gw + gx] = true
        }
        val out = ArrayList<DoubleArray>()
        val stack = IntArray(gw * gh)
        for (start in m.indices) {
            if (!m[start]) continue
            var sp = 0; stack[sp++] = start; m[start] = false
            var area = 0; var x0 = gw; var x1 = 0; var y0 = gh; var y1 = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % gw; val y = i / gw
                area++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                if (x > 0 && m[i - 1]) { m[i - 1] = false; stack[sp++] = i - 1 }
                if (x < gw - 1 && m[i + 1]) { m[i + 1] = false; stack[sp++] = i + 1 }
                if (y > 0 && m[i - gw]) { m[i - gw] = false; stack[sp++] = i - gw }
                if (y < gh - 1 && m[i + gw]) { m[i + gw] = false; stack[sp++] = i + gw }
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1; val d = max(bw, bh)
            if (d < 0.02 * gh || d > 0.09 * gh || area < 6) continue
            if (bw.toDouble() / bh !in 0.6..1.7) continue
            out.add(doubleArrayOf((x0 + x1 + 1) / 2.0 / gw, (y0 + y1 + 1) / 2.0 / gh))
        }
        return out
    }
}
