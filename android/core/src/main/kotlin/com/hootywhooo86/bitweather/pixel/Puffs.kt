package com.hootywhooo86.bitweather.pixel

import kotlin.math.max
import kotlin.math.sqrt

/** One lump of a cloud: a ball at (x, y) with radius r, squashed vertically by [sy]. */
class Puff(val x: Double, val y: Double, val r: Double, val sy: Double = 1.0)

/**
 * Paints clouds as overlapping lit balls, the way pixel artists build cumulus: every lump catches light on
 * its sunny side and falls into shadow underneath, so the cloud reads as a solid shape instead of flat bands.
 */
object Puffs {
    /**
     * Returns a w x h ARGB sprite (0 = empty). [ramp] runs from brightest to darkest. [light] is the horizontal
     * light direction (-1 from the left, 1 from the right). Pixels below [bottom] are cut off for a flat base.
     */
    fun paint(w: Int, h: Int, puffs: List<Puff>, bottom: Double, ramp: IntArray, light: Double = -1.0, ox: Int = 0, oy: Int = 0): IntArray {
        val out = IntArray(w * h)
        val top = puffs.minOf { it.y - it.r * it.sy }
        val span = max(1.0, bottom - top)
        for (y in 0 until h) for (x in 0 until w) {
            val px = x + 0.5; val py = y + 0.5
            if (py > bottom) continue
            // the ball whose surface is nearest the viewer wins; its slope gives the shading
            var best = -1.0; var nx = 0.0; var ny = 0.0
            for (p in puffs) {
                val dx = (px - p.x) / p.r; val dy = (py - p.y) / (p.r * p.sy)
                val q = dx * dx + dy * dy
                if (q > 1.0) continue
                val z = sqrt(1.0 - q) * p.r
                if (z > best) { best = z; nx = dx; ny = dy }
            }
            if (best < 0) continue
            val facing = nx * light * 0.45 - ny * 0.8               // toward the sun and up = bright
            val depth = (py - top) / span                            // the base of the cloud is in shade
            val t = 0.5 - facing * 0.42 + (depth - 0.45) * 0.62
            out[y * w + x] = Px.ramp(ramp, t.coerceIn(0.0, 1.0).toFloat(), x + ox, y + oy, 0.34f)
        }
        return out
    }

    /** A cumulus cloud about [cw] wide and [ch] tall whose shape depends on [seed]. */
    fun cumulus(cw: Double, ch: Double, seed: Int): List<Puff> {
        val out = ArrayList<Puff>()
        val n = (cw / (ch * 0.42)).toInt().coerceIn(4, 11)
        for (i in 0 until n) {
            val u = (i + 0.5) / n
            // tallest a little off-centre, tapering to the ends
            val c = 0.42 + 0.2 * Px.rnd(seed, 31)
            val env = 1 - ((u - c) / (if (u < c) c else 1 - c)).let { it * it }
            val r = ch * (0.2 + 0.24 * env + 0.07 * Px.rnd(seed * 17 + i, 32))
            val x = 1 + r + u * (cw - 2 * r - 2)
            out += Puff(x, ch - r * 0.85, r)
            if (env > 0.35) {
                val r2 = r * (0.62 + 0.25 * Px.rnd(seed * 13 + i, 33))
                out += Puff(x + (Px.rnd(seed * 7 + i, 34) - 0.5) * r, max(r2 + 1, ch - r * 0.85 - (ch - r * 1.7) * env * 0.95), r2)
            }
        }
        return out
    }
}
