package com.hootywhooo86.bitweather.pixel

import com.hootywhooo86.bitweather.data.Derive
import com.hootywhooo86.bitweather.data.Landscape
import com.hootywhooo86.bitweather.data.WeatherBundle
import com.hootywhooo86.bitweather.data.Wmo
import com.hootywhooo86.bitweather.data.at
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The 128-pixel landscape behind the weather, chosen by where you are: a mountain lake with a campsite, a prairie
 * farm, a city skyline or a coast with a lighthouse. The sky follows the weather and time of day, the sun and moon sit on their real arc, and the seasons change the ground and trees.
 *
 * Everything that stands still is painted once per [Spec] and cached (see [Scene]); each animation frame only
 * moves clouds, water, smoke and falling weather on top.
 */
object SceneArt {
    data class Spec(
        val kind: String, val day: Boolean,
        /** Position along the sky, 0 rising .. 1 setting: the sun by day, the moon by night (-1 = moon not up). */
        val arc: Double,
        /** 0 = full day/night, 1 = the sun is on the horizon. */
        val twilight: Float,
        /** Snow on the ground and ice on the lake. */
        val cold: Boolean,
        val moonPhase: Double,
        /** Wind strength 0 calm .. 3 storm: slants rain, drives snow, bends smoke. */
        val wind: Int = 0,
        /** 0 winter, 1 spring, 2 summer, 3 autumn. */
        val season: Int = 2,
        /** At night: is it the evening half? (Puts the last light in the west and the first light in the east.) */
        val evening: Boolean = false,
        val land: Landscape = Landscape.DEFAULT,
    )

    fun specFor(b: WeatherBundle): Spec {
        val w = b.weather
        val c = w.current; val D = w.daily; val d = w.d0()
        val now = w.nowLocal()
        val rise = D.sunriseMs.getOrNull(d) ?: 0L
        val set = D.sunsetMs.getOrNull(d) ?: 0L
        // Work out day or night from the clock, so a forecast fetched before sunset still goes dark on time.
        val known = rise > 0 && set > rise
        val day = if (known) now in rise..set else c.isDay
        val phase = Derive.moon().phase
        var arc = 0.5; var tw = 0f; var evening = false
        if (known) {
            if (day) arc = (now - rise) / (set - rise).toDouble()
            else {
                // The moon trails the sun by its phase: a new moon rises with the sun, a full moon at sunset.
                val solarHour = 12 + (now - (rise + set) / 2) / 3600_000.0
                val sinceRise = (((solarHour - 6 - phase * 24) % 24) + 24) % 24
                arc = if (sinceRise <= 12.6) sinceRise / 12.6 else -1.0
                evening = now >= set
            }
            tw = (1 - minOf(abs(now - rise), abs(now - set)) / (55 * 60_000.0)).coerceIn(0.0, 1.0).toFloat()
        }
        val snowy = (D.snowSum.at(d).takeUnless { it.isNaN() } ?: 0.0) > 0.5
        val month = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).monthValue
        val season = ((month % 12) / 3 + if (w.latitude < 0) 2 else 0) % 4
        return Spec(
            Wmo.kind(c.code), day,
            // coarse steps: the picture only changes when the sun has visibly moved, so the cached scene is reused
            if (arc < 0) -1.0 else (arc.coerceIn(0.0, 1.0) * 120).roundToInt() / 120.0, (tw * 12).roundToInt() / 12f,
            c.temp <= 0.5 || snowy, (phase * 32).roundToInt() / 32.0,
            when { c.gust >= 60 -> 3; c.gust >= 40 -> 2; c.gust >= 20 -> 1; else -> 0 }, season, evening, Landscape.parse(b.place.land),
        )
    }

    private const val CACHED = 6
    private val scenes = object : LinkedHashMap<String, Scene>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Scene>?) = size > CACHED
    }

    /** The painted scene for this size and spec (cached). */
    fun scene(w: Int, h: Int, s: Spec): Scene {
        val key = "$w,$h,$s"
        synchronized(scenes) { scenes[key]?.let { return it } }
        val made = Scene(w, h, s)
        synchronized(scenes) { scenes[key] = made }
        return made
    }

    fun render(w: Int, h: Int, s: Spec, frame: Int): IntArray = scene(w, h, s).frame(frame)
}

/** One painted landscape. The constructor paints everything that stands still; [frame] adds what moves. */
class Scene internal constructor(private val W: Int, private val H: Int, private val s: SceneArt.Spec) {
    private val kind = s.kind
    private val place = s.land.kind
    private val overcast = kind in OVERCAST
    /** Only the still mountain lake freezes over; the sea and the city's river stay open. */
    private val ice = s.cold && place == "mountains"
    private val wet = kind in WET
    private val water = (H * (if (H > W * 0.75) 0.56 else 0.63)).roundToInt()          // far shore
    private val shore = water + (H * 0.16).roundToInt().coerceIn(6, 20)                 // near shore
    /** Is there a sun or moon to draw? */
    private val body = !overcast && s.arc >= 0
    private val bodyX = W * (0.07 + 0.86 * s.arc.coerceAtLeast(0.0))
    private val bodyY = water - 4 - sin(s.arc.coerceAtLeast(0.0) * PI) * (water - 4) * 0.8
    /** Where the sun is at or below the horizon. */
    private val glowX = if (s.day) bodyX else W * (if (s.evening) 0.93 else 0.07)
    private val lightX = if ((if (s.arc < 0) glowX else bodyX) < W / 2.0) -1.0 else 1.0
    private val sky = skyRamp()
    private val lit = !s.day || s.twilight > 0.4f || kind == "thunder"
    private val tentX = (W * 0.64).toInt(); private val tentY = shore + 7
    private val fireX = (W * 0.57).toInt(); private val fireY = shore + 9
    /** Rain puts the campfire out; it only smoulders until the weather clears. */
    private val burning = !wet
    /** Tree and building sizes follow the size of the picture. */
    private val k = (minOf(H, W) / 72.0).coerceIn(0.7, 1.35)
    private val pumpTop = 19
    private val mastX = (W * 0.78).toInt()
    private val lightX0 = (W * 0.8).toInt(); private val lightBase = water - 3

    private val skyPx = IntArray(W * H)
    /** Mountains, forest and shore; 0 where the sky shows through. */
    private val land = IntArray(W * H)
    private val lake = IntArray(W * H)

    private class Sprite(val px: IntArray, val w: Int, val h: Int, val x: Double, val y: Int, val speed: Double, val span: Int, val tile: Boolean)
    private val clouds = ArrayList<Sprite>()
    private val stars: IntArray
    private val drops: FloatArray
    private val fog: ByteArray?

    init {
        paintSky()
        if (body) if (s.day) paintSun() else paintMoon()
        stars = placeStars()
        paintClouds()
        if (s.land.peaks) { paintRange(far = true); paintRange(far = false) }
        when (place) {
            "prairie" -> { paintBluffs(); paintFields(); paintGround(); farm() }
            "city" -> { paintHills(); skyline(); paintLake(); paintGround(); park() }
            "coast" -> { if (s.land.peaks) paintHills(); headland(); paintLake(); paintGround(); beach() }
            else -> { paintHills(); paintFarShore(); paintLake(); paintGround(); camp() }
        }
        drops = FloatArray(particleCount() * 3) { Px.rnd(it / 3, 40 + it % 3) }
        fog = if (kind == "fog") paintFog() else null
    }

    // ================================================================ colour
    private fun night(c: Int): Int {
        // moonlight: blue-shifted, with highlights kept so snow still glows
        val l = (Px.r(c) * 3 + Px.g(c) * 6 + Px.b(c)) / 10
        val k = 0.24f + 0.12f * l / 255f + (if (!overcast) 0.05f else 0f)
        return Px.argb((Px.r(c) * k * 0.82f).toInt() + 5, (Px.g(c) * k * 0.95f).toInt() + 8, (Px.b(c) * k * 1.3f).toInt() + 22)
    }

    /** How the current light changes a landscape colour. */
    private fun shade(c: Int): Int {
        var o = c
        if (overcast || kind == "fog") {
            val l = (Px.r(c) * 3 + Px.g(c) * 6 + Px.b(c)) / 10
            o = Px.mix(Px.mix(o, Px.argb(l, l, l + 8), 0.28f), 0xFF20263C.toInt(), if (kind == "thunder") 0.38f else 0.14f)
        }
        if (!s.day) {
            o = night(o)
            if (s.twilight > 0) o = Px.mix(o, 0xFF6A3E78.toInt(), s.twilight * 0.22f)
        } else if (s.twilight > 0 && !overcast) {
            o = Px.mix(Px.mix(o, night(o), s.twilight * 0.42f), 0xFFE8785A.toInt(), s.twilight * 0.13f)
        }
        return o
    }

    private fun skyRamp(): IntArray {
        val base = when {
            !s.day -> if (overcast || kind == "fog" || kind == "showers") SKY_NIGHT_GREY else SKY_NIGHT
            kind == "thunder" -> SKY_STORM
            kind == "snow" -> SKY_SNOW
            overcast || kind == "fog" -> SKY_GREY
            kind == "partly" || kind == "showers" -> SKY_PARTLY
            else -> SKY_CLEAR
        }
        if (s.twilight <= 0f) return base
        val t = s.twilight * (if (overcast) 0.3f else if (s.day) 0.94f else 0.8f)
        return IntArray(base.size) { Px.mix(base[it], (if (s.day) SKY_DUSK else SKY_AFTERGLOW)[it], t) }
    }

    private fun put(b: IntArray, x: Int, y: Int, c: Int) { if (x in 0 until W && y in 0 until H) b[y * W + x] = c }

    /** Smooth 1-D noise in 0..1. */
    private fun noise(x: Double, salt: Int): Double {
        val i = kotlin.math.floor(x).toInt(); val f = x - i
        val u = f * f * (3 - 2 * f)
        return Px.rnd(i, salt) * (1 - u) + Px.rnd(i + 1, salt) * u
    }

    /** Smooth 2-D noise in 0..1, for rock, grass and drifted snow. */
    private fun noise2(x: Double, y: Double, salt: Int): Double {
        val j = kotlin.math.floor(y).toInt(); val f = y - j
        val u = f * f * (3 - 2 * f)
        return noise(x, salt + j * 57) * (1 - u) + noise(x, salt + (j + 1) * 57) * u
    }

