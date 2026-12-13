package com.ssbot

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign

/**
 * Hard-coded 1v1 logic in SCREEN space (the camera moves, so there are no fixed field coordinates).
 * Units: screen heights. X = x * aspect, Y = y (down). We attack toward direction `a` (+1 = right).
 * Blue defends the left goal, orange the right (as in the recording).
 */
class Brain(private val cfg: BotConfig) {

    data class Profile(
        val kickoffFlip: Double,   // flip into the ball at kickoff inside this distance
        val flipDist: Double,      // flip into a low ball inside this distance
        val aerialHeight: Double,  // ball this far above the floor = aerial
        val aerialReach: Double,   // only go for aerials this close horizontally
        val boostDist: Double,     // boost when the target is further than this
        val shadowDist: Double,    // gap to keep when shadowing
        val challengeMargin: Double,
        val goalSide: Double,      // how far behind the ball we must be before attacking
    ) {
        fun withAggro(a: Int) = if (a == 0) this else copy(
            flipDist = flipDist * (1 + 0.15 * a),
            aerialHeight = aerialHeight - 0.04 * a,
            aerialReach = aerialReach * (1 + 0.2 * a),
            shadowDist = shadowDist * (1 - 0.25 * a),
            challengeMargin = challengeMargin * (1 - 0.5 * a),
            goalSide = goalSide * (1 - 0.4 * a),
        )
    }

    companion object {
        /** Measured on the user's phone: the bot sees the game ~0.2 s late. Everything is projected forward by this. */
        const val LATENCY = 0.20
        val PROFILES = mapOf(
            "short" to Profile(0.20, 0.16, 0.20, 0.35, 0.35, 0.35, 0.05, 0.03),
            "large" to Profile(0.18, 0.14, 0.24, 0.30, 0.30, 0.45, 0.10, 0.06),
        )
    }

    private class Step(val until: Double, val c: Controls)

    var mode = "idle"; private set
    private var macro = ArrayList<Step>()
    private var lastJump = -9.0
    private var stillSince: Double? = null
    private var guessedA: Double? = null
    private var aerialUntil = -9.0
    private var lastTick = 0.0
    private var searchSince: Double? = null
    private var retouchedThisKickoff = false

    private var frameDt = 0.07       // smoothed time between frames (reaction delay estimate)

    private fun canJump(t: Double) = t - lastJump > 0.9

    private fun ctl(x: Double, y: Double, j: Boolean = false, b: Boolean = false) =
        Controls(x.coerceIn(-1.0, 1.0).toFloat(), y.coerceIn(-1.0, 1.0).toFloat(), j, b)

    private fun flip(t: Double, dir: Double, up: Double): Controls {
        lastJump = t
        macro = arrayListOf(
            Step(t + 0.07, ctl(dir, 0.0, true)),
            Step(t + 0.12, ctl(dir, 0.0)),
            Step(t + 0.20, ctl(dir, up, true)),
            Step(t + 0.60, ctl(dir, up)),
        )
        return macro[0].c
    }

    private fun aerial(t: Double, dx: Double, dy: Double, dist: Double): Controls {
        lastJump = t
        aerialUntil = t + (0.35 + dist * 1.5).coerceAtMost(0.9)   // boost toward the ball for a limited time only
        macro = arrayListOf(
            Step(t + 0.15, ctl(dx * 0.5, 1.0, true)),
            Step(t + 0.20, ctl(dx, dy, false, true)),
        )
        return macro[0].c
    }

    /** Let go of everything briefly, then the game sees a fresh touch. Slow enough not to be a double-tap. */
    private fun retouch(t: Double): Controls {
        macro = arrayListOf(Step(t + 0.30, Controls(release = true)))
        return macro[0].c
    }

    /** Plain jump (held = higher), stick toward the ball. */
    private fun jumpShot(t: Double, dir: Double): Controls {
        lastJump = t
        macro = arrayListOf(
            Step(t + 0.20, ctl(dir, 0.3, true)),
            Step(t + 0.45, ctl(dir, 0.0)),
        )
        return macro[0].c
    }

