package com.hootywhooo86.bitweather.pixel

import com.hootywhooo86.bitweather.pixel.Px.hexes
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Detailed 32x32 weather icons: shaded colour ramps with hue-shifted shadows, rim light, selective
 * outlines and a 4-frame animation loop. Returns ARGB pixels (0 = transparent).
 */
object IconArt {
    const val SIZE = 32
    const val FRAMES = 4

    private val SUN = hexes(0xFFFFF8D2, 0xFFFFE470, 0xFFFFC23A, 0xFFFF9A22)
    private val SUN_LINE = 0xFFB4501A.toInt()
    private val RAY = hexes(0xFFFFE36A, 0xFFFFB52E, 0xFFFF8A1E)
    private val MOON = hexes(0xFFFFFFFF, 0xFFEDE7FF, 0xFFCBC0F4, 0xFF9E92D8)
    private val MOON_LINE = 0xFF483D86.toInt()
    private val CLOUD = hexes(0xFFFFFFFF, 0xFFF3F6FD, 0xFFDCE4F4, 0xFFBAC6E2, 0xFF94A3CA)
    private val CLOUD_DARK = hexes(0xFFC4CADC, 0xFFA2AAC2, 0xFF818AA8, 0xFF646D8E, 0xFF4C5474)
    private val DROP = hexes(0xFFE4F6FF, 0xFF8FD2FF, 0xFF4298EA)
    private val ICE = hexes(0xFFF2FFFF, 0xFFBDF2FF, 0xFF6CC8E8)
    private val FLAKE = hexes(0xFFFFFFFF, 0xFFE4F2FF, 0xFFA9CFF4)
    private val BOLT = hexes(0xFFFFFBC8, 0xFFFFE454, 0xFFFFAE12)
    private val BOLT_LINE = 0xFF6E3C00.toInt()
    private val FOG = hexes(0xFFE6E9F3, 0xFFC4C9DB, 0xFF989FB8)

    private val cache = HashMap<String, IntArray>()

    @Synchronized
    fun icon(kind: String, day: Boolean, frame: Int = 0): IntArray {
        val f = ((frame % FRAMES) + FRAMES) % FRAMES
        return cache.getOrPut("$kind$day$f") { draw(kind, day, f).px }
    }

    // ---------------------------------------------------------------- parts
    private fun disc(cx: Double, cy: Double, r: Double, x: Int, y: Int): Boolean {
        val dx = x + 0.5 - cx; val dy = y + 0.5 - cy
        return dx * dx + dy * dy <= r * r
    }

    private fun sun(R: Raster, cx: Double, cy: Double, r: Double, f: Int) {
        // rays: long on the axes, short on the diagonals; they pulse every other frame
        val m = R.mask { x, y ->
            val dx = x + 0.5 - cx; val dy = y + 0.5 - cy
            (0 until 8).any { k ->
                val a = k * PI / 4
                val ux = cos(a); val uy = sin(a)
                val along = dx * ux + dy * uy
                val perp = kotlin.math.abs(-dx * uy + dy * ux)
                val diag = k % 2 == 1
                val len = (if (diag) r * 0.42 else r * 0.62) + (if (f % 2 == 0) 1.2 else 0.0)
                val start = r + 1.8
                // tapered ray: wide at the base, narrow at the tip
                along in start..(start + len) && perp <= (if (diag) 1.0 else 1.5) * (1 - 0.55 * (along - start) / len)
            }
        }
        R.paint(m, { x, y ->
            val d = sqrt((x + 0.5 - cx).let { it * it } + (y + 0.5 - cy).let { it * it })
            Px.band(RAY, ((d - r - 1.6) / (r * 0.7)).toFloat())
        })
        val body = R.mask { x, y -> disc(cx, cy, r, x, y) }
        val lx = cx - r * 0.4; val ly = cy - r * 0.4
        R.paint(body, { x, y ->
            val d = sqrt((x + 0.5 - lx).let { it * it } + (y + 0.5 - ly).let { it * it }) / (r * 1.75)
            Px.ramp(SUN, d.toFloat(), x, y, 0.3f)
        }) { _, _, _, _ -> SUN_LINE }
        // specular glint
        R[(cx - r * 0.45).toInt(), (cy - r * 0.5).toInt()] = 0xFFFFFFFF.toInt()
    }