    // ================================================================ sky
    private fun paintSky() {
        val warm = if (s.day) 0xFFFFC36B.toInt() else 0xFFE0705E.toInt()
        val glow = if (overcast) 0.0 else s.twilight.toDouble()
        for (y in 0 until water) for (x in 0 until W) {
            var c = Px.ramp(sky, (y + 0.5f) / water, x, y, 0.55f)
            if (glow > 0) {
                // the horizon burns brightest around the sun
                val dx = (x - glowX) / (W * 0.42); val v = y.toDouble() / water
                val g = glow * v * v * (1 - (dx * dx).coerceAtMost(1.0)) * 0.95
                val step = (g * 5 + Px.bayer(x, y) - 0.5).roundToInt().coerceIn(0, 5)
                if (step > 0) c = Px.mix(c, warm, step * 0.17f)
            }
            skyPx[y * W + x] = c
        }
    }

    private fun disc(r: Double, reach: Double, plot: (x: Int, y: Int, d: Double, dx: Double, dy: Double) -> Unit) {
        val R = r * reach
        for (y in (bodyY - R).toInt().coerceAtLeast(0)..(bodyY + R).toInt().coerceAtMost(water - 1))
            for (x in (bodyX - R).toInt().coerceAtLeast(0)..(bodyX + R).toInt().coerceAtMost(W - 1)) {
                val dx = x + 0.5 - bodyX; val dy = y + 0.5 - bodyY
                val d = Math.sqrt(dx * dx + dy * dy) / r
                if (d <= reach) plot(x, y, d, dx / r, dy / r)
            }
    }

    private fun paintSun() {
        val low = s.twilight
        val r = 5.6 + low * 1.2
        disc(r, 3.1) { x, y, d, dx, dy ->
            val i = y * W + x
            skyPx[i] = if (d <= 1) {
                val t = Math.sqrt((dx + 0.35) * (dx + 0.35) + (dy + 0.4) * (dy + 0.4)) / 1.75
                Px.mix(Px.ramp(SUN, t.toFloat(), x, y, 0.3f), 0xFFFF7A3C.toInt(), low * 0.35f)
            } else {
                // two rings of light, then a dithered fade
                val g = if (d < 1.35) 0.5f else if (d < 1.9) 0.28f else if (Px.bayer(x, y) < (3.1 - d) / 1.5) 0.13f else 0f
                Px.mix(skyPx[i], if (low > 0.4f) 0xFFFFB36A.toInt() else 0xFFFFF3C8.toInt(), g)
            }
        }
    }

    private fun paintMoon() {
        val k = Math.cos(s.moonPhase * 2 * PI)
        val full = ((1 - k) / 2).toFloat()
        disc(5.4, 3.0) { x, y, d, dx, dy ->
            val i = y * W + x
            if (d <= 1) {
                // the day/night line on the moon is a curve, not a straight cut
                val edge = Math.sqrt((1 - dy * dy).coerceAtLeast(0.0))
                val isLit = if (s.moonPhase < 0.5) dx > k * edge else dx < -k * edge
                val sea = (dx + 0.3) * (dx + 0.3) + (dy + 0.25) * (dy + 0.25) < 0.09 || (dx - 0.35) * (dx - 0.35) + (dy - 0.3) * (dy - 0.3) < 0.06
                skyPx[i] = if (!isLit) Px.mix(skyPx[i], 0xFF454C7C.toInt(), 0.5f)
                else if (sea) MOON[2] else Px.ramp(MOON, (0.1 + d * 0.5).toFloat(), x, y, 0.3f)
            } else {
                val g = if (d < 1.4) 0.24f else if (d < 2) 0.12f else if (Px.bayer(x, y) < 3 - d) 0.06f else 0f
                skyPx[i] = Px.mix(skyPx[i], 0xFFC4CCF6.toInt(), g * (0.35f + 0.65f * full))
            }
        }
    }

    /** x, y, brightness class per star. */
    private fun placeStars(): IntArray {
        if (s.day || overcast || kind == "fog" || s.twilight > 0.75f) return IntArray(0)
        val out = ArrayList<Int>()
        for (i in 0 until W * water / 62) {
            val x = (Px.rnd(i, 1) * W).toInt()
            // a faint diagonal band of extra stars: the Milky Way
            val y = if (i % 3 == 0) (water * 0.75 - x * 0.42 + (Px.rnd(i, 2) - 0.5) * 16).toInt() else (Px.rnd(i, 2) * water * 0.9).toInt()
            if (y !in 0 until water || body && (x - bodyX) * (x - bodyX) + (y - bodyY) * (y - bodyY) < 190) continue
            if (Px.rnd(i, 4) < s.twilight) continue
            out += x; out += y; out += if (i % 17 == 0) 2 else if (i % 3 == 0) 0 else 1
        }
        return out.toIntArray()
    }

    // ================================================================ clouds
    private fun cloudRamp(): IntArray {
        val base = when (kind) {
            "thunder" -> CLOUD_STORM
            "rain", "drizzle", "freezing", "cloudy", "fog" -> CLOUD_GREY
            "snow" -> CLOUD_SNOW
            "showers" -> CLOUD_SHOWER
            else -> CLOUD_FAIR
        }
        return IntArray(base.size) {
            // by night the lit tops catch the moon and the undersides sink into the sky
            if (!s.day) Px.mix(Px.mix(0xFF6E7CB4.toInt(), 0xFF1A2146.toInt(), it / (base.size - 1f)), Px.mix(night(base[it]), 0xFFB07A9C.toInt(), s.twilight * 0.5f), 0.4f)
            else if (s.twilight > 0) Px.mix(base[it], CLOUD_DUSK[it], s.twilight * if (overcast) 0.35f else 0.92f)
            else base[it]
        }
    }

    private fun paintClouds() {
        val ramp = cloudRamp()
        if (overcast) {
            // a solid ceiling: a paler, lower layer far away and a darker, faster one overhead
            deck(IntArray(ramp.size) { Px.mix(ramp[it], sky[sky.size - 2], 0.42f) }, water * 0.62, 0.05, 51, 0.62)
            deck(ramp, water * 0.4, 0.12 + 0.05 * s.wind, 77, 1.0)
            return
        }
        val n = when (kind) { "clear" -> 0; "mostly" -> 2; "partly" -> 4; "showers" -> 6; "fog" -> 2; else -> 3 }
        for (i in 0 until n) {
            // smaller, slower, hazier clouds sit nearer the horizon
            val near = 1 - (i.toDouble() / n) * 0.62
            val cw = W * (0.2 + 0.16 * Px.rnd(i, 21)) * near + 8
            val ch = cw * (0.4 + 0.1 * Px.rnd(i, 22))
            val w = cw.toInt() + 1; val h = ch.toInt() + 1
            val y = (water * (0.03 + 0.5 * (1 - near) + 0.12 * Px.rnd(i, 23))).toInt()
            val hazed = IntArray(ramp.size) { Px.mix(ramp[it], sky[sky.size - 2], ((1 - near) * 0.5).toFloat()) }
            val span = W + w + 14
            val x = (i * 0.618 + 0.32 + 0.1 * Px.rnd(i, 24)) % 1.0 * span
            clouds += Sprite(Puffs.paint(w, h, Puffs.cumulus(cw, ch, i + 3), ch - 1, hazed, lightX, 0, y), w, h, x, y, (0.05 + 0.05 * s.wind) * near, span, false)
        }
        clouds.reverse()
        // high, thin streaks on fair days
        if (kind == "clear" || kind == "mostly") {
            val span = W + 60
            for (i in 0 until 3) {
                val w = 26 + (Px.rnd(i, 25) * 26).toInt()
                val px = IntArray(w * 3)
                for (x in 0 until w) for (y in 0 until 3) {
                    val e = sin(PI * x / w) * (if (y == 1) 1.0 else 0.55)
                    if (Px.bayer(x, y) < e * 0.8 - 0.08) px[y * w + x] = Px.mix(ramp[0], sky[1 + i], 0.62f)
                }
                // keep the streaks clear of the sun and moon
                var y = 4 + (water * 0.13 * (i + 1)).toInt()
                if (body && abs(y + 1 - bodyY) < 9) y = (bodyY + (if (y < bodyY) -11 else 9)).toInt()
                clouds.add(0, Sprite(px, w, 3, Px.rnd(i, 26).toDouble() * span, y, 0.03, span, false))
            }
        }
    }

    /** A wrapping strip of overlapping lumps hanging from the top of the sky down to about [depth]. */
    private fun deck(ramp: IntArray, depth: Double, speed: Double, salt: Int, size: Double) {
        val w = W + W / 2; val h = (depth + 8 * size).toInt().coerceAtLeast(8)
        val puffs = ArrayList<Puff>()
        val step = 9.0 * size
        val rows = (depth / (6 * size)).toInt().coerceAtLeast(2)
        for (r in 0..rows) {
            var x = 0.0; var i = 0
            while (x < w) {
                val rad = (7 + 6 * Px.rnd(r * 97 + i, salt)) * size
                val y = depth * r / rows - rad * 0.45 + (Px.rnd(r * 89 + i, salt + 1) - 0.5) * 6 * size
                for (wrap in intArrayOf(-w, 0, w)) if (x + wrap > -rad && x + wrap < w + rad) puffs += Puff(x + wrap, y, rad, 0.78)
                x += step * (0.75 + 0.6 * Px.rnd(r * 83 + i, salt + 2)); i++
            }
        }
        val px = Puffs.paint(w, h, puffs, h.toDouble(), ramp, lightX * 0.4)
        clouds += Sprite(px, w, h, 0.0, 0, speed, w, true)
    }

