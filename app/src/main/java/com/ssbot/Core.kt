package com.ssbot

// Pure Kotlin, no Android imports: shared data types and settings.
// Screen positions are normalised 0..1 of the (landscape) screen, x right, y down.

data class Pt(var x: Float, var y: Float)

class Obj {
    var found = false
    var x = 0.0; var y = 0.0      // field coords: x -1 (left wall)..1 (right wall), y 0 (floor)..1 (ceiling)
    var vx = 0.0; var vy = 0.0    // field units per second
    var sx = 0.0; var sy = 0.0    // normalised screen position (for drawing)
    var r = 0.0                   // radius, normalised to screen width

    fun copy(): Obj = Obj().also {
        it.found = found; it.x = x; it.y = y; it.vx = vx; it.vy = vy
        it.sx = sx; it.sy = sy; it.r = r
    }
}

class GameState(val t: Double, val mapName: String, val ball: Obj, val me: Obj, val opp: Obj)

data class Controls(
    val stickX: Float = 0f,   // +1 right
    val stickY: Float = 0f,   // +1 up
    val jump: Boolean = false,
    val boost: Boolean = false,
)

class BotConfig {
    var team = "blue"            // colour of the bot's car
    var mapMode = "auto"         // auto | short | large
    var defendSide = "auto"      // auto | left | right
    var aggro = 0                // -1 calm, 0 normal, +1 aggressive

    var stick = Pt(0.13f, 0.72f)
    var stickRadius = 0.07f      // fraction of screen width
    var jump = Pt(0.90f, 0.72f)
    var boost = Pt(0.78f, 0.82f)

    // playable area [x0, y0, x1, y1] per map
    val field = mutableMapOf(
        "short" to floatArrayOf(0.08f, 0.14f, 0.92f, 0.90f),
        "large" to floatArrayOf(0.04f, 0.12f, 0.96f, 0.92f),
    )
    // how big the ball looks on each map (radius / screen width) - used to tell the maps apart
    val ballRadius = mutableMapOf("short" to 0.035f, "large" to 0.024f)
    val goalHeight = mutableMapOf("short" to 0.30f, "large" to 0.25f)

    // ignored everywhere (scoreboard)
    var hudMask = mutableListOf(floatArrayOf(0.30f, 0.0f, 0.70f, 0.10f))
    // floating panel position, set at runtime
    @Volatile var panelMask: FloatArray? = null

    // ignored only when looking for the ball: the white on-screen buttons
    fun ballOnlyMasks(): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        val rs = stickRadius + 0.05f
        out.add(floatArrayOf(stick.x - rs, stick.y - rs * 2.2f, stick.x + rs, stick.y + rs * 2.2f))
        for (b in listOf(jump, boost)) {
            val r = 0.05f
            out.add(floatArrayOf(b.x - r, b.y - r * 2.2f, b.x + r, b.y + r * 2.2f))
        }
        return out
    }
}

/** HSV ranges, OpenCV scale: h 0..180, s/v 0..255. */
object Colors {
    // ball: bright and unsaturated (white/silver)
    const val BALL_S_MAX = 60; const val BALL_V_MIN = 200
    // blue car
    const val BLUE_H_MIN = 95; const val BLUE_H_MAX = 130; const val BLUE_S_MIN = 120; const val BLUE_V_MIN = 90
    // orange car
    const val ORANGE_H_MIN = 5; const val ORANGE_H_MAX = 25; const val ORANGE_S_MIN = 140; const val ORANGE_V_MIN = 140
}
