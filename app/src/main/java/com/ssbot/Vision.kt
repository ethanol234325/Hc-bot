package com.ssbot

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/** Finds the ball and both cars in an ARGB pixel buffer. Pure Kotlin. */
class Vision(private val cfg: BotConfig) {

    private class Tracker(val alpha: Double, val hold: Double = 0.25) {
        val o = Obj()
        var tSeen = -1e9

        fun update(det: DoubleArray?, t: Double): Obj {
            if (det != null) {
                val (x, y, sx, sy, r) = det
                if (o.found && t - tSeen < 0.5) {
                    val dt = max(t - tSeen, 1e-3)
                    o.vx = alpha * (x - o.x) / dt + (1 - alpha) * o.vx
                    o.vy = alpha * (y - o.y) / dt + (1 - alpha) * o.vy
                } else {
                    o.vx = 0.0; o.vy = 0.0
                }
                o.x = x; o.y = y; o.sx = sx; o.sy = sy; o.r = r; o.found = true
                tSeen = t
            } else if (t - tSeen > hold) {
                o.found = false
            } else if (o.found) {           // briefly lost: dead-reckon
                val dt = t - tSeen
                return o.copy().also { it.x += o.vx * dt; it.y += o.vy * dt }
            }
            return o.copy()
        }
    }

    private operator fun DoubleArray.component5() = this[4]

    private val ballT = Tracker(0.5)
    private val meT = Tracker(0.4)
    private val oppT = Tracker(0.4)
    private val votes = ArrayDeque<String>()

    private var labels = ByteArray(0)
    private var stack = IntArray(0)

    /** Blob = (cx, cy, radius) normalised, plus area/fill for scoring. */
    private class Blob(val cx: Double, val cy: Double, val r: Double, val area: Int, val fill: Double)

    fun process(px: IntArray, w: Int, h: Int, t: Double): GameState {
        val n = w * h
        if (labels.size != n) { labels = ByteArray(n); stack = IntArray(n) }
        classify(px, w, h)
        val (ball, blue, orange) = findBlobs(w, h)
        val meB = if (cfg.team == "blue") blue else orange
        val oppB = if (cfg.team == "blue") orange else blue
        val mapName = pickMap(ball)

        fun det(b: Blob?): DoubleArray? {
            if (b == null) return null
            val f = toField(b.cx, b.cy, mapName)
            return doubleArrayOf(f.first, f.second, b.cx, b.cy, b.r)
        }
        return GameState(t, mapName, ballT.update(det(ball), t), meT.update(det(meB), t), oppT.update(det(oppB), t))
    }

    // label: 0 none, 1 ball, 2 blue, 3 orange
    private fun classify(px: IntArray, w: Int, h: Int) {
        val hud = ArrayList(cfg.hudMask).also { l -> cfg.panelMask?.let { l.add(it) } }
        val ballOnly = cfg.ballOnlyMasks()
        fun inAny(rects: List<FloatArray>, nx: Float, ny: Float): Boolean {
            for (r in rects) if (nx >= r[0] && nx <= r[2] && ny >= r[1] && ny <= r[3]) return true
            return false
        }
        for (y in 0 until h) {
            val ny = y.toFloat() / h
            for (x in 0 until w) {
                val i = y * w + x
                val nx = x.toFloat() / w
                if (inAny(hud, nx, ny)) { labels[i] = 0; continue }
                val c = px[i]
                val r = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val b = c and 0xff
                val mx = max(r, max(g, b)); val mn = minOf(r, g, b)
                val d = mx - mn
                val s = if (mx == 0) 0 else 255 * d / mx
                var lab: Byte = 0
                if (s <= Colors.BALL_S_MAX && mx >= Colors.BALL_V_MIN) {
                    if (!inAny(ballOnly, nx, ny)) lab = 1
                } else if (d > 0) {
                    var hh = when (mx) {
                        r -> 60 * (g - b) / d
                        g -> 120 + 60 * (b - r) / d
                        else -> 240 + 60 * (r - g) / d
                    }
                    if (hh < 0) hh += 360
                    hh /= 2
                    if (hh in Colors.BLUE_H_MIN..Colors.BLUE_H_MAX && s >= Colors.BLUE_S_MIN && mx >= Colors.BLUE_V_MIN) lab = 2
                    else if (hh in Colors.ORANGE_H_MIN..Colors.ORANGE_H_MAX && s >= Colors.ORANGE_S_MIN && mx >= Colors.ORANGE_V_MIN) lab = 3
                }
                labels[i] = lab
            }
        }
    }

    private fun findBlobs(w: Int, h: Int): Triple<Blob?, Blob?, Blob?> {
        var ball: Blob? = null; var ballScore = 0.0
        var blue: Blob? = null; var orange: Blob? = null
        val minCar = (0.0004 * w * h).toInt().coerceAtLeast(6)
        val maxCar = (0.05 * w * h).toInt()
        for (start in 0 until w * h) {
            val lab = labels[start].toInt()
            if (lab == 0) continue
            // flood fill this component
            var sp = 0
            stack[sp++] = start; labels[start] = 0
            var area = 0; var minX = w; var maxX = 0; var minY = h; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]
                val x = i % w; val y = i / w
                area++
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (x > 0 && labels[i - 1].toInt() == lab) { labels[i - 1] = 0; stack[sp++] = i - 1 }
                if (x < w - 1 && labels[i + 1].toInt() == lab) { labels[i + 1] = 0; stack[sp++] = i + 1 }
                if (y > 0 && labels[i - w].toInt() == lab) { labels[i - w] = 0; stack[sp++] = i - w }
                if (y < h - 1 && labels[i + w].toInt() == lab) { labels[i + w] = 0; stack[sp++] = i + w }
            }
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            val rPx = max(bw, bh) / 2.0
            val cx = (minX + maxX + 1) / 2.0 / w
            val cy = (minY + maxY + 1) / 2.0 / h
            when (lab) {
                1 -> {
                    if (rPx < 0.008 * w || rPx > 0.06 * w || area < 8) continue
                    val aspect = bw.toDouble() / bh
                    if (aspect < 0.6 || aspect > 1.6) continue
                    val fill = area / (PI * rPx * rPx)
                    if (fill < 0.55) continue
                    val score = fill * area
                    if (score > ballScore) { ballScore = score; ball = Blob(cx, cy, rPx / w, area, fill) }
                }
                2, 3 -> {
                    if (area < minCar || area > maxCar) continue
                    val b = Blob(cx, cy, rPx / w, area, 0.0)
                    if (lab == 2) { if (blue == null || area > blue.area) blue = b }
                    else { if (orange == null || area > orange.area) orange = b }
                }
            }
        }
        return Triple(ball, blue, orange)
    }

    private fun pickMap(ball: Blob?): String {
        if (cfg.mapMode == "short" || cfg.mapMode == "large") return cfg.mapMode
        if (ball != null) {
            val vote = cfg.ballRadius.minByOrNull { abs(it.value - ball.r) }!!.key
            votes.addLast(vote)
            if (votes.size > 60) votes.removeFirst()
        }
        if (votes.isEmpty()) return "short"
        return if (votes.count { it == "large" } * 2 > votes.size) "large" else "short"
    }

    fun toField(sx: Double, sy: Double, mapName: String): Pair<Double, Double> {
        val f = cfg.field[mapName]!!
        val fx = (sx - f[0]) / (f[2] - f[0]) * 2 - 1
        val fy = (f[3] - sy) / (f[3] - f[1])
        return Pair(fx.coerceIn(-1.2, 1.2), fy.coerceIn(-0.2, 1.2))
    }
}
