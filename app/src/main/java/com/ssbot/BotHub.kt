package com.ssbot

import android.content.Context

/** Shared state between the capture service, the accessibility service and the UI. */
object BotHub {
    @Volatile var cfg = BotConfig()
    @Volatile var lastState: GameState? = null
    @Volatile var mode = "idle"
    @Volatile var fps = 0f
    @Volatile var playing = false          // bot is pressing buttons
    @Volatile var captureActive = false
    @Volatile var resetBrain = false
    @Volatile var service: BotAccessibilityService? = null

    private const val P = "ssbot"

    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
        val c = cfg   // update in place so Vision/Brain keep seeing the same object
        c.team = sp.getString("team", c.team)!!
        c.mapMode = sp.getString("mapMode", c.mapMode)!!
        c.aggro = sp.getInt("aggro", c.aggro)
        fun pt(k: String, d: Pt) = Pt(sp.getFloat("${k}x", d.x), sp.getFloat("${k}y", d.y))
        c.stick = pt("stick", c.stick); c.jump = pt("jump", c.jump); c.boost = pt("boost", c.boost)
        c.stickRadius = sp.getFloat("stickR", c.stickRadius)
        for (m in listOf("short", "large")) {
            val f = c.field[m]!!
            for (i in 0..3) f[i] = sp.getFloat("field_${m}_$i", f[i])
            c.ballRadius[m] = sp.getFloat("ballR_$m", c.ballRadius[m]!!)
        }
    }

    fun save(ctx: Context) {
        val c = cfg
        val e = ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
        e.putString("team", c.team).putString("mapMode", c.mapMode).putInt("aggro", c.aggro)
        for ((k, p) in listOf("stick" to c.stick, "jump" to c.jump, "boost" to c.boost)) {
            e.putFloat("${k}x", p.x).putFloat("${k}y", p.y)
        }
        e.putFloat("stickR", c.stickRadius)
        for (m in listOf("short", "large")) {
            val f = c.field[m]!!
            for (i in 0..3) e.putFloat("field_${m}_$i", f[i])
            e.putFloat("ballR_$m", c.ballRadius[m]!!)
        }
        e.apply()
    }
}