    // ================================================================ mountains
    private fun paintRange(far: Boolean) {
        val salt = if (far) 60 else 90
        val tall = minOf(water * 0.62, W * 0.27) * (if (far) 1.0 else 0.66)
        val n = if (far) 6 else 7
        val px = DoubleArray(n) { (it + 0.5 + (Px.rnd(it, salt) - 0.5) * 0.7) / n * W * 1.14 - W * 0.07 }
        val ph = DoubleArray(n) { tall * (0.52 + 0.48 * Px.rnd(it, salt + 1)) }
        // one summit clearly tallest, right of centre so the temperature has open sky on the left
        if (far) { val m = 4; ph[m] = tall * 1.05; ph[1] *= 0.72; ph[0] *= 0.8; ph[2] *= 0.86 } else { ph[3] *= 0.6; ph[4] *= 0.7 }
        val slope = DoubleArray(n) { 0.72 + 0.4 * Px.rnd(it, salt + 2) }
        val haze = sky[sky.size - 1]
        val hazeAmt = when { kind == "fog" -> 0.72f; wet || kind == "snow" -> 0.42f; else -> 0.24f } * (if (far) 1.25f else 0.7f)
        val snowAt = when { s.cold -> 0.95; s.season == 2 -> 0.32; else -> 0.52 } * (if (far) 1.0 else if (s.cold) 1.0 else 0.35)
        val rosy = if (overcast) 0f else s.twilight * 0.5f
        for (x in 0 until W) {
            var best = 0; var hgt = -99.0
            for (i in 0 until n) {
                val v = ph[i] - abs(x - px[i]) * slope[i]
                if (v > hgt) { hgt = v; best = i }
            }
            hgt += (noise(x * 0.42, salt + 3) - 0.5) * 3.4 + (noise(x * 0.95, salt + 4) - 0.5) * 1.8
            val top = (water - hgt).roundToInt()
            for (y in top.coerceAtLeast(0) until water) {
                val d = y - (water - ph[best])                               // distance below this summit
                // the spine wanders down from the summit; one side of it is in sun, the other in shade
                val spine = px[best] + (noise(d * 0.16, salt + 5 + best) - 0.5) * 9 * (d / 14.0).coerceIn(0.0, 1.0) - lightX * d * 0.1
                val side = (x - spine) * lightX
                // buttresses: smaller ribs running down each face
                val rib = noise2((x - spine) * 0.26 + d * 0.1 * (if (x < spine) 1 else -1), d * 0.05, salt + 11)
                val sunny = if (side > 0) rib > 0.3 else rib > 0.76
                val line = ph[best] * snowAt * (0.62 + 0.75 * noise(x * 0.3, salt + 13))
                val bare = noise2(x * 0.34, y * 0.42, salt + 17)              // rock showing through the snow
                val snow = d < line && (bare > 0.2 || d < 4) && !(side < 0 && bare < 0.42 && d > 6)
                var c = if (snow) SNOWCAP[if (sunny) (if (rib > 0.62) 0 else 1) else (if (rib < 0.35) 3 else 2)]
                else ROCK[if (sunny) (if (rib > 0.66) 0 else 1) else (if (rib < 0.36) 3 else 2)]
                if (sunny && rosy > 0) c = Px.mix(c, 0xFFFF8E6E.toInt(), rosy * (if (snow) 1f else 0.55f)) // alpenglow
                val low = ((y - top).toFloat() / (water - top + 1)).coerceIn(0f, 1f)
                land[y * W + x] = Px.mix(shade(c), haze, (hazeAmt * (0.55f + 0.75f * low)).coerceAtMost(0.88f))
            }
        }
    }

    /** Tree-covered foothills: a soft slope with rows of tiny treetops. */
    private fun paintHills() {
        val haze = sky[sky.size - 1]
        for (layer in 0..1) {
            val rise = minOf(H, W) * (if (layer == 0) 0.115 else 0.065)
            val amt = (if (layer == 0) 0.3f else 0.12f) + (if (kind == "fog") 0.38f else if (wet || kind == "snow") 0.14f else 0f)
            for (x in 0 until W) {
                val base = water - rise * (0.45 + 0.75 * noise(x * 0.034 + layer * 9, 121))
                val tip = (Px.rnd(x / 2, 122 + layer) * 2.4 + (x % 2) * 0.8).toInt()
                val top = (base - tip).toInt()
                for (y in top until water) {
                    val row = (y - base.toInt() + 40) % 4
                    val light = Px.rnd(x / 2 + (y / 4) * 31, 124 + layer)
                    var c = PINE[if (y - top < 1) 1 else if (row == 0 && light > 0.45) 1 else if (row < 2) 2 else 3]
                    if (s.season == 3 && light > 0.8) c = ASPEN_GOLD[if (row < 2) 1 else 2]
                    if (s.cold && row == 0 && light > 0.35) c = SNOWCAP[if (light > 0.7) 1 else 2]
                    put(land, x, y, Px.mix(shade(c), haze, amt))
                }
            }
        }
    }

    /** Conifers along the far bank. */
    private fun paintFarShore() {
        var x = -1; var i = 0
        while (x < W + 2) {
            val h = 5 + (Px.rnd(i, 131) * 5).toInt() + (if (noise(x * 0.06, 132) > 0.55) 3 else 0)
            pine(x, water, h, 0.16f + (if (kind == "fog") 0.35f else 0f), i)
            x += 2 + (Px.rnd(i, 133) * 3).toInt(); i++
        }
    }

    // ================================================================ lake
    private fun paintLake() {
        val deep = shade(if (ice) 0xFF7F9CC8.toInt() else 0xFF1E4468.toInt())
        for (y in water until H) for (x in 0 until W) {
            val k = y - water
            val src = (water - 1 - (k * 1.7).toInt()).coerceAtLeast(0)
            val i = src * W + x
            var c = if (land[i] != 0) land[i] else skyPx[i]
            if (ice) {
                // ice: a milky reflection, wind-blown snow and a few cracks
                c = Px.mix(c, shade(0xFFB4CCEA.toInt()), 0.55f)
                val drift = noise2(x * 0.07, y * 0.45, 141)
                if (drift > 0.56) c = Px.mix(c, shade(0xFFF2F7FF.toInt()), if (drift > 0.68) 0.85f else 0.5f)
                if (abs(noise(x * 0.09, 143) * 14 - k) < 0.35) c = Px.mix(c, deep, 0.4f)
            } else {
                c = Px.mix(c, deep, 0.3f + 0.2f * k / (shore - water + 1f))
            }
            if (k == 0) c = Px.mix(c, if (ice) shade(0xFFF2F7FF.toInt()) else shade(0xFF0E2030.toInt()), 0.6f)
            lake[y * W + x] = c
        }
    }

    // ================================================================ near shore
    private fun bank(x: Int): Int = shore + ((noise(x * 0.055, 151) - 0.5) * 5 + (noise(x * 0.21, 152) - 0.5) * 2).roundToInt() - (if (x > W * 0.86 || x < W * 0.1) 2 else 0)

    private fun paintGround() {
        val turf = when { s.cold -> SNOW; place == "coast" -> SAND; s.season == 3 -> GRASS_AUTUMN; s.season == 1 || s.season == 0 -> GRASS_SPRING; else -> GRASS }
        for (x in 0 until W) {
            val top = bank(x)
            for (y in top.coerceAtLeast(water) until H) {
                val d = y - top
                val c = if (s.cold) {
                    // drifts: long soft ridges, lit on top and blue in the hollows
                    val v = noise2(x * 0.05 + y * 0.03, y * 0.21, 161)
                    if (d == 0) turf[0] else Px.ramp(turf, (0.08 + (0.72 - v) * 0.95 + d * 0.006).coerceIn(0.0, 1.0).toFloat(), x, y, 0.4f)
                } else {
                    val v = noise2(x * 0.09, y * 0.24, 162)
                    val blade = Px.rnd(x * 7 + y * 131, 163)
                    if (d == 0) Px.shadow(turf[3], 0.8f)
                    else if (d == 1) turf[0]
                    else if (blade > 0.93) turf[0]
                    else if (blade < 0.06) turf[4]
                    else Px.ramp(turf, (0.2 + (0.6 - v) * 0.7 + d * 0.009).coerceIn(0.0, 1.0).toFloat(), x, y, 0.4f)
                }
                put(land, x, y, shade(c))
            }
        }
        val room = H - shore
        // reeds and stones where the water meets the bank
        for (i in 0 until W / 9) {
            val x = (Px.rnd(i, 171) * W).toInt(); val y = bank(x)
            if (x in fireX - 13..tentX + 32 || place == "city" || place == "prairie") continue
            if (i % 3 == 0) {
                for ((dx, dy, t) in STONE) put(land, x + dx, y + dy, shade(if (s.cold && t == 0) SNOW[0] else ROCK[t]))
            } else if (!s.cold) for (k in 0..2 + i % 2) put(land, x + (if (k > 2) 1 else 0), y - k, shade(if (k == 0) GRASS[3] else turf[1]))
        }
        // flowers in spring and summer
        if (!s.cold && s.season in 1..2 && place != "coast") for (i in 0 until W * room / 46) {
            val x = (Px.rnd(i, 173) * W).toInt(); val y = shore + 4 + (Px.rnd(i, 174) * (room - 4)).toInt()
            put(land, x, y, shade(FLOWERS[i % FLOWERS.size]))
        }
    }

    /** Mountains: tent and campfire by the lake, framed by big pines. */
    private fun camp() {
        // trees behind the camp, the camp, then the big pines that frame the picture
        aspen((W * 0.43).toInt(), shore + 4, (14 * k).toInt(), 3)
        pine((W * 0.655).toInt(), shore + 4, (21 * k).toInt(), 0f, 5)
        pine((W * 0.835).toInt(), shore + 5, (21 * k).toInt(), 0f, 6)
        tent(tentX, tentY)
        firePit()
        aspen((W * 0.885).toInt(), shore + 7, (18 * k).toInt(), 8)
        pine((W * 0.945).toInt(), shore + 9, (35 * k).toInt(), 0f, 9)
        pine(W + 2, shore + 12, (30 * k).toInt(), 0f, 10)
        pine((W * 0.055).toInt(), shore + 8, (17 * k).toInt(), 0f, 11)
        pine(-2, shore + 10, (24 * k).toInt(), 0f, 12)
        // foreground on tall pictures, where the ground runs a long way toward you
        val room = H - shore
        if (room > 34) {
            fence(shore + 20)
            for (i in 0 until W / 16) {
                val x = (Px.rnd(i, 181) * W).toInt(); val y = shore + 18 + (Px.rnd(i, 182) * (room - 18)).toInt()
                for ((dx, dy, t) in STONE) put(land, x + dx, y + dy, shade(if (s.cold && t == 0) SNOW[0] else ROCK[t]))
            }
        }
    }

    // ================================================================ prairie
    /** A dead-flat horizon broken by a few distant bluffs of trees. */
    private fun paintBluffs() {
        val haze = sky[sky.size - 1]
        for (x in 0 until W) {
            val n = noise(x * 0.07, 301)
            val h = 1 + if (n > 0.55) ((n - 0.55) * 13 + Px.rnd(x / 2, 302) * 1.6).toInt() else 0
            for (y in water - h until water) put(land, x, y, Px.mix(shade(if (s.cold && y == water - h && h > 1) SNOWCAP[2] else PINE[if (y == water - h) 1 else 2]), haze, if (kind == "fog") 0.6f else 0.32f))
        }
    }

