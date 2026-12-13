package com.ssbot

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Hard-coded 1v1 logic. Works in OUR frame: we always attack toward +X.
 *   X: -1 our wall/goal .. +1 their goal.   Y: 0 floor .. 1 ceiling.
 * Stick x is flipped back to the real screen at the end.
 */
class Brain(private val cfg: BotConfig) {

    companion object {
        const val GRAVITY = -2.2      // field units / s^2
        const val BOOST_SPEED = 1.9   // field units / s

        // Short stack: small arena, fast and aggressive.  Large: more room, patient.
        val PROFILES = mapOf(
            "short" to Profile(0.55, 0.05, 0.30, 0.40, 0.13, 0.35, -0.55, 0.20),
            "large" to Profile(0.40, 0.10, 0.40, 0.45, 0.10, 0.30, -0.70, 0.16),
        )
    }

    data class Profile(
        val challengeDist: Double,   // how willing we are to race the opponent to the ball
        val goalSideMargin: Double,  // how far behind the ball we need to be before attacking
        val shadowDist: Double,      // gap to keep when shadowing
        val aerialHeight: Double,    // ball higher than this = aerial
        val flipDist: Double,        // flip into the ball inside this distance
        val boostDist: Double,       // boost if target further than this
        val retreatX: Double,        // how deep to go when retreating
        val kickoffFlip: Double,     // flip distance on kickoff
    ) {
        fun withAggro(a: Int): Profile = if (a == 0) this else copy(
            challengeDist = challengeDist * (1 + 0.2 * a),
            goalSideMargin = goalSideMargin * (1 - 0.3 * a),
            shadowDist = shadowDist * (1 - 0.2 * a),
            aerialHeight = aerialHeight - 0.05 * a,
            flipDist = flipDist * (1 + 0.15 * a),
            retreatX = retreatX + 0.1 * a,
        )
    }

    private class Step(val until: Double, val c: Controls)

    var mode = "idle"; private set
    var defendSide = cfg.defendSide
    private var macro = ArrayList<Step>()
    private var kickoffUntil = 0.0
    private var stillSince: Double? = null
    private var lastJump = -9.0

    private fun canJump(t: Double) = t - lastJump > 1.0

    private fun sign(s: GameState): Double {
        if (defendSide == "auto" && s.me.found && s.ball.found &&
            abs(s.ball.x) < 0.1 && abs(s.ball.vx) < 0.05 && abs(s.me.x) > 0.3
        ) defendSide = if (s.me.x < 0) "left" else "right"
        return if (defendSide == "right") -1.0 else 1.0
    }

    private fun predict(bx: Double, by: Double, bvx: Double, bvy: Double, t: Double): Pair<Double, Double> {
        var x = bx; var y = by; var vx = bvx; var vy = bvy
        val steps = max(1, (t / 0.02).toInt()); val dt = t / steps
        repeat(steps) {
            vy += GRAVITY * dt; x += vx * dt; y += vy * dt
            if (y < 0) { y = 0.0; vy = -vy * 0.6 }
            if (y > 1) { y = 1.0; vy = -vy * 0.6 }
            if (x < -1) { x = -1.0; vx = -vx * 0.6 }
            if (x > 1) { x = 1.0; vx = -vx * 0.6 }
        }
        return Pair(x, y)
    }

    private fun norm(x: Double, y: Double): Triple<Double, Double, Double> {
        val d = hypot(x, y)
        return if (d > 1e-6) Triple(x / d, y / d, d) else Triple(0.0, 0.0, 0.0)
    }

    private fun ctl(sx: Double, sy: Double, j: Boolean = false, b: Boolean = false) =
        Controls(sx.toFloat(), sy.toFloat(), j, b)

    private fun flip(t: Double, dx: Double, dy: Double): Controls {
        lastJump = t
        macro = arrayListOf(
            Step(t + 0.07, ctl(dx, 0.0, true)),
            Step(t + 0.12, ctl(dx, 0.0)),
            Step(t + 0.20, ctl(dx, dy, true)),
            Step(t + 0.55, ctl(dx, dy)),
        )
        return macro[0].c
    }

    private fun jumpAerial(t: Double, dx: Double, dy: Double): Controls {
        lastJump = t
        macro = arrayListOf(
            Step(t + 0.10, ctl(0.0, 1.0, true)),
            Step(t + 0.16, ctl(dx, dy, false, true)),
        )
        return macro[0].c
    }

    private fun out(c: Controls, sign: Double) = Controls(
        (c.stickX * sign).toFloat().coerceIn(-1f, 1f), c.stickY.coerceIn(-1f, 1f), c.jump, c.boost,
    )