    fun tick(s: GameState): Controls {
        val t = s.t
        if (lastTick > 0 && t > lastTick) frameDt = 0.9 * frameDt + 0.1 * (t - lastTick).coerceIn(0.01, 0.3)
        lastTick = t
        while (macro.isNotEmpty() && t >= macro[0].until) macro.removeAt(0)
        if (macro.isNotEmpty()) return macro[0].c

        if (!s.me.found || !s.ball.found) {
            mode = "search"; stillSince = null
            if (searchSince == null) searchSince = t
            return Controls()
        }
        // back after a long break (goal replay, menus): give the game a fresh touch
        val longBreak = searchSince != null && t - searchSince!! > 1.5
        searchSince = null
        if (longBreak) { retouchedThisKickoff = false; mode = "retouch"; return retouch(t) }

        val asp = s.aspect
        val L = LATENCY
        val bvx = s.ball.vx * asp; val bvy = s.ball.vy
        // project ball and car forward by the measured delay (ball can't go below the floor)
        val bx = s.ball.x * asp + bvx * L; val by = (s.ball.y + bvy * L).coerceAtMost(s.floorY + 0.02)
        val mx = s.me.x * asp + s.me.vx * asp * L; val my = (s.me.y + s.me.vy * L).coerceAtMost(s.floorY + 0.02)
        val p = (PROFILES[s.mapName] ?: PROFILES["short"]!!).withAggro(cfg.aggro)

        // attack direction: learned at each kickoff from which side we spawn on (we attack toward the ball);
        // team colour is only a fallback before the first kickoff.
        // In both recordings your own goal was on the RIGHT whatever your colour, so default to attacking left.
        val a = guessedA ?: -1.0

        val floor = s.floorY
        val ballH = floor - by              // ball height above a grounded car's centre
        val meAir = floor - my > 0.08
        val dist = hypot(bx - mx, by - my)
        val ballSpeed = hypot(bvx, bvy)

        // ---- kickoff: ball parked, we're some way off ----
        if (ballSpeed < 0.05 && ballH < 0.1 && dist > 0.25) {
            if (stillSince == null) stillSince = t
        } else if (ballSpeed > 0.15) stillSince = null
        val kickoff = stillSince != null && t - stillSince!! > 0.2
        if (kickoff && abs(bx - mx) > 0.2) guessedA = if (mx < bx) 1.0 else -1.0
        if (kickoff && !retouchedThisKickoff) { retouchedThisKickoff = true; mode = "retouch"; return retouch(t) }
        if (!kickoff && ballSpeed > 0.15) retouchedThisKickoff = false
        if (kickoff) {
            mode = "kickoff"
            val dir = sign(bx - mx)
            val distX = abs(bx - mx)
            // Closing speed between us and the ball (camera panning cancels out).
            val closing = -(bvx - s.me.vx * asp) * dir
            val ttc = (distX - 0.06) / max(closing, 0.25)
            // Human kickoffs in the recording: flip ~0.13-0.26 s before contact, at ~0.09 screen heights.
            // Start our flip a reaction-delay earlier so it lands at the same moment.
            val latency = 0.05 + frameDt   // (positions are already projected forward by LATENCY)
            if (canJump(t) && distX < 0.3 && (ttc < 0.16 + latency || distX < 0.08)) {
                stillSince = null
                return flip(t, dir, 0.0)
            }
            return ctl(dir, 0.0, b = true)
        }

        // ---- predict where the ball will be when we get there ----
        val tArrive = (dist / 1.2).coerceIn(0.0, 0.6)
        val px = bx + bvx * tArrive
        val py = (by + bvy * tArrive).coerceAtMost(floor + 0.02)
        val ahead = (px - mx) * a            // + means ball is on the attacking side of us

        // ---- 1) wrong side of the ball -> get back goal-side ----
        if (ahead < -p.goalSide && dist > 0.12) {
            mode = "retreat"
            if (meAir) return ctl(-a, 0.0)
            return ctl(-a, 0.0, b = ahead < -0.35)
        }

        // ---- 2) opponent will win the race -> shadow ----
        if (s.opp.found) {
            val ox = s.opp.x * asp + s.opp.vx * asp * L; val oy = s.opp.y
            val dOpp = hypot(bx - ox, by - oy)
            val oppGoalSide = (ox - bx) * a > 0
            if (oppGoalSide && dOpp + p.challengeMargin < dist && dOpp < 0.2 && dist > 0.25) {
                mode = "shadow"
                val tx = bx - a * p.shadowDist
                val dx = tx - mx
                return if (abs(dx) < 0.03) Controls() else ctl(sign(dx), 0.0)
            }
        }

        // ---- 3) attack / clear ----
        val cx = px - a * 0.05          // hit it from behind, toward their goal
        val cy = py
        val tdx = cx - mx
        val tdy = my - cy               // + = target is above us
        val targetH = floor - cy
        val n = hypot(tdx, tdy).coerceAtLeast(1e-6)

        if (meAir) {
            if (t < aerialUntil) {      // committed aerial: point at the ball and boost
                mode = "aerial"
                return ctl(tdx / n, tdy / n, b = true)
            }
            // otherwise: don't spin, just face the way we want to go and land
            mode = "landing"
            return ctl(if (abs(tdx) < 0.03) a else sign(tdx), 0.0)
        }
        // high ball within reach -> aerial
        if (targetH > p.aerialHeight && targetH < 0.65 && abs(tdx) < p.aerialReach && canJump(t) && s.ball.vy > -0.6) {
            mode = "aerial"
            return aerial(t, tdx / n, tdy / n, n)
        }
        // medium ball right above/next to us -> jump into it
        if (targetH in 0.08..p.aerialHeight && abs(tdx) < 0.12 && canJump(t)) {
            mode = "jump"
            return jumpShot(t, if (abs(tdx) < 0.01) a else sign(tdx))
        }
        // low ball close -> flip into it
        if (dist < p.flipDist && ballH < 0.08 && canJump(t)) {
            mode = "flip"
            return flip(t, if (abs(tdx) < 0.01) a else sign(tdx), 0.15)
        }
        mode = if ((bx - mx) * a > 0) "attack" else "clear"
        val dir = if (abs(tdx) < 0.03) a else sign(tdx)
        return ctl(dir, 0.0, b = abs(tdx) > p.boostDist)
    }

    fun reset() { macro.clear(); stillSince = null; mode = "idle" }

    @Suppress("unused") private fun clampMax(v: Double, m: Double) = max(-m, minOf(m, v))
}