    /** Crops in long strips that widen toward you: canola and wheat in summer, stubble in autumn, snow in winter. */
    private fun paintFields() {
        val crops = when { s.cold -> listOf(SNOW, SNOW, SNOW); s.season == 3 -> listOf(STUBBLE, GRASS_AUTUMN, SOIL); s.season == 2 -> listOf(CANOLA, GRASS, WHEAT); else -> listOf(SOIL, GRASS_SPRING, GRASS) }
        val deep = H - water
        for (y in water until minOf(H, shore + 4)) {
            val d = y - water
            val strip = when { d < 2 -> 0; d < 5 -> 1; d < 9 -> 2; else -> 0 }
            val from = when { d < 2 -> 0; d < 5 -> 2; d < 9 -> 5; else -> 9 }
            for (x in 0 until W) {
                // furrows run to a vanishing point on the horizon
                val furrow = ((x - W * 0.4) / (d + 3.0) * 1.6).let { it - kotlin.math.floor(it) }
                val crop = crops[strip]
                var tone = if (d == from) 3 else if (furrow < 0.3) 2 else 1
                if (Px.rnd(x * 3 + y * 97, 303) > 0.85) tone = (tone - 1).coerceAtLeast(0)
                if (s.cold) tone = if (d == from) 3 else if (furrow < 0.22 && Px.rnd(x + y * 31, 304) > 0.35) 2 else 1
                put(land, x, y, Px.mix(shade(crop[tone]), sky[sky.size - 1], (0.3f - d * 1.4f / deep).coerceAtLeast(0f)))
            }
        }
    }

    private fun farm() {
        elevator((W * 0.4).toInt(), water + 3)
        aspen((W * 0.9).toInt(), shore + 4, (17 * k).toInt(), 8)
        silo(tentX + 25, shore + 7)
        barn(tentX, shore + 8)
        windpump(fireX, shore + 9)
        // round bales once the hay is cut
        if (s.season >= 2 && !s.cold) for ((bx, by) in listOf(0.1 to 9, 0.22 to 6, 0.33 to 11)) bale((W * bx).toInt(), shore + by)
        aspen((W * 0.03).toInt(), shore + 6, (15 * k).toInt(), 4)
        if (H - shore > 34) fence(shore + 20)
    }

    private fun barn(x: Int, base: Int) {
        val y0 = base - 17
        fun p(cx: Int, cy: Int, c: Int) = put(land, x + cx, y0 + cy, c)
        val front = if (lightX < 0) 0 else 1; val side = 2 - front
        // gambrel gable end: half-width per row
        val half = intArrayOf(0, 2, 4, 5, 6, 7, 7, 8, 8)
        for (r in 0..17) {
            val h = if (r < half.size) half[r] else 8
            for (cx in 8 - h..8 + h) p(cx, r, shade(if (cx == 8 - h || cx == 8 + h) TRIM[side] else BARN[front + (if (cx % 3 == 0) 1 else 0)]))
            val a = 9 + h; val b = 24
            for (cx in a..b) p(cx, r, shade(
                if (r <= 8) { if (s.cold) SNOW[if (r == 0) 0 else if (r == 8) 3 else 1] else SHINGLE[if (r == 0) 0 else if (r == 8) 3 else if ((cx + r) % 5 == 0) 2 else 1] }
                else BARN[side + (if (cx % 3 == 0) 1 else 0)]))
        }
        // white-trimmed doors with their X brace, and a hayloft window that glows at night
        for (r in 10..17) for (cx in 4..12) p(cx, r, shade(if (r == 10 || cx == 4 || cx == 12 || cx == 8 || abs(cx - 8) * 2 == abs(r - 14) * 2) TRIM[front] else BARN[front + 2]))
        for (r in 5..7) for (cx in 7..9) p(cx, r, if (lit) 0xFFFFD070.toInt() else shade(0xFF3A2A3C.toInt()))
        for (cx in 16..21 step 5) for (r in 11..13) for (j in 0..1) p(cx + j, r, if (lit) 0xFFFFC860.toInt() else shade(0xFF4A5874.toInt()))
        if (lit) for (r in 1..5) for (cx in 3 - r..13 + r) if (Px.bayer(x + cx, base + r) < 0.8 - r * 0.12) tint(land, x + cx, base + r, 0xFFFFB04A.toInt(), 0.32f - r * 0.04f)
    }

    /** An upright tube, shaded round; [tone] ramps from lit to dark. */
    private fun tube(x: Int, top: Int, base: Int, w: Int, ramp: IntArray, bands: Int) {
        for (y in top..base) for (cx in 0 until w) {
            val u = (cx + 0.5) / w; val v = if (lightX < 0) u else 1 - u
            put(land, x + cx, y, shade(ramp[(abs(v - 0.3) * 4 + if (bands > 0 && (y - top) % bands == bands - 1) 1 else 0).toInt().coerceIn(0, ramp.size - 1)]))
        }
    }

    private fun silo(x: Int, base: Int) {
        val top = base - 21
        tube(x, top, base, 7, STEEL, 4)
        for (r in 1..3) for (cx in r - 1..7 - r) put(land, x + cx, top - r, shade(if (s.cold) SNOW[if (cx < 4) 0 else 1] else STEEL[if ((cx < 3) == (lightX < 0)) 0 else 2]))
    }

    /** A prairie grain elevator far off across the fields. */
    private fun elevator(x: Int, base: Int) {
        val far = sky[sky.size - 1]
        fun p(cx: Int, up: Int, c: Int) = put(land, x + cx, base - up, Px.mix(shade(c), far, if (kind == "fog") 0.5f else 0.16f))
        for (up in 0..13) for (cx in 0..6) p(cx, up, ELEVATOR[if ((cx < 4) == (lightX < 0)) 0 else 1])
        for (up in 14..18) for (cx in 1 + (up - 14) / 3..4 - (up - 14) / 3) p(cx, up, if (up >= 17) (if (s.cold) SNOW[0] else SHINGLE[1]) else ELEVATOR[if (cx < 3) 0 else 1])
        for (up in 0..5) for (cx in 7..11) p(cx, up, if (up == 5) (if (s.cold) SNOW[0] else SHINGLE[1]) else ELEVATOR[1])
        if (lit) p(2, 15, 0xFFFFD070.toInt())
    }

    private fun windpump(x: Int, base: Int) {
        for (up in 0..pumpTop) {
            val spread = 4 - up * 4 / pumpTop
            for (cx in intArrayOf(-spread, spread)) put(land, x + cx, base - up, shade(STEEL[if (cx * lightX > 0) 1 else 3]))
            if (up % 5 == 4) for (cx in -spread..spread) put(land, x + cx, base - up, shade(STEEL[2]))
        }
    }

    /** The wheel turns with the real wind. */
    private fun wheel(o: IntArray, f: Int) {
        val cy = shore + 9 - pumpTop
        val turn = f * (0.05 + 0.12 * s.wind)
        for (b in 0 until 8) {
            val a = turn + b * PI / 4
            for (r in 1..5) put(o, fireX + (Math.cos(a) * r).roundToInt(), cy + (sin(a) * r).roundToInt(), shade(STEEL[if (r > 3) 0 else 2]))
        }
        for (d in 2..6) put(o, fireX + d, cy, shade(if (d > 4) BARN[0] else STEEL[3]))
        put(o, fireX, cy, shade(STEEL[3]))
    }

    private fun bale(x: Int, y: Int) {
        for (dy in -4..0) for (dx in 0..5) {
            if ((dy == -4 || dy == 0) && (dx == 0 || dx == 5)) continue
            put(land, x + dx, y + dy, shade(WHEAT[if (dy == -4) 0 else if (dy == 0) 3 else if (dx in 1..3 && dy == -2) 2 else 1]))
        }
    }

    // ================================================================ city
    /** Two rows of towers across the water; their windows come on after dark. */
    private fun skyline() {
        val haze = sky[sky.size - 1]
        val room = minOf(water * 0.62, W * 0.3)
        for (row in 0..1) {
            var x = -2; var i = 0
            while (x < W) {
                val w = 5 + (Px.rnd(i, 311 + row) * (if (row == 0) 5 else 6)).toInt()
                // downtown rises right of centre, leaving open sky behind the temperature
                val u = (x + w / 2.0) / W - 0.66
                val core = Math.exp(-u * u * 13)
                val h = (room * (0.16 + (if (row == 0) 0.72 else 0.46) * core) * (0.62 + 0.5 * Px.rnd(i, 313 + row))).toInt().coerceAtLeast(3)
                val ramp = TOWERS[(Px.rnd(i, 315 + row) * TOWERS.size).toInt()]
                val amt = when { kind == "fog" -> 0.6f; wet || kind == "snow" -> 0.3f; else -> 0.14f } * (if (row == 0) 1.4f else 0.7f)
                val top = water - h
                for (y in top until water) for (cx in 0 until w) {
                    val lightSide = (cx < w * 0.6) == (lightX < 0)
                    val window = cx % 2 == 1 && cx < w - 1 && (y - top) % 3 == 1 && y < water - 1
                    val on = window && lit && Px.rnd(i * 71 + cx * 7 + y * 13, 317 + row) > 0.48
                    var c = Px.mix(shade(if (window) ramp[3] else if (y == top) (if (s.cold) SNOW[0] else ramp[0]) else ramp[if (lightSide) 1 else 2]), haze, amt)
                    if (on) c = Px.mix(c, if (Px.rnd(i + y, 318) > 0.75) 0xFFBFE0FF.toInt() else 0xFFFFD27A.toInt(), if (row == 0) 0.6f else 0.85f)
                    put(land, x + cx, y, c)
                }
                if (h > room * 0.5 && i % 2 == 0) for (q in 1..3) put(land, x + w / 2, top - q, Px.mix(shade(ramp[2]), haze, amt))
                x += w + (if (Px.rnd(i, 319 + row) > 0.72) 2 else 0); i++
            }
        }
        // the landmark tower
        val top = mastTop()
        for (y in top until water) {
            val d = y - top
            val half = if (d < 6) 0 else if (d in 8..10) 3 else if (d == 7 || d == 11) 2 else if (d < (water - top) * 0.75) 0 else 1
            for (cx in -half..half + (if (d >= 6) 1 else 0)) {
                val glass = d == 9 && half == 3
                put(land, mastX + cx, y, if (glass && lit) 0xFFFFD27A.toInt() else shade(if (glass) 0xFF5C7898.toInt() else CONCRETE[if ((cx <= 0) == (lightX < 0)) 0 else 2]))
            }
        }
    }