    private fun moon(R: Raster, cx: Double, cy: Double, r: Double) {
        val m = R.mask { x, y -> disc(cx, cy, r, x, y) && !disc(cx + r * 0.62, cy - r * 0.38, r * 0.86, x, y) }
        val lx = cx - r * 0.55; val ly = cy - r * 0.1
        R.paint(m, { x, y ->
            val d = sqrt((x + 0.5 - lx).let { it * it } + (y + 0.5 - ly).let { it * it }) / (r * 1.6)
            Px.ramp(MOON, d.toFloat(), x, y, 0.3f)
        }) { _, _, _, _ -> MOON_LINE }
        // craters
        for ((dx, dy) in listOf(-0.45 to 0.1, -0.2 to 0.55, -0.6 to -0.35)) {
            val x = (cx + dx * r).toInt(); val y = (cy + dy * r).toInt()
            if (m.getOrElse(y * R.w + x) { false }) { R[x, y] = MOON[2]; R[x + 1, y] = MOON[3] }
        }
    }

    private fun stars(R: Raster, f: Int) {
        val spots = listOf(listOf(26 to 5, 5 to 27), listOf(28 to 11, 4 to 6), listOf(26 to 5, 7 to 25), listOf(23 to 3, 28 to 15))[f]
        for ((x, y) in spots) {
            R[x, y] = 0xFFFFFFFF.toInt()
            for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) if (R[x + dx, y + dy] == 0) R[x + dx, y + dy] = 0xFFB9C4FF.toInt()
        }
    }

    private val LUMPS = listOf(Puff(6.5, 18.0, 5.2), Puff(12.0, 11.5, 6.6), Puff(18.6, 8.8, 7.4), Puff(24.2, 14.6, 6.4), Puff(13.5, 18.0, 6.5), Puff(20.5, 18.0, 6.5), Puff(27.0, 18.6, 4.6))

    /** A cumulus of lit, overlapping lumps about 31 x 21 pixels at scale 1, with its top-left at (ox, oy). */
    private fun cloud(R: Raster, ox: Int, oy: Int, s: Double, dark: Boolean) {
        val w = (32 * s).toInt() + 1; val h = (22 * s).toInt() + 1
        val px = Puffs.paint(w, h, LUMPS.map { Puff(it.x * s, it.y * s, it.r * s) }, 21.5 * s, if (dark) CLOUD_DARK else CLOUD, ox = ox, oy = oy)
        val m = R.mask { x, y -> x - ox in 0 until w && y - oy in 0 until h && px[(y - oy) * w + x - ox] != 0 }
        R.paint(m, { x, y -> px[(y - oy) * w + x - ox] }) { c, side, _, _ -> Px.shadow(c, if (side == 0) 0.6f else 0.46f) }
    }

    /** Falling drops; each has a light head and a darker tail so it reads on any background. */
    private fun drops(R: Raster, list: List<Pair<Int, Int>>, f: Int, len: Int, ramp: IntArray) {
        val top = 22; val span = R.h - top
        for ((x, y0) in list) {
            val y = top + (y0 - top + f * 3) % span
            for (k in 0 until len) {
                val py = y + k; val px = x - k / 2
                if (py >= R.h) break
                R[px, py] = ramp[(ramp.size - 1 - k * (ramp.size - 1) / (len - 1).coerceAtLeast(1))]
                if (k == len - 1 && len > 3) R[px + 1, py] = ramp[1]
            }
        }
    }

    private fun flakes(R: Raster, list: List<Pair<Int, Int>>, f: Int) {
        val top = 22; val span = R.h - top
        list.forEachIndexed { i, (x0, y0) ->
            val y = top + (y0 - top + f) % span; val x = x0 + if ((f + i) % 4 < 2) 0 else 1
            if (i % 2 == 0) {
                for ((dx, dy) in listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1)) R[x + dx, y + dy] = FLAKE[2]
                for ((dx, dy) in listOf(-2 to 0, 2 to 0, 0 to -2, 0 to 2, -1 to 0, 1 to 0, 0 to -1, 0 to 1)) R[x + dx, y + dy] = FLAKE[1]
                R[x, y] = FLAKE[0]
            } else { R[x, y] = FLAKE[0]; R[x + 1, y] = FLAKE[1]; R[x, y + 1] = FLAKE[1]; R[x + 1, y + 1] = FLAKE[2] }
        }
    }

    private fun bolt(R: Raster) {
        val path = listOf(18.0 to 17.5, 13.5 to 23.5, 18.0 to 23.5, 13.0 to 30.8)
        val m = R.mask { x, y ->
            path.zipWithNext().any { (a, b) ->
                val (x1, y1) = a; val (x2, y2) = b
                val px = x + 0.5; val py = y + 0.5
                val dx = x2 - x1; val dy = y2 - y1
                val t = (((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                val qx = x1 + t * dx - px; val qy = y1 + t * dy - py
                qx * qx + qy * qy <= 1.3
            }
        }
        R.paint(m, { x, y -> Px.band(BOLT, ((x - 12) / 7f) * 0.7f + ((y - 18) / 13f) * 0.3f) }) { _, _, _, _ -> BOLT_LINE }
    }

    private fun fog(R: Raster, f: Int) {
        for ((row, x0, len) in listOf(Triple(20, 4, 24), Triple(24, 1, 23), Triple(28, 7, 22))) {
            val shift = listOf(0, 1, 2, 1)[(f + row / 4) % 4]
            for (k in 0 until len) {
                val x = x0 + k + shift
                if (k in 1 until len - 1) R[x, row] = FOG[0]
                R[x, row + 1] = FOG[1]
                if (k in 1 until len - 1) R[x, row + 2] = FOG[2]
            }
        }
    }

    private fun draw(kind: String, day: Boolean, f: Int): Raster {
        val R = Raster(SIZE, SIZE)
        val bob = listOf(0, 0, 1, 1)[f]
        fun sky(cx: Double, cy: Double, r: Double) { if (day) sun(R, cx, cy, r, f) else { stars(R, f); moon(R, cx, cy, r + 0.6) } }
        val rain = listOf(7 to 23, 12 to 27, 17 to 22, 22 to 26, 27 to 23)
        val drizzle = listOf(8 to 23, 14 to 27, 20 to 24, 26 to 28)
        val snow = listOf(8 to 24, 14 to 28, 20 to 24, 26 to 28)
        when (kind) {
            "mostly" -> { sky(14.5, 13.5, 7.4); cloud(R, 11 + bob, 17, 0.6, false) }
            "partly" -> { sky(11.5, 11.0, 6.6); cloud(R, 5 + bob, 10, 0.8, false) }
            "cloudy" -> { cloud(R, 10 - bob, 2, 0.66, true); cloud(R, 1 + bob, 8, 0.88, false) }
            "fog" -> { cloud(R, 4, 1, 0.76, false); fog(R, f) }
            "drizzle" -> { drops(R, drizzle, f, 3, DROP); cloud(R, 1, 1, 0.94, false) }
            "rain" -> { drops(R, rain, f, 5, DROP); cloud(R, 1, 1, 0.94, true) }
            "freezing" -> { drops(R, listOf(8 to 23, 20 to 25), f, 4, ICE); flakes(R, listOf(14 to 27, 3 to 23, 26 to 26), f); cloud(R, 1, 1, 0.94, true) }
            "showers" -> { sky(9.5, 9.0, 5.4); drops(R, rain.drop(1), f, 5, DROP); cloud(R, 5, 4, 0.82, false) }
            "snow" -> { flakes(R, snow, f); cloud(R, 1, 1, 0.94, false) }
            "thunder" -> { drops(R, listOf(6 to 23, 25 to 25, 21 to 29), f, 4, DROP); cloud(R, 1, 1, 0.94, true); if (f != 2) bolt(R) }
            else -> sky(16.0, 16.0, 8.4)
        }
        return R
    }

    /** Moon phase picture (phase 0 new, 0.5 full) for the moon card. */
    @Synchronized
    fun moonPhase(phase: Double): IntArray = cache.getOrPut("phase" + (phase * 64).toInt()) {
        val R = Raster(SIZE, SIZE)
        val cx = 16.0; val cy = 16.0; val r = 12.5
        val k = cos(phase * 2 * PI)
        val m = R.mask { x, y -> disc(cx, cy, r, x, y) }
        R.paint(m, { x, y ->
            val nx = (x + 0.5 - cx) / r; val ny = (y + 0.5 - cy) / r
            val edge = sqrt((1 - ny * ny).coerceAtLeast(0.0))              // the shadow line curves with the ball
            val lit = if (phase < 0.5) nx > k * edge else nx < -k * edge
            fun near(a: Double, b: Double, q: Double) = (nx - a) * (nx - a) + (ny - b) * (ny - b) < q * q
            val sea = near(-0.32, -0.3, 0.34) || near(0.3, -0.12, 0.26) || near(-0.1, 0.42, 0.24) || near(0.42, 0.46, 0.12)
            if (!lit) return@paint if (sea) 0xFF262844.toInt() else 0xFF30335A.toInt()
            val d = sqrt((nx + 0.3) * (nx + 0.3) + (ny + 0.35) * (ny + 0.35)) / 1.7
            if (sea) MOON[if (d < 0.35) 1 else 2].let { Px.mix(it, 0xFF9A90C8.toInt(), 0.35f) } else Px.ramp(MOON, d.toFloat() * 0.85f, x, y, 0.3f)
        }) { _, _, _, _ -> MOON_LINE }
        R.px
    }
}
