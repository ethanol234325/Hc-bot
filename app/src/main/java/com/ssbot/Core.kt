package com.ssbot

// Pure Kotlin, no Android imports: shared data types and settings.
// Positions are normalised 0..1 of the (landscape) screen: x right, y down.

data class Pt(var x: Float, var y: Float)

class Obj {
    var found = false
    var x = 0.0; var y = 0.0        // normalised screen position
    var vx = 0.0; var vy = 0.0      // normalised units per second
    var score = 0.0

    fun copy(): Obj = Obj().also {
        it.found = found; it.x = x; it.y = y; it.vx = vx; it.vy = vy; it.score = score
    }
}

class GameState(
    val t: Double,
    val mapName: String,
    val ball: Obj,
    val me: Obj,
    val opp: Obj,
    val myTeam: String?,      // "blue" | "orange" | null while unknown
    val aspect: Double,       // screen width / height
    val floorY: Double,       // screen y of a grounded car's centre (estimated)
)

data class Controls(
    val stickX: Float = 0f,   // +1 right
    val stickY: Float = 0f,   // +1 up
    val jump: Boolean = false,
    val boost: Boolean = false,
    val release: Boolean = false,   // lift every finger (gives the game a fresh touch afterwards)
)

class BotConfig {
    var team = "auto"            // auto | blue | orange  (colour of the bot's car)
    var mapMode = "short"        // short | large
    var aggro = 0                // -1 calm, 0 normal, +1 aggressive

    // Defaults measured from a real Sideswipe recording on the user's phone.
    var stick = Pt(0.16f, 0.74f)
    var stickRadius = 0.06f      // fraction of screen width
    var jump = Pt(0.786f, 0.832f)
    var boost = Pt(0.912f, 0.832f)

    // floating panel position, set at runtime (ignored by vision)
    @Volatile var panelMask: FloatArray? = null
}