    private fun mastTop() = water - minOf(water * 0.72, W * 0.35).toInt()

    /** A riverside park: promenade, lamps, trees and a bench. */
    private fun park() {
        val y0 = shore + 6
        for (y in y0..y0 + 3) for (x in 0 until W) put(land, x, y, shade(if (s.cold) SNOW[if (y == y0) 1 else if (y == y0 + 3) 3 else 2] else PAVING[if (y == y0) 0 else if (y == y0 + 3) 3 else if ((x + y * 3) % 9 == 0) 2 else 1]))
        pine((W * 0.97).toInt(), shore + 6, (27 * k).toInt(), 0f, 9)
        aspen((W * 0.86).toInt(), shore + 6, (19 * k).toInt(), 8)
        aspen((W * 0.05).toInt(), shore + 6, (17 * k).toInt(), 4)
        aspen((W * 0.3).toInt(), shore + 5, (13 * k).toInt(), 3)
        // bench
        val b = (W * 0.62).toInt()
        for (cx in 0..10) { put(land, b + cx, y0 - 1, shade(WOOD[1])); put(land, b + cx, y0 - 4, shade(if (s.cold) SNOW[0] else WOOD[0])); put(land, b + cx, y0 - 3, shade(WOOD[2])) }
        for (cx in intArrayOf(1, 9)) for (r in 0..2) put(land, b + cx, y0 - r, shade(CONCRETE[3]))
        for (u in doubleArrayOf(0.18, 0.46, 0.75)) lamp((W * u).toInt(), y0)
    }

    private fun lamp(x: Int, base: Int) {
        for (up in 0..13) put(land, x, base - up, shade(CONCRETE[3]))
        for (dx in -1..1) { put(land, x + dx, base - 16, shade(CONCRETE[3])); put(land, x + dx, base, shade(CONCRETE[3])) }
        for (up in 14..15) for (dx in -1..1) put(land, x + dx, base - up, if (lit) 0xFFFFF0B8.toInt() else shade(0xFFDCE6EE.toInt()))
        if (!lit) return
        for (y in base - 21..base + 5) for (dx in -9..9) {
            // a halo round the lamp and a pool of light on the path
            val air = 1 - Math.sqrt((dx * dx + (y - base + 14.5) * (y - base + 14.5))) / 7
            val pool = 1 - Math.sqrt(dx * dx / 81.0 + (y - base - 1) * (y - base - 1) / 16.0)
            val t = maxOf(air, if (y >= base - 1) pool else 0.0)
            if (t > 0 && Px.bayer(x + dx, y) < t * 1.3 && x + dx in 0 until W && y in 0 until H && land[y * W + x + dx] != 0) tint(land, x + dx, y, 0xFFFFC468.toInt(), 0.12f + 0.3f * t.toFloat())
        }
    }

    // ================================================================ coast
    /** A rocky point running out to a lighthouse. */
    private fun headland() {
        for (x in (W * 0.56).toInt() until W) {
            val u = (x - W * 0.56) / (W * 0.44)
            val h = (2 + 7 * Math.sqrt(u) + (noise(x * 0.3, 331) - 0.5) * 3).toInt()
            for (y in water - h..water + 3) {
                val v = noise2(x * 0.35, y * 0.5, 332)
                val grass = y - (water - h) < 2 && u > 0.12
                put(land, x, y, shade(if (grass) (if (s.cold) SNOW[y - (water - h)] else (if (s.season == 3) GRASS_AUTUMN else GRASS)[1 + y - (water - h)]) else ROCK[if (v > 0.62) 0 else if (v > 0.4) 1 else if (v > 0.22) 2 else 3]))
            }
        }
        // the tower: white with red bands, gallery and lamp room
        val h = lampUp()
        for (up in 0..h) {
            val half = if (up < h / 2) 3 else 2
            for (cx in -half..half) {
                val u = (cx + half + 0.5) / (2 * half + 1); val v = if (lightX < 0) u else 1 - u
                val ramp = if (up * 5 / (h + 1) % 2 == 1) BARN else TRIM
                put(land, lightX0 + cx, lightBase - up, shade(ramp[(v * 2.6).toInt().coerceIn(0, 2)]))
            }
        }
        for (cx in -3..3) put(land, lightX0 + cx, lightBase - h - 1, shade(CONCRETE[3]))
        for (up in h + 2..h + 4) for (cx in -1..1) put(land, lightX0 + cx, lightBase - up, if (lit) 0xFFFFF2B0.toInt() else shade(0xFF9CC4E0.toInt()))
        for (cx in -2..2) put(land, lightX0 + cx, lightBase - h - 5, shade(if (s.cold) SNOW[0] else BARN[1]))
        put(land, lightX0, lightBase - h - 6, shade(BARN[1]))
        // keeper's cottage
        for (r in 0..4) for (cx in 6..14) put(land, lightX0 + cx, lightBase - r, shade(TRIM[if (cx < 10 == lightX < 0) 0 else 1]))
        for (r in 5..7) for (cx in 5 + (r - 5)..15 - (r - 5)) put(land, lightX0 + cx, lightBase - r, shade(if (s.cold) SNOW[0] else SHINGLE[r - 5]))
        for (cx in intArrayOf(8, 12)) for (r in 2..3) put(land, lightX0 + cx, lightBase - r, if (lit) 0xFFFFC860.toInt() else shade(0xFF4A5874.toInt()))
    }

    private fun lampUp() = (water * 0.36).toInt().coerceIn(9, 26)

    private fun beach() {
        // wet sand where the waves reach
        for (x in 0 until W) for (d in 0..2) { val y = bank(x) + d; if (y in 0 until H) land[y * W + x] = shade(if (d == 0) SAND[3] else SAND[2]) }
        // driftwood
        val b = (W * 0.5).toInt()
        for (cx in 0..13) { put(land, b + cx, shore + 8 - cx / 6, shade(if (s.cold) SNOW[0] else BARK[0])); put(land, b + cx, shore + 9 - cx / 6, shade(BARK[1])) }
        for (r in 0..3) put(land, b + 10 + r / 2, shore + 6 - r, shade(BARK[1]))
        // dune grass, thickest at the sides
        for (i in 0 until W / 2) {
            val u = Px.rnd(i, 341); val x = ((if (i % 2 == 0) u * u * 0.4 else 1 - u * u * 0.45) * W).toInt()
            val y = shore + 7 + (Px.rnd(i, 342) * (H - shore - 6)).toInt()
            for (q in 0..3 + i % 4) put(land, x + (if (q > 2) (if (i % 3 == 0) -1 else 1) else 0), y - q, shade(if (s.cold && q > 3) SNOW[1] else GRASS_AUTUMN[(3 - q / 2).coerceAtLeast(0)]))
        }
    }

    /** Rolling swell, surf on the sand, a sailboat on fair days and the sweeping light after dark. */
    private fun sea(o: IntArray, f: Int) {
        val foam = shade(0xFFF2FAFF.toInt())
        for (y in water + 2 until shore + 3) for (i in 0 until W / 22) {
            val near = (y - water).toDouble() / (shore - water)
            val x = ((Px.rnd(i + y * 19, 343) * W + f * (0.12 + 0.12 * s.wind) * (0.5 + near)) % W).toInt()
            if (Px.rnd(i + y * 19 + f / 9, 344) < 0.45) continue
            for (j in 0..(1 + near * 4).toInt()) if (x + j < W && y < H && land[y * W + x + j] == 0) o[y * W + x + j] = Px.mix(o[y * W + x + j], foam, 0.3f + 0.12f * s.wind)
        }
        val wash = (sin(f * 0.16) * 1.6).roundToInt()
        for (x in 0 until W) {
            val y = bank(x) - 1 + wash + ((noise(x * 0.16 + f * 0.02, 345) - 0.5) * 2).roundToInt()
            if (y in water until H) { o[y * W + x] = foam; if (y > water) tint(o, x, y - 1, foam, 0.4f) }
        }
        if (kind in FAIR && s.day) {
            val x = ((f * 0.05 + W * 0.2) % (W * 0.5)).toInt(); val y = water + 2
            for (r in 1..8) for (cx in 0..(8 - r) / 2) { put(o, x + 1 + cx, y - 1 - r, shade(TRIM[0])); if (r < 6) put(o, x - 1 - cx / 2, y - 1 - r, shade(TRIM[1])) }
            for (cx in -3..5) put(o, x + cx, y - 1, shade(BARN[1])); for (cx in -2..4) put(o, x + cx, y, shade(BARN[2]))
        }
        if (lit && kind != "thunder") {
            // the beam swings out over the water, foreshortened as it turns past you
            val a = f * 0.09; val reach = Math.cos(a) * W * 0.62; val dir = if (reach < 0) -1 else 1
            val cy = lightBase - lampUp() - 3
            for (d in 2..abs(reach).toInt()) {
                val open = 0.6 + d * 0.09
                for (dy in -open.toInt()..open.toInt()) {
                    val x = lightX0 + d * dir; val y = cy + dy + (d * 0.05 * sin(a)).toInt()
                    if (x in 0 until W && y in 0 until water && land[y * W + x] == 0) tint(o, x, y, 0xFFFFF0B0.toInt(), (0.42f * (1 - d / (abs(reach).toFloat() + 1))))
                }
            }
        }
    }

