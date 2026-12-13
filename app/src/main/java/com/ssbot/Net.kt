package com.ssbot

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Tiny CNN that finds the ball and cars. Pure Kotlin, no libraries.
 * Input: 224x104 image, channels B,G,R scaled 0..1.
 * Output 56x26 maps: 0 ball, 1 car (logits); 2,3 ball offset; 4,5 car offset.
 * Trained on a real Sideswipe recording (short stack).
 */
class Net(weights: InputStream) {
    companion object {
        const val IW = 224; const val IH = 104; const val STRIDE = 4
        const val OW = IW / STRIDE; const val OH = IH / STRIDE
    }

    private class Conv(val oc: Int, val ic: Int, val k: Int, val stride: Int, val pad: Int, val dil: Int) {
        lateinit var w: FloatArray; lateinit var b: FloatArray
    }

    private val layers = listOf(
        Conv(8, 3, 3, 2, 1, 1), Conv(16, 8, 3, 1, 1, 1), Conv(24, 16, 3, 2, 1, 1),
        Conv(24, 24, 3, 1, 1, 1), Conv(24, 24, 3, 1, 2, 2), Conv(6, 24, 1, 1, 0, 1),
    )
    private val pool = Executors.newFixedThreadPool(max(1, min(4, Runtime.getRuntime().availableProcessors())))
    private val threads = max(1, min(4, Runtime.getRuntime().availableProcessors()))

    init {
        val bytes = weights.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        for (l in layers) {
            l.w = FloatArray(l.oc * l.ic * l.k * l.k).also { bb.get(it) }
            l.b = FloatArray(l.oc).also { bb.get(it) }
        }
    }

    fun close() = pool.shutdown()

    private fun conv(x: FloatArray, h: Int, w: Int, l: Conv, relu: Boolean): Triple<FloatArray, Int, Int> {
        val oh = (h + 2 * l.pad - l.dil * (l.k - 1) - 1) / l.stride + 1
        val ow = (w + 2 * l.pad - l.dil * (l.k - 1) - 1) / l.stride + 1
        val out = FloatArray(l.oc * oh * ow)
        val per = (l.oc + threads - 1) / threads
        val jobs = (0 until threads).map { t ->
            Callable {
                val o0 = t * per; val o1 = min(l.oc, o0 + per)
                for (o in o0 until o1) {
                    val base = o * oh * ow
                    val bias = l.b[o]
                    for (i in 0 until oh * ow) out[base + i] = bias
                    for (c in 0 until l.ic) {
                        val xin = c * h * w
                        for (ky in 0 until l.k) for (kx in 0 until l.k) {
                            val wv = l.w[((o * l.ic + c) * l.k + ky) * l.k + kx]
                            if (wv == 0f) continue
                            val dy = ky * l.dil - l.pad; val dx = kx * l.dil - l.pad
                            val st = l.stride
                            // valid output columns: 0 <= xx*st + dx < w
                            val xa = if (dx >= 0) 0 else (-dx + st - 1) / st
                            val xb = min(ow, (w - 1 - dx) / st + 1)
                            if (xa >= xb) continue
                            for (yy in 0 until oh) {
                                val iy = yy * st + dy
                                if (iy < 0 || iy >= h) continue
                                val orow = base + yy * ow
                                var ip = xin + iy * w + xa * st + dx
                                if (st == 1) {
                                    for (xx in xa until xb) { out[orow + xx] += wv * x[ip]; ip++ }
                                } else {
                                    for (xx in xa until xb) { out[orow + xx] += wv * x[ip]; ip += st }
                                }
                            }
                        }
                    }
                    if (relu) for (i in base until base + oh * ow) if (out[i] < 0f) out[i] = 0f
                }
            }
        }
        pool.invokeAll(jobs)
        return Triple(out, oh, ow)
    }

