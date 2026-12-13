package com.ssbot

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the ball and the cars with the neural net, then works out who is who:
 *  - YOUR car has a bright green marker above it (boost ring, or the arrow at kickoff).
 *  - The OPPONENT has a name tag above it, coloured in their team colour.
 * Car paint is ignored (bots and decals use any colour).
 * Only small windows above each car are scanned, so this is cheap. Pure Kotlin.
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

    /** What we found above one car. */
    class CarInfo(val p: Net.Peak, val marker: Boolean, val tag: String?)
    /** A name tag on screen: centre + size normalised, and its colour. */
    class Tag(val x: Double, val y: Double, val w: Double, val h: Double, val team: String)

    private var cls = ByteArray(0)
    private var stack = IntArray(0)
    var lastTags: List<Tag> = emptyList(); private set

    private val ballT = Tracker(0.5, 0.3)
    private val meT = Tracker(0.4, 0.4)
    private val oppT = Tracker(0.4, 0.5)
    private val oppTeamVotes = ArrayDeque<String>()
    private var floorY = 0.78
    private val floorHist = ArrayDeque<DoubleArray>()
    private var lastT = 0.0
    private val input = FloatArray(3 * Net.IH * Net.IW)

    var lastCars: List<CarInfo> = emptyList(); private set

    /** Our team = the opposite of the opponent's name-tag colour (or forced in settings). */
    fun myTeam(): String? {
        if (cfg.team == "blue" || cfg.team == "orange") return cfg.team
        if (oppTeamVotes.size < 3) return null
        val b = oppTeamVotes.count { it == "blue" }
        return if (b * 2 >= oppTeamVotes.size) "orange" else "blue"
    }

    fun process(px: IntArray, w: Int, h: Int, t: Double): GameState {
        val dt = (t - lastT).coerceIn(0.0, 0.5); lastT = t
        net.prepare(px, w, h, input)
        val o = net.forward(input)
        val panel = cfg.panelMask
        fun inPanel(p: Net.Peak) = panel != null && p.x >= panel[0] && p.x <= panel[2] && p.y >= panel[1] && p.y <= panel[3]
        val balls = net.peaks(o, 0, 0.45, 3).filterNot { inPanel(it) }
        val cars = net.peaks(o, 1, 0.3, 4).filterNot { inPanel(it) }

        // ---- name tags anywhere on screen (opponent), filtered by the opponent's team once known ----
        var tags = findTags(px, w, h).filterNot { panel != null && it.x >= panel[0] && it.x <= panel[2] && it.y >= panel[1] && it.y <= panel[3] }
        val oppTeam = oppTeamSettled()
        if (oppTeam != null) tags = tags.filter { it.team == oppTeam }
        lastTags = tags
        val oppPred = oppT.predict(t)
        val tag: Tag? = if (oppPred == null) tags.maxByOrNull { it.w * it.h }
            else tags.minByOrNull { hypot(it.x - oppPred.first, it.y + 1.9 * it.h - oppPred.second) }
        tag?.let { oppTeamVotes.addLast(it.team); if (oppTeamVotes.size > 40) oppTeamVotes.removeFirst() }

        fun under(tg: Tag, p: Net.Peak) = abs(p.x - tg.x) < 0.05 && p.y - tg.y in 0.0..0.14
        val infos = cars.map { c -> CarInfo(c, hasMarker(px, w, h, c), if (tag != null && under(tag, c)) tag.team else null) }
        lastCars = infos

        // ---- who is who ----
        val mePred = meT.predict(t)
        fun dist(p: Net.Peak, q: Pair<Double, Double>?) = if (q == null) 9.0 else hypot(p.x - q.first, p.y - q.second)
        var me: CarInfo? = infos.filter { it.marker && it.tag == null }.minByOrNull { dist(it.p, mePred) }
        if (me == null) me = infos.filter { it.tag == null && dist(it.p, mePred) < 0.07 }.minByOrNull { dist(it.p, mePred) }

        // opponent: the car under the tag, or (if the net missed the car) a point just below the tag
        var oppX: Double? = null; var oppY: Double? = null; var oppScore = 0.0
        val tagged = infos.firstOrNull { it.tag != null && it !== me }
        if (tagged != null) { oppX = tagged.p.x; oppY = tagged.p.y; oppScore = tagged.p.score }
        else if (tag != null) { oppX = tag.x; oppY = tag.y + 1.9 * tag.h; oppScore = 0.5 }
        else {
            val c = infos.filter { it !== me && !it.marker && dist(it.p, oppPred) < 0.09 }.minByOrNull { dist(it.p, oppPred) }
            if (c != null) { oppX = c.p.x; oppY = c.p.y; oppScore = c.p.score }
        }

        // ---- ball ----
        var ballP = balls.firstOrNull()
        val pred = ballT.predict(t)
        if (pred != null && balls.size > 1) {
            val near = balls.minByOrNull { hypot(it.x - pred.first, it.y - pred.second) }!!
            if (near !== ballP && ballP != null && ballP.score - near.score < 0.25) ballP = near
        }
        if (ballP != null && ballP.score < 0.5 && pred == null) ballP = null

        // ---- floor: where cars usually sit ----
        me?.let { floorHist.addLast(doubleArrayOf(t, it.p.y)) }
        oppY?.let { floorHist.addLast(doubleArrayOf(t, it)) }
        while (floorHist.isNotEmpty() && t - floorHist.first()[0] > 4.0) floorHist.removeFirst()
        if (floorHist.size >= 8) {
            val ys = floorHist.map { it[1] }.sorted()
            val target = ys[(ys.size * 0.6).toInt().coerceAtMost(ys.size - 1)].coerceIn(0.55, 0.92)
            floorY += (target - floorY) * min(1.0, dt * 3)
        }

        return GameState(
            t, cfg.mapMode,
            ballT.update(ballP?.x, ballP?.y, ballP?.score ?: 0.0, t),
            meT.update(me?.p?.x, me?.p?.y, me?.p?.score ?: 0.0, t),
            oppT.update(oppX, oppY, oppScore, t),
            myTeam(), w.toDouble() / h, floorY,
        )
    }

    // ---------- pixel helpers ----------
    /** 0 = nothing, 1 = green marker, 2 = blue tag, 3 = orange tag, 4 = white text */
    private fun classify(c: Int): Int {
        val r = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val b = c and 0xff
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
        val s = if (mx == 0) 0 else 255 * d / mx
        if (mx >= 225 && s <= 120) return 4
        if (d == 0) return 0
        var hh = when (mx) {
            r -> 60 * (g - b) / d
            g -> 120 + 60 * (b - r) / d
            else -> 240 + 60 * (r - g) / d
        }
        if (hh < 0) hh += 360
        hh /= 2
        if (hh in 45..90 && s > 170 && mx > 190) return 1
        if (hh in 103..118 && s in 70..240 && mx >= 150) return 2
        if (hh in 5..22 && s >= 110 && mx >= 170) return 3
        return 0
    }

    /** Green ring / arrow just above this car? */
    private fun hasMarker(px: IntArray, w: Int, h: Int, p: Net.Peak): Boolean {
        val x0 = max(0, ((p.x - 0.035) * w).toInt()); val x1 = min(w, ((p.x + 0.035) * w).toInt())
        val y0 = max(0, ((p.y - 0.17) * h).toInt()); val y1 = min(h, ((p.y - 0.01) * h).toInt())
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) if (classify(px[y * w + x]) == 1) n++
        return n >= max(12, (0.00006 * w * h).toInt())
    }

    private fun oppTeamSettled(): String? {
        if (oppTeamVotes.size < 8) return null
        val b = oppTeamVotes.count { it == "blue" }
        return when { b * 10 >= oppTeamVotes.size * 7 -> "blue"; (oppTeamVotes.size - b) * 10 >= oppTeamVotes.size * 7 -> "orange"; else -> null }
    }

    /** Name tags: a solid blue/orange rectangle with white text inside. Scans the lower 3/4 of the screen at half resolution. */
    private fun findTags(px: IntArray, fw: Int, fh: Int): List<Tag> {
        val w = fw / 2; val h = fh / 2
        val n = w * h
        if (cls.size != n) { cls = ByteArray(n); stack = IntArray(n) }
        val yStart = (0.27 * h).toInt()
        java.util.Arrays.fill(cls, 0, yStart * w, 0)
        for (y in yStart until h) {
            val src = (2 * y) * fw
            for (x in 0 until w) {
                val k = classify(px[src + 2 * x])
                cls[y * w + x] = if (k == 2 || k == 3 || k == 4) k.toByte() else 0
            }
        }
        val out = ArrayList<Tag>()
        val seen = BooleanArray(n)
        for (start in yStart * w until n) {
            val k = cls[start].toInt()
            if ((k != 2 && k != 3) || seen[start]) continue
            var sp = 0; stack[sp++] = start; seen[start] = true
            var area = 0; var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w
                area++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val xx = x + dx; val yy = y + dy
                    if (xx < 0 || xx >= w || yy < yStart || yy >= h) continue
                    val j = yy * w + xx
                    if (!seen[j] && cls[j].toInt() == k) { seen[j] = true; stack[sp++] = j }
                }
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (bh < 0.014 * h || bh > 0.042 * h || bw < 0.03 * w || bw > 0.13 * w) continue
            val ar = bw.toDouble() / bh
            if (ar < 2.5 || ar > 9.0) continue
            if (area < 0.4 * bw * bh) continue
            var white = 0
            for (y in y0..y1) for (x in x0..x1) if (cls[y * w + x].toInt() == 4) white++
            val fwh = white.toDouble() / (bw * bh)
            if (fwh < 0.05 || fwh > 0.55) continue
            out.add(Tag((x0 + x1 + 1) / 2.0 / w, (y0 + y1 + 1) / 2.0 / h, bw.toDouble() / w, bh.toDouble() / h, if (k == 2) "blue" else "orange"))
        }
        return out
    }
}