    fun tick(s: GameState): Controls {
        val t = s.t
        while (macro.isNotEmpty() && t >= macro[0].until) macro.removeAt(0)
        if (macro.isNotEmpty()) return out(macro[0].c, sign(s))

        if (!(s.me.found && s.ball.found)) { mode = "search"; return Controls() }

        val sg = sign(s)
        val p = PROFILES[s.mapName]!!.withAggro(cfg.aggro)
        val bx = s.ball.x * sg; val by = s.ball.y; val bvx = s.ball.vx * sg; val bvy = s.ball.vy
        val mx = s.me.x * sg; val my = s.me.y
        val ox = if (s.opp.found) s.opp.x * sg else 1.0
        val oy = if (s.opp.found) s.opp.y else 0.0

        // kickoff: ball parked in the middle
        if (abs(bx) < 0.06 && abs(bvx) + abs(bvy) < 0.05 && by < 0.6) {
            if (stillSince == null) stillSince = t
            if (t - stillSince!! > 0.15 && abs(mx) > 0.25) kickoffUntil = t + 2.0
        } else stillSince = null

        if (t < kickoffUntil && abs(bx) < 0.15) {
            mode = "kickoff"
            val (dx, _, d) = norm(bx - mx, by - my)
            if (d < p.kickoffFlip && canJump(t)) {
                kickoffUntil = 0.0
                return out(flip(t, if (dx > 0) 1.0 else -1.0, 0.2), sg)
            }
            return out(ctl(if (dx > 0) 1.0 else -1.0, 0.0, b = true), sg)
        }
        return out(play(t, p, s, bx, by, bvx, bvy, mx, my, ox, oy), sg)
    }

    private fun play(
        t: Double, p: Profile, s: GameState,
        bx: Double, by: Double, bvx: Double, bvy: Double,
        mx: Double, my: Double, ox: Double, oy: Double,
    ): Controls {
        val onGround = my < 0.08 || mx < -0.95 || mx > 0.95 || my > 0.95
        val dMe = hypot(bx - mx, by - my)
        val dOpp = if (s.opp.found) hypot(bx - ox, by - oy) else 9.0
        val goalSide = mx < bx - p.goalSideMargin
        val danger = bx < -0.4 && bvx < -0.25

        // 1) wrong side of the ball -> get back
        if (!goalSide && !(danger && dMe < 0.15)) {
            mode = "retreat"
            val tx = minOf(p.retreatX, bx - 0.25)
            return driveTo(tx, 0.0, mx, my, onGround, abs(tx - mx) > p.boostDist)
        }
        // 2) opponent will win the race -> shadow
        if (dOpp + p.challengeDist * 0.25 < dMe && dOpp < 0.25 && !danger) {
            mode = "shadow"
            return driveTo(maxOf(-0.95, bx - p.shadowDist), 0.0, mx, my, onGround, false)
        }
        // 3) attack / clear
        mode = if (bx > -0.3) "attack" else "clear"
        var px = 0.0; var py = 0.0; var tt = 0.6; var found = false
        for (i in 1..30) {
            val ti = i * 0.05
            val (qx, qy) = predict(bx, by, bvx, bvy, ti)
            if (hypot(qx - mx, qy - my) <= BOOST_SPEED * ti) { px = qx; py = qy; tt = ti; found = true; break }
        }
        if (!found) { val q = predict(bx, by, bvx, bvy, 0.6); px = q.first; py = q.second }

        // contact point: behind the ball, on the line from their goal through the ball
        val gy = cfg.goalHeight[s.mapName]!! * 0.5
        val (ax, ay, _) = norm(1.0 - px, gy - py)
        val cx = px - ax * 0.06; val cy = py - ay * 0.06

        if (py > p.aerialHeight) {
            val (dx, dy, _) = norm(cx - mx, cy - my)
            if (onGround && tt < 1.2 && canJump(t)) { mode = "aerial"; return jumpAerial(t, dx, dy) }
            if (!onGround) { mode = "air"; return ctl(dx, dy, b = true) }
        }
        if (dMe < p.flipDist && by < 0.25 && onGround && canJump(t)) {
            mode = "flip"
            val (_, dy, _) = norm(cx - mx, cy - my)
            return flip(t, if (bx >= mx) 1.0 else -1.0, (dy * 0.5).coerceIn(-0.3, 0.6))
        }
        return driveTo(cx, cy, mx, my, onGround, abs(cx - mx) > p.boostDist)
    }

    private fun driveTo(tx: Double, ty: Double, mx: Double, my: Double, onGround: Boolean, boost: Boolean): Controls {
        val dx = tx - mx
        if (abs(dx) < 0.03) return Controls()
        if (onGround) return ctl(if (dx > 0) 1.0 else -1.0, 0.0, b = boost)
        val (ux, uy, d) = norm(dx, ty - my)
        return ctl(ux, uy, b = boost && d > 0.3)
    }
}