    private fun pine(x0: Int, base: Int, h: Int, haze: Float, seed: Int) {
        val far = sky[sky.size - 1]
        fun c(v: Int) = shade(v).let { if (haze > 0) Px.mix(it, far, haze) else it }
        val top = base - h
        val small = h < 12
        for (k in 1..(if (small) 1 else 2 + h / 14)) { put(land, x0, base - k, c(if (small) PINE[3] else WOOD[2])); if (h > 22) put(land, x0 + 1, base - k, c(WOOD[3])) }
        val skirt = if (small) 1 else 2 + h / 14
        val rows = h - skirt
        val tiers = (h / 4.6).coerceAtLeast(2.0)
        for (r in 0 until rows) {
            val t = (r + 0.5) / rows
            val inTier = (t * tiers) % 1.0
            // boughs widen toward the bottom of each tier, with ragged tips
            val half = t * h * (if (small) 0.27 else 0.25) * (0.5 + 0.62 * inTier) + 0.35
            val l = (half + Px.rnd(seed * 41 + r, 191) * (if (small) 0.4 else 1.3)).toInt()
            val rr = (half + Px.rnd(seed * 43 + r, 192) * (if (small) 0.4 else 1.3)).toInt()
            for (dx in -l..rr) {
                val u = if (dx < 0) -dx.toDouble() / (l + 0.5) else dx.toDouble() / (rr + 0.5)
                val sun = dx * lightX > 0 || dx == 0 && inTier > 0.5
                var tone = if (inTier < 0.3) 3 else if (inTier > 0.72 && sun) 0 else if (sun) 1 else 2
                if (u > 0.8 && !sun) tone = 3
                if (Px.rnd(seed * 59 + r * 17 + dx, 193) > 0.86) tone = (tone + 1).coerceAtMost(3)
                var v = PINE[tone]
                if (s.cold && inTier > 0.5 && Px.rnd(seed * 61 + r * 13 + dx, 194) > (if (sun) 0.2 else 0.5)) v = SNOWCAP[if (sun) (if (inTier > 0.75) 0 else 1) else 2]
                put(land, x0 + dx, top + r, c(v))
            }
        }
        put(land, x0, top - 1, c(if (s.cold) SNOWCAP[0] else PINE[1]))
    }

    /** White-barked aspens: green in summer, gold in autumn, bare in winter. */
    private fun aspen(x0: Int, base: Int, h: Int, seed: Int) {
        val bare = s.season == 0 || s.cold && s.season != 3
        for (y in base - (h * (if (bare) 0.95 else 0.7)).toInt()..base) {
            put(land, x0, y, shade(if ((y + seed) % 4 == 0) 0xFF3E3A44.toInt() else BARK[0]))
            if (h > 15) put(land, x0 + 1, y, shade(if ((y + seed) % 5 == 1) 0xFF3E3A44.toInt() else BARK[1]))
        }
        if (bare) {
            for (k in 0 until h / 3) {
                val y = base - (h * 0.42).toInt() - k * 2; val dir = if (k % 2 == 0) 1 else -1
                for (j in 1..(3 - k / 3).coerceAtLeast(1)) {
                    put(land, x0 + dir * j, y - j, shade(BARK[1]))
                    if (s.cold && j > 1) put(land, x0 + dir * j, y - j - 1, shade(SNOWCAP[1]))
                }
            }
            return
        }
        val w = (h * 0.86).toInt() + 2; val ch = (h * 0.72).toInt() + 2
        val puffs = List(7) { i -> Puff(w * (0.24 + 0.52 * Px.rnd(seed * 5 + i, 196)), ch * (0.24 + 0.5 * Px.rnd(seed * 5 + i, 197)), h * (0.15 + 0.07 * Px.rnd(seed * 5 + i, 198))) }
        val px = Puffs.paint(w, ch, puffs, ch.toDouble(), if (s.season == 3) ASPEN_GOLD else ASPEN_GREEN, lightX)
        for (y in 0 until ch) for (x in 0 until w) {
            val c = px[y * w + x]
            if (c != 0 && Px.rnd(x * 7 + y * 71 + seed, 199) > 0.07) put(land, x0 - w / 2 + x, base - h + y, shade(c))
        }
    }

    private fun fence(y: Int) {
        val wood = shade(WOOD[1]); val dark = shade(WOOD[3])
        for (x in 0 until W) {
            val lift = (noise(x * 0.05, 201) * 3).toInt()
            if (x in W / 2 - 9..W / 2 + 7) continue                           // the gate
            if (x % 13 == 4) for (k in 0..7) { put(land, x, y + lift - k, wood); put(land, x + 1, y + lift - k, dark); if (s.cold && k == 7) { put(land, x, y + lift - 8, shade(SNOW[0])); put(land, x + 1, y + lift - 8, shade(SNOW[0])) } }
            else if (x % 13 != 5) for (rail in intArrayOf(2, 5)) { put(land, x, y + lift - rail, if (rail == 5) wood else dark); if (s.cold && rail == 5) put(land, x, y + lift - 6, shade(SNOW[1])) }
        }
    }

    /** A canvas ridge tent: the open front faces the fire, the long side runs right. (x, base) = bottom left. */
    private fun tent(x: Int, base: Int) {
        val h = 16; val y0 = base - h
        fun p(cx: Int, cy: Int, c: Int) = put(land, x + cx, y0 + cy, c)
        val frontLit = lightX < 0
        // guy ropes and pegs
        for (k in 0..6) { p(3 - k, 7 + k * 3 / 2, shade(ROPE)); p(27 + k * 2 / 3, 7 + k * 3 / 2, shade(ROPE)) }
        for (r in 0..h) {
            val spread = r * 9 / h
            val left = 9 - spread; val mid = 9 + spread; val right = 22 + r * 7 / h
            // long side: canvas panels with seams, darker toward the ground
            for (cx in mid + 1..right) {
                val seam = (cx - spread) % 6 == 3
                val tone = (if (frontLit) 2 else 1) + (if (r > 11 || seam) 1 else 0) - (if (r < 2) 1 else 0)
                val snowy = s.cold && r < 6 + (noise(cx * 0.4, 211) * 5).toInt()
                p(cx, r, shade(if (snowy) SNOW[if (r < 2) 0 else if (frontLit || seam) 2 else 1] else CANVAS[tone]))
            }
            // front, with the flaps tied back around the doorway
            val door = if (r < 5) -1 else (r - 4) * 5 / 12
            for (cx in left..mid) {
                val d = abs(cx - 9)
                val c = when {
                    d <= door && lit -> if (r > 12) 0xFFFFB648.toInt() else if (d == door) 0xFFFFC860.toInt() else 0xFFFFE79A.toInt()
                    d <= door -> shade(if (r > 13) 0xFF5C4A58.toInt() else 0xFF352C44.toInt())
                    d == door + 1 && door >= 0 -> shade(CANVAS[0])
                    cx == left || cx == mid -> shade(if (s.cold && r < 9) SNOW[0] else CANVAS[3])
                    else -> shade(CANVAS[(if (frontLit) 0 else 1) + (if (r % 5 == 4) 1 else 0)])
                }
                p(cx, r, c)
            }
        }
        // poles crossing above the front
        p(8, -1, shade(WOOD[1])); p(10, -1, shade(WOOD[1])); p(7, -2, shade(WOOD[0])); p(11, -2, shade(WOOD[0]))
        for (cx in 1..29) p(cx, h + 1, Px.shadow(land[((y0 + h + 1).coerceAtMost(H - 1)) * W + (x + cx).coerceIn(0, W - 1)], 0.3f))
        // lantern light spilling out of the door
        if (lit) for (r in 1..5) for (cx in 6 - r..12 + r) if (Px.bayer(x + cx, base + r) < 0.9 - r * 0.13) tint(land, x + cx, base + r, 0xFFFFB04A.toInt(), 0.42f - r * 0.05f)
    }

    /** Log seat, ring of stones and crossed logs; the flames themselves are drawn each frame. */
    private fun firePit() {
        for (cx in -11..-6) for (r in 0..2) put(land, fireX + cx, fireY - r, shade(if (cx == -11) WOOD[0] else if (r == 2) (if (s.cold) SNOW[0] else WOOD[1]) else WOOD[1 + (2 - r)]))
        for (cx in -4..4) {
            put(land, fireX + cx, fireY, shade(ROCK[if (cx % 2 == 0) 1 else 3]))
            if (abs(cx) == 4) put(land, fireX + cx, fireY - 1, shade(ROCK[1])) else put(land, fireX + cx, fireY - 1, 0xFF2A1E22.toInt())
        }
        for (k in -3..3) { put(land, fireX + k, fireY - 2 - (k + 3) / 4, shade(WOOD[3])); put(land, fireX + k, fireY - 2 - (3 - k) / 4, shade(WOOD[2])) }
    }

    private fun tint(b: IntArray, x: Int, y: Int, c: Int, a: Float) { if (x in 0 until W && y in 0 until H) { val i = y * W + x; b[i] = Px.mix(b[i], c, a) } }

    private fun fire(o: IntArray, f: Int) {
        if (!burning) {
            // embers under the drizzle
            for (k in 0..2) if (Px.rnd(k + f / 4 * 7, 271) > 0.4) tint(o, fireX - 2 + k * 2, fireY - 1, 0xFFE8502A.toInt(), 0.8f)
            return
        }
        // light on everything around it, in stepped rings that breathe with the flames
        if (lit) {
            val reach = 21 + Px.rnd(f / 2, 272) * 3
            for (y in fireY - 20..fireY + 12) for (x in fireX - 25..fireX + 25) {
                if (x !in 0 until W || y !in 0 until H || land[y * W + x] == 0) continue
                val dx = (x - fireX).toDouble(); val dy = (y - fireY + 2) * 1.5
                val t = 1 - Math.sqrt(dx * dx + dy * dy) / reach
                val step = (t * 5 + Px.bayer(x, y) - 0.5).roundToInt().coerceIn(0, 5)
                if (step > 0) tint(o, x, y, 0xFFFF9A3C.toInt(), step * 0.075f)
            }
        }
        // tongues of flame, tallest in the middle, leaning with the wind
        for (dx in -3..3) {
            val tall = (9 - dx * dx * 0.8) * (0.62 + 0.5 * Px.rnd(dx * 13 + f * 7, 273))
            for (k in 0 until tall.toInt()) {
                val heat = k / tall + abs(dx) * 0.16
                val lean = (k * s.wind * 0.16 + sin(f * 0.9 + k * 0.7) * k * 0.07).roundToInt()
                put(o, fireX + dx + lean, fireY - 2 - k, FLAME[(heat * 4).toInt().coerceIn(0, 4)])
            }
        }
        // sparks after dark
        if (lit) for (i in 0..3) {
            val age = (f + i * 5) % 20
            if (age in 5..17) tint(o, fireX + (sin(age * 0.6 + i * 2) * 2 + age * 0.16 * s.wind).roundToInt(), fireY - 5 - age, 0xFFFFA040.toInt(), 1f - age * 0.045f)
        }
    }

    private fun paintFog(): ByteArray {
        val w = W * 2; val out = ByteArray(w * H)
        for (y in 0 until H) for (x in 0 until w) {
            // the same noise at both ends, so the bank drifts round without a seam
            val a = noise2(x * 0.045, y * 0.13, 221); val b = noise2((x - w) * 0.045, y * 0.13, 221)
            val v = a + (b - a) * (x.toDouble() / w)
            val lift = 1 - abs(y - (water + 2.0)) / (H * 0.62)
            out[y * w + x] = ((v * 0.75 + lift * 0.62) * 5 - 0.6 + (Px.bayer(x, y) - 0.5) * 0.45).roundToInt().coerceIn(0, 4).toByte()
        }
        return out
    }

