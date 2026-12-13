package com.hcchess

import android.content.Context
import android.util.Base64
import com.hcchess.core.ChessBot

/** Shared state between the capture service, the accessibility service and the setup screen. */
object Hub {
    val bot = ChessBot()
    @Volatile var captureActive = false
    @Volatile var service: BotAccessibilityService? = null
    @Volatile var dragMode = false            // false = tap from, tap to; true = drag the piece
    @Volatile var snapshotAt = 0L             // >0: save what the bot sees on the first frame after this time
    @Volatile var calibrateAt = 0L            // >0: calibrate on the first frame after this time
    @Volatile var calibrateResult: ((Boolean, String) -> Unit)? = null
    @Volatile var rectSet = false

    private const val P = "hcchess"

    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
        bot.level = sp.getInt("level", 2)
        bot.style = sp.getInt("style", 1)
        dragMode = sp.getBoolean("drag", false)
        if (sp.contains("rl")) {
            bot.reader.setRect(
                sp.getFloat("rl", 0f).toDouble(), sp.getFloat("rt", 0f).toDouble(),
                sp.getFloat("rr", 1f).toDouble(), sp.getFloat("rb", 1f).toDouble(),
            )
            rectSet = true
        }
        if (!bot.reader.calibrated) {
            sp.getString("pieces", null)?.let { s ->
                runCatching { if (bot.reader.load(Base64.decode(s, Base64.NO_WRAP))) bot.newGame() }
            }
        }
    }

    fun save(ctx: Context) {
        val r = bot.reader
        val e = ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit()
        e.putInt("level", bot.level).putInt("style", bot.style).putBoolean("drag", dragMode)
        if (rectSet) {
            e.putFloat("rl", r.left.toFloat()).putFloat("rt", r.top.toFloat())
                .putFloat("rr", r.right.toFloat()).putFloat("rb", r.bottom.toFloat())
        }
        if (r.calibrated) e.putString("pieces", Base64.encodeToString(r.save(), Base64.NO_WRAP))
        e.apply()
    }
}
