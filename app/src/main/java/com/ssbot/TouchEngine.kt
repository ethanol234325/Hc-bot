package com.ssbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import kotlin.math.hypot

/**
 * Holds up to three "fingers" (stick, jump, boost) on the screen at once using
 * accessibility gestures. Each finger is a stroke that is continued every SEG ms,
 * so the stick can stay held while jump/boost are pressed and released.
 */
class TouchEngine(private val svc: AccessibilityService) {

    companion object { const val SEG = 30L }

    @Volatile var target = Controls()
    @Volatile var override: Controls? = null   // used by the input test

    private class Finger {
        var stroke: GestureDescription.StrokeDescription? = null
        var ex = 0f; var ey = 0f
        var wiggle = 1f
    }

    private val fingers = Array(3) { Finger() }
    private val handler = Handler(Looper.getMainLooper())
    private var started = false

    private val callback = object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) { step() }
        override fun onCancelled(gestureDescription: GestureDescription?) {
            for (f in fingers) f.stroke = null
            handler.postDelayed({ step() }, 20)
        }
    }

    fun start() {
        if (started) return
        started = true
        step()
    }

    fun stopLoop() {
        started = false
        handler.removeCallbacksAndMessages(null)
    }

    /** Where finger i should be right now, in screen pixels, or null = lifted. */
    private fun desired(i: Int, fresh: Boolean): FloatArray? {
        val c = override ?: (if (BotHub.playing) target else null) ?: return null
        if (c.release) return null
        val cfg = BotHub.cfg
        val (sw, sh) = BotHub.service?.screenSize() ?: return null
        return when (i) {
            0 -> {
                // The stick finger NEVER lifts while the bot is active: lifting and touching again quickly is a
                // double-tap, which Sideswipe treats as an air roll. Neutral = resting in the middle.
                val cx = cfg.stick.x * sw; val cy = cfg.stick.y * sh
                if (fresh) floatArrayOf(cx, cy)
                else {
                    val r = cfg.stickRadius * sw
                    floatArrayOf(cx + c.stickX * r, cy - c.stickY * r)
                }
            }
            1 -> if (c.jump) floatArrayOf(cfg.jump.x * sw, cfg.jump.y * sh) else null
            else -> if (c.boost) floatArrayOf(cfg.boost.x * sw, cfg.boost.y * sh) else null
        }
    }

    private fun step() {
        if (!started) return
        val b = GestureDescription.Builder()
        var n = 0
        for (i in fingers.indices) {
            val f = fingers[i]
            val prev = f.stroke
            val d = desired(i, prev == null)
            if (prev != null) {
                if (d != null) {
                    var tx = d[0]; var ty = d[1]
                    if (hypot(tx - f.ex, ty - f.ey) < 1f) { tx = f.ex + f.wiggle; ty = f.ey; f.wiggle = -f.wiggle }
                    val path = Path().apply { moveTo(f.ex, f.ey); lineTo(tx, ty) }
                    val s = prev.continueStroke(path, 0, SEG, true)
                    f.stroke = s; f.ex = tx; f.ey = ty
                    b.addStroke(s); n++
                } else {
                    val path = Path().apply { moveTo(f.ex, f.ey); lineTo(f.ex + 1f, f.ey) }
                    b.addStroke(prev.continueStroke(path, 0, 10, false)); n++
                    f.stroke = null
                }
            } else if (d != null) {
                val path = Path().apply { moveTo(d[0], d[1]); lineTo(d[0] + 1f, d[1]) }
                val s = GestureDescription.StrokeDescription(path, 0, SEG, true)
                f.stroke = s; f.ex = d[0] + 1f; f.ey = d[1]
                b.addStroke(s); n++
            }
        }
        if (n == 0) { handler.postDelayed({ step() }, SEG); return }
        val ok = try { svc.dispatchGesture(b.build(), callback, handler) } catch (e: Exception) { false }
        if (!ok) {
            for (f in fingers) f.stroke = null
            handler.postDelayed({ step() }, 100)
        }
    }
}