    private fun particleCount() = when (kind) {
        "rain", "thunder" -> W * H / 62; "showers", "freezing" -> W * H / 95; "drizzle" -> W * H / 110
        "snow" -> W * H / 46
        else -> 0
    }

    // ================================================================ one animation frame
    /** The picture at animation step [f]. */
    fun frame(f: Int): IntArray {
        val o = skyPx.copyOf()
        drawStars(o, f)
        for (c in clouds) blit(o, c, f)
        val bolt = if (kind == "thunder") f % 41 else 99
        if (bolt < 3) lightning(o, f / 41, bolt)
        // lake under, then land over everything
        for (y in water until H) {
            val shift = if (ice) 0 else (sin(y * 1.7 + f * 0.35) * (0.4 + (y - water) * 0.09)).roundToInt()
            for (x in 0 until W) {
                val i = y * W + x
                if (land[i] == 0) o[i] = lake[y * W + (x + shift).coerceIn(0, W - 1)]
            }
        }
        for (i in land.indices) if (land[i] != 0) o[i] = land[i]
        glints(o, f)
        when (place) {
            "prairie" -> wheel(o, f)
            // aircraft warning light on the tower
            "city" -> if (lit && f % 12 < 6) { put(o, mastX, mastTop(), 0xFFFF4A48.toInt()); for ((dx, dy) in CROSS) tint(o, mastX + dx, mastTop() + dy, 0xFFFF4A48.toInt(), 0.4f) }
            "coast" -> sea(o, f)
            else -> { smoke(o, f); fire(o, f) }
        }
        if (kind in FAIR && s.day && s.season != 0) birds(o, f)
        when {
            kind == "snow" -> snow(o, f)
            wet -> rain(o, f)
            fog != null -> drawFog(o, f)
        }
        return o
    }

    private fun drawStars(o: IntArray, f: Int) {
        var i = 0
        while (i < stars.size) {
            val x = stars[i]; val y = stars[i + 1]; val c = stars[i + 2]
            val tw = Px.rnd(i, 231 + (f / 3 + i) % 5)
            o[y * W + x] = Px.mix(o[y * W + x], if (i % 4 == 0) 0xFFFFE8C8.toInt() else 0xFFE4ECFF.toInt(), when (c) { 0 -> 0.22f; 1 -> if (tw < 0.25f) 0.35f else 0.62f; else -> 1f })
            if (c == 2 && tw > 0.3f) for ((dx, dy) in CROSS) if (x + dx in 0 until W && y + dy in 0 until water) { val j = (y + dy) * W + x + dx; o[j] = Px.mix(o[j], 0xFFBFD0FF.toInt(), 0.4f) }
            i += 3
        }
    }

    private fun blit(o: IntArray, c: Sprite, f: Int) {
        val at = ((c.x + f * c.speed) % c.span).toInt()
        if (c.tile) {
            for (y in 0 until minOf(c.h, water)) for (x in 0 until W) {
                val p = c.px[y * c.w + (x + c.w - at) % c.w]
                if (p != 0) o[y * W + x] = p
            }
            return
        }
        val x0 = at - c.w - 7
        for (y in 0 until c.h) {
            val oy = c.y + y
            if (oy !in 0 until water) continue
            for (x in maxOf(0, -x0) until minOf(c.w, W - x0)) { val p = c.px[y * c.w + x]; if (p != 0) o[oy * W + x0 + x] = p }
        }
    }

    /** Sun and moonlight dancing on open water. */
    private fun glints(o: IntArray, f: Int) {
        if (ice) return
        val c = if (!s.day) 0xFFD8E0FF.toInt() else if (s.twilight > 0.3f) 0xFFFFC890.toInt() else 0xFFFFFFFF.toInt()
        for (y in water + 1 until shore + 4) for (k in 0 until 3) {
            val seed = y * 13 + k * 5 + f / 3
            val strong = body && kind != "fog"
            val x = if (strong && k < 2) (bodyX + (Px.rnd(seed, 241) - 0.5) * (5 + (y - water) * 1.6)).toInt() else (Px.rnd(seed, 242) * W).toInt()
            val len = 1 + (Px.rnd(seed, 243) * 3).toInt()
            for (j in 0 until len) if (x + j in 0 until W && y < H && land[y * W + x + j] == 0) { val i = y * W + x + j; o[i] = Px.mix(o[i], c, if (strong && k < 2) 0.55f else 0.2f) }
        }
    }

    private fun smoke(o: IntArray, f: Int) {
        val c = if (s.day) 0xFFE2E6F0.toInt() else 0xFF8088A8.toInt()
        val lean = 0.12 + 0.34 * s.wind
        for (k in 0 until 9) {
            val age = k + (f % 4) / 4.0
            val x = fireX + (age * age * 0.12 * (lean * 4) + sin(age * 0.9 + 0.4) * 0.9).toInt()
            val y = fireY - (if (burning) 10 else 3) - (age * (2.0 - lean * 0.8)).toInt()
            val r = if (age < 2) 0 else if (age < 6) 1 else 2
            for (dy in 0..r) for (dx in 0..r) if (x + dx in 0 until W && y - dy in 0 until H) { val i = (y - dy) * W + x + dx; o[i] = Px.mix(o[i], c, (0.62f - age.toFloat() * 0.062f).coerceAtLeast(0f)) }
        }
    }

    private fun birds(o: IntArray, f: Int) {
        val c = shade(0xFF2A3048.toInt())
        for (i in 0 until 4) {
            val x = ((f * 0.32 + 30 + i * 6) % (W + 160)).toInt() - 12
            val y = (water * 0.42 + abs(i - 1) * 3 + sin((f + i * 9) * 0.07) * 1.5).toInt()
            val up = (f / 2 + i) % 4 < 2
            for ((dx, dy) in if (up) WING_UP else WING_DOWN) if (x + dx in 0 until W && y + dy in 0 until water) o[(y + dy) * W + x + dx] = c
        }
    }

    private fun rain(o: IntArray, f: Int) {
        val slant = 0.14f + 0.2f * s.wind
        val ice = kind == "freezing"
        val c = if (ice) 0xFFE6FBFF.toInt() else 0xFFBFE2FF.toInt()
        val n = drops.size / 3
        val H2 = H + 8
        for (i in 0 until n) {
            // two depths: a fine far curtain and longer, brighter drops close by
            val near = i % 3 == 0
            val len = if (kind == "drizzle") 2 else if (near) 5 else 3
            // whole-number falls that divide the height evenly keep the 4-frame widget loop smooth too
            val y0 = ((drops[i * 3] * H2 + f * (if (kind == "drizzle") 2.5f else if (near) 7f else 5f)) % H2).toInt() - 6
            val x0 = (drops[i * 3 + 1] * (W + H * slant)).toInt()
            for (k in 0 until len) {
                val y = y0 + k; val x = (x0 - y * slant).toInt()
                if (x in 0 until W && y in 0 until H) { val j = y * W + x; o[j] = Px.mix(o[j], c, (if (near) 0.5f else 0.26f) * (0.45f + 0.55f * k / len)) }
            }
        }
        // rings on the lake and splashes on the ground
        for (i in 0 until W / 5) {
            val phase = (f + i * 3) % 6
            val x = (Px.rnd(i + (f + i * 3) / 6 * 37, 251) * W).toInt(); val y = water + 2 + (Px.rnd(i + (f + i * 3) / 6 * 41, 252) * (H - water - 3)).toInt()
            if (phase > 2 || y !in 0 until H) continue
            if (land[y * W + x] == 0) {
                for (dx in intArrayOf(-phase - 1, phase + 1)) if (x + dx in 0 until W) { val j = y * W + x + dx; o[j] = Px.mix(o[j], c, 0.5f - phase * 0.13f) }
            } else if (phase < 2) for (dx in intArrayOf(-1, 1)) if (x + dx * (phase + 1) in 0 until W && y - 1 >= 0) { val j = (y - phase) * W + x + dx * (phase + 1); o[j] = Px.mix(o[j], c, 0.45f) }
        }
    }

    private fun snow(o: IntArray, f: Int) {
        val n = drops.size / 3
        for (i in 0 until n) {
            // three depths: dust far off, flakes, and big soft ones near the glass
            val z = if (i % 9 == 0) 2 else if (i % 3 == 0) 1 else 0
            val v = 0.45f + z * 0.5f
            val y = ((drops[i * 3] * (H + 3) + f * v) % (H + 3)).toInt() - 2
            val drift = f * (0.06f + 0.34f * s.wind) * (0.5f + z * 0.5f)
            val x = (((drops[i * 3 + 1] * W + drift + sin(f * 0.11f + drops[i * 3 + 2] * 7) * (1 + z)) % W + W) % W).toInt()
            fun dot(dx: Int, dy: Int, a: Float) { if (x + dx in 0 until W && y + dy in 0 until H) { val j = (y + dy) * W + x + dx; o[j] = Px.mix(o[j], 0xFFFFFFFF.toInt(), a) } }
            if (z == 0) dot(0, 0, 0.5f) else if (z == 1) dot(0, 0, 0.92f)
            else { dot(0, 0, 1f); dot(1, 0, 0.8f); dot(0, 1, 0.8f); dot(1, 1, 0.5f); dot(-1, 0, 0.3f); dot(0, -1, 0.3f) }
        }
    }

    private fun drawFog(o: IntArray, f: Int) {
        val w = W * 2
        val c = if (s.day) Px.mix(0xFFDCE1EC.toInt(), 0xFFF0B8A0.toInt(), s.twilight * 0.4f) else 0xFF5A6488.toInt()
        val at = (f * 0.18).toInt() % w
        for (y in 0 until H) for (x in 0 until W) {
            val v = fog!![y * w + (x + at) % w]
            if (v > 0) { val i = y * W + x; o[i] = Px.mix(o[i], c, v * 0.185f) }
        }
    }