    /** input: CHW float array (3 x IH x IW), B,G,R order, 0..1. Returns 6 x OH x OW raw outputs. */
    fun forward(input: FloatArray): FloatArray {
        var x = input; var h = IH; var w = IW
        for ((i, l) in layers.withIndex()) {
            val r = conv(x, h, w, l, i < layers.size - 1)
            x = r.first; h = r.second; w = r.third
        }
        return x
    }

    /** Area-average resize of an RGB int buffer (0xRRGGBB) to the network input (B,G,R planes). */
    fun prepare(px: IntArray, sw: Int, sh: Int, out: FloatArray = FloatArray(3 * IH * IW)): FloatArray {
        if (sw == IW * 4 && sh == IH * 4) return prepare4(px, out)
        val sx = sw.toDouble() / IW; val sy = sh.toDouble() / IH
        val plane = IH * IW
        for (oy in 0 until IH) {
            val y0 = oy * sy; val y1 = y0 + sy
            for (ox in 0 until IW) {
                val x0 = ox * sx; val x1 = x0 + sx
                var r = 0.0; var g = 0.0; var b = 0.0; var wsum = 0.0
                var yy = y0.toInt()
                while (yy < y1 && yy < sh) {
                    val wy = min(yy + 1.0, y1) - max(yy.toDouble(), y0)
                    var xx = x0.toInt()
                    while (xx < x1 && xx < sw) {
                        val wx = min(xx + 1.0, x1) - max(xx.toDouble(), x0)
                        val wgt = wx * wy
                        val c = px[yy * sw + xx]
                        r += wgt * ((c shr 16) and 0xff); g += wgt * ((c shr 8) and 0xff); b += wgt * (c and 0xff)
                        wsum += wgt
                        xx++
                    }
                    yy++
                }
                val i = oy * IW + ox
                out[i] = (b / wsum / 255.0).toFloat()
                out[plane + i] = (g / wsum / 255.0).toFloat()
                out[2 * plane + i] = (r / wsum / 255.0).toFloat()
            }
        }
        return out
    }

    private fun prepare4(px: IntArray, out: FloatArray): FloatArray {
        val sw = IW * 4; val plane = IH * IW
        val k = 1f / (16f * 255f)
        for (oy in 0 until IH) {
            val r0 = oy * 4 * sw
            for (ox in 0 until IW) {
                var r = 0; var g = 0; var b = 0
                var p = r0 + ox * 4
                for (dy in 0 until 4) {
                    for (dx in 0 until 4) {
                        val c = px[p + dx]
                        r += (c shr 16) and 0xff; g += (c shr 8) and 0xff; b += c and 0xff
                    }
                    p += sw
                }
                val i = oy * IW + ox
                out[i] = b * k; out[plane + i] = g * k; out[2 * plane + i] = r * k
            }
        }
        return out
    }

    data class Peak(val x: Double, val y: Double, val score: Double)   // x,y normalised 0..1 of the screen

    /** Local maxima of channel c (0 ball, 1 car) above thr, best first, at most k. */
    fun peaks(o: FloatArray, c: Int, thr: Double, k: Int): List<Peak> {
        val plane = OH * OW
        fun sig(v: Float) = 1.0 / (1.0 + exp(-v.toDouble()))
        val res = ArrayList<Peak>()
        for (y in 0 until OH) for (x in 0 until OW) {
            val v = o[c * plane + y * OW + x]
            val s = sig(v)
            if (s <= thr) continue
            var isMax = true
            loop@ for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy; val xx = x + dx
                if ((dy == 0 && dx == 0) || yy < 0 || yy >= OH || xx < 0 || xx >= OW) continue
                if (o[c * plane + yy * OW + xx] > v) { isMax = false; break@loop }
            }
            if (!isMax) continue
            val ox = sig(o[(2 + 2 * c) * plane + y * OW + x]); val oy = sig(o[(3 + 2 * c) * plane + y * OW + x])
            res.add(Peak((x + ox) * STRIDE / IW, (y + oy) * STRIDE / IH, s))
        }
        res.sortByDescending { it.score }
        return if (res.size > k) res.subList(0, k) else res
    }
}