    /** A forked bolt that lights up the clouds around it (the ground stays calm, so it never strobes the screen). */
    private fun lightning(o: IntArray, strike: Int, age: Int) {
        val x0 = W * (0.12 + Px.rnd(strike, 261) * 0.4)
        val power = floatArrayOf(0.62f, 0.3f, 0.14f)[age]
        for (y in 0 until water) for (x in 0 until W) {
            val d = 1 - (abs(x - x0) / (W * 0.4)).coerceAtMost(1.0).toFloat()
            if (d > 0) { val i = y * W + x; o[i] = Px.mix(o[i], 0xFFD6C8FF.toInt(), power * d * d * (1 - 0.4f * y / water)) }
        }
        if (age == 2) return
        fun fork(sx: Double, sy: Int, end: Int, lean: Double, seed: Int, main: Boolean) {
            var x = sx; var dir = lean
            for (y in sy until end) {
                if ((y - sy) % 4 == 0) dir = lean + (Px.rnd(seed + y, 262) - 0.5) * 2.6
                x += dir
                val i = x.toInt()
                if (y !in 0 until water || i !in 1 until W - 2) return
                o[y * W + i] = 0xFFFFFFFF.toInt()
                if (main) { o[y * W + i + 1] = 0xFFF4E8FF.toInt(); o[y * W + i - 1] = Px.mix(o[y * W + i - 1], 0xFFB49CFF.toInt(), 0.6f) }
                if (main && (y - sy) % 11 == 7) fork(x, y, minOf(end, y + 10), if (Px.rnd(seed + y, 263) > 0.5f) 0.9 else -0.9, seed + y * 3, false)
            }
        }
        fork(x0, (water * 0.3).toInt(), water, 0.0, strike * 71, true)
    }

    private companion object {
        val OVERCAST = setOf("cloudy", "rain", "drizzle", "freezing", "thunder", "snow")
        val WET = setOf("rain", "drizzle", "freezing", "thunder", "showers")
        val FAIR = setOf("clear", "mostly", "partly")
        val CROSS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
        val WING_UP = listOf(-2 to -1, -1 to 0, 0 to 0, 1 to 0, 2 to -1)
        val WING_DOWN = listOf(-2 to 1, -1 to 0, 0 to 0, 1 to 0, 2 to 1)
        /** dx, dy, tone */
        val STONE = listOf(Triple(0, -1, 0), Triple(1, -1, 0), Triple(-1, 0, 1), Triple(0, 0, 1), Triple(1, 0, 2), Triple(2, 0, 3), Triple(-1, 1, 3), Triple(0, 1, 3), Triple(1, 1, 3), Triple(2, 1, 3))

        // sky ramps run from the top of the sky to the horizon
        val SKY_CLEAR = Px.hexes(0xFF1D4AA8, 0xFF2660C4, 0xFF3A7CD8, 0xFF5A9CE8, 0xFF86BEF2, 0xFFB4DCF6, 0xFFDDF0F4)
        val SKY_PARTLY = Px.hexes(0xFF2C549E, 0xFF3A6AB6, 0xFF5284CA, 0xFF74A2DA, 0xFF9CC0E6, 0xFFC2DAEE, 0xFFE2EDF0)
        val SKY_GREY = Px.hexes(0xFF4C566E, 0xFF59647E, 0xFF69758F, 0xFF7C889F, 0xFF929DB0, 0xFFA9B2C0, 0xFFBFC6CE)
        val SKY_SNOW = Px.hexes(0xFF6E7C98, 0xFF7F8DA8, 0xFF919FB8, 0xFFA5B2C8, 0xFFBAC6D8, 0xFFCFD9E6, 0xFFE2E9F0)
        val SKY_STORM = Px.hexes(0xFF1E1A32, 0xFF282442, 0xFF343052, 0xFF423E64, 0xFF545076, 0xFF6A6688, 0xFF86829C)
        val SKY_NIGHT = Px.hexes(0xFF060A20, 0xFF0A1030, 0xFF101A42, 0xFF182654, 0xFF223466, 0xFF304678, 0xFF425C88)
        val SKY_NIGHT_GREY = Px.hexes(0xFF0E1222, 0xFF13182C, 0xFF1A2038, 0xFF222A44, 0xFF2C3552, 0xFF384260, 0xFF46506C)
        val SKY_DUSK = Px.hexes(0xFF2C3A86, 0xFF50489A, 0xFF7E58A2, 0xFFB46A9C, 0xFFE28488, 0xFFF8A872, 0xFFFFD284)
        val SKY_AFTERGLOW = Px.hexes(0xFF101842, 0xFF1E2458, 0xFF36306E, 0xFF583E7E, 0xFF884E82, 0xFFBA6676, 0xFFE08A6A)

        val SUN = Px.hexes(0xFFFFFFF0, 0xFFFFF4B0, 0xFFFFDC62, 0xFFFFBC38)
        val MOON = Px.hexes(0xFFFFFFFF, 0xFFF0ECFF, 0xFFCFC8EE, 0xFFA8A0D4)

        // cloud ramps run from sunlit to deepest shade
        val CLOUD_FAIR = Px.hexes(0xFFFFFFFF, 0xFFF4F7FD, 0xFFDEE6F4, 0xFFBFCCE6, 0xFF9DAFD4, 0xFF8295C0)
        val CLOUD_SHOWER = Px.hexes(0xFFF6F8FC, 0xFFD8DEEA, 0xFFB2BCD0, 0xFF8E9AB4, 0xFF717D9A, 0xFF5A6684)
        val CLOUD_GREY = Px.hexes(0xFFC6CCD8, 0xFFADB5C6, 0xFF949EB2, 0xFF7C879E, 0xFF68738C, 0xFF56607A)
        val CLOUD_SNOW = Px.hexes(0xFFEEF2F8, 0xFFD9E0EB, 0xFFC1CBDB, 0xFFA8B4C9, 0xFF919EB7, 0xFF7C8AA6)
        val CLOUD_STORM = Px.hexes(0xFF8E88A8, 0xFF6E688C, 0xFF544F72, 0xFF403B5C, 0xFF302B48, 0xFF221E36)
        val CLOUD_DUSK = Px.hexes(0xFFFFF0C8, 0xFFFFCFA0, 0xFFF8A08C, 0xFFD07A92, 0xFF96639A, 0xFF66508E)

        val ROCK = Px.hexes(0xFFA9A6B8, 0xFF858299, 0xFF615F7E, 0xFF464664)
        val SNOWCAP = Px.hexes(0xFFFFFFFF, 0xFFE8EFFC, 0xFFB2C3E8, 0xFF8CA0D2)
        val PINE = Px.hexes(0xFF6C9A58, 0xFF42774E, 0xFF285843, 0xFF183C36)
        val ASPEN_GREEN = Px.hexes(0xFFC4DC70, 0xFF94C054, 0xFF649A46, 0xFF42763E)
        val ASPEN_GOLD = Px.hexes(0xFFFFEE8A, 0xFFFBC846, 0xFFE69A30, 0xFFB46A2C)
        val BARK = Px.hexes(0xFFEDE8DC, 0xFFB8B0AC)
        val GRASS = Px.hexes(0xFFA6CC5C, 0xFF7DB04E, 0xFF5C9246, 0xFF42743E, 0xFF305A38)
        val GRASS_SPRING = Px.hexes(0xFFB0BE66, 0xFF92A656, 0xFF728A4A, 0xFF566E40, 0xFF40563A)
        val GRASS_AUTUMN = Px.hexes(0xFFE2C466, 0xFFC4A04E, 0xFF9E803F, 0xFF786434, 0xFF584E30)
        val SNOW = Px.hexes(0xFFFFFFFF, 0xFFEFF5FE, 0xFFD3E0F6, 0xFFB0C4E8, 0xFF93ABD8)
        val WOOD = Px.hexes(0xFFC88A54, 0xFFA46A3E, 0xFF7C4C30, 0xFF553226, 0xFF3A221E)
        val SAND = Px.hexes(0xFFF6E2AE, 0xFFE8CC90, 0xFFD2B078, 0xFFB08E64, 0xFF8C7058)
        val CANOLA = Px.hexes(0xFFFFF07A, 0xFFF8DC4A, 0xFFE4C03A, 0xFF9CA03C)
        val WHEAT = Px.hexes(0xFFF6DC8A, 0xFFE2BE62, 0xFFC69C4A, 0xFF94703A)
        val STUBBLE = Px.hexes(0xFFE6CC84, 0xFFD0AE66, 0xFFB08E52, 0xFF846A42)
        val SOIL = Px.hexes(0xFFA07C5C, 0xFF876448, 0xFF6E4E3C, 0xFF523A32)
        val BARN = Px.hexes(0xFFD8544A, 0xFFB43C40, 0xFF8C2C3A, 0xFF641F32, 0xFF4A1A2C)
        val TRIM = Px.hexes(0xFFFFFFFF, 0xFFDCE2EE, 0xFFB0BAD0)
        val SHINGLE = Px.hexes(0xFF8C8CA0, 0xFF6C6C84, 0xFF54546C, 0xFF3C3C54)
        val STEEL = Px.hexes(0xFFE2E8F0, 0xFFB8C2D0, 0xFF8C98AC, 0xFF647086)
        val ELEVATOR = Px.hexes(0xFFC2664A, 0xFF90443C)
        val CONCRETE = Px.hexes(0xFFD2D4DC, 0xFFACB0BE, 0xFF868CA0, 0xFF4C5268)
        val PAVING = Px.hexes(0xFFDCD2C0, 0xFFC2B6A6, 0xFFA89C92, 0xFF80767A)
        /** Each tower: roof edge, sunny wall, shaded wall, window. */
        val TOWERS = listOf(
            Px.hexes(0xFFB4D4EA, 0xFF7CA6CA, 0xFF587EA8, 0xFF3C5C88), Px.hexes(0xFFE2DCD2, 0xFFC0B8B0, 0xFF948E94, 0xFF5E6078),
            Px.hexes(0xFFD8A488, 0xFFB47C68, 0xFF885A58, 0xFF543C4C), Px.hexes(0xFFA2B0C4, 0xFF74849E, 0xFF546480, 0xFF38445E),
            Px.hexes(0xFFA6D8D4, 0xFF6CAAB0, 0xFF4A828E, 0xFF305C70),
        )
        val CANVAS = Px.hexes(0xFFFFB85C, 0xFFEE8A3C, 0xFFCC6434, 0xFF9A4434, 0xFF70303A)
        val ROPE = 0xFFD8CCB0.toInt()
        val FLAME = Px.hexes(0xFFFFFBD0, 0xFFFFE266, 0xFFFFAE34, 0xFFF46A28, 0xFFC83A2C)
        val FLOWERS = Px.hexes(0xFFF8E060, 0xFFF07AA0, 0xFFFFFFFF, 0xFFB48CF0, 0xFFF89048)
    }
}
