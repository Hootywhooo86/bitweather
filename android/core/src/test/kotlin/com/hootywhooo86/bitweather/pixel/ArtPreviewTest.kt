package com.hootywhooo86.bitweather.pixel

import com.hootywhooo86.bitweather.data.Landscape
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Renders the pixel art to build/art-previews for review (icons at 32x32, scenes at 128 wide), scaled up crisply. */
class ArtPreviewTest {
    private val out = File("build/art-previews").apply { mkdirs() }

    private fun png(name: String, w: Int, h: Int, px: IntArray, scale: Int, bg: Int = 0xFF1A1A2E.toInt()) {
        val img = BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until h * scale) for (x in 0 until w * scale) {
            val c = px[(y / scale) * w + x / scale]
            img.setRGB(x, y, if ((c ushr 24) == 0) bg else c)
        }
        ImageIO.write(img, "png", File(out, "$name.png"))
    }

    @Test
    fun icons() {
        val kinds = listOf("clear", "mostly", "partly", "cloudy", "fog", "drizzle", "rain", "freezing", "showers", "snow", "thunder")
        val cols = 8; val s = IconArt.SIZE; val gap = 4
        val W = cols * (s + gap) + gap; val H = kinds.size * (s + gap) + gap
        val sheet = IntArray(W * H) { 0xFF1A1A2E.toInt() }
        kinds.forEachIndexed { r, k ->
            for (night in 0..1) for (f in 0 until 4) {
                val g = IconArt.icon(k, night == 0, f)
                val ox = gap + (night * 4 + f) * (s + gap); val oy = gap + r * (s + gap)
                for (y in 0 until s) for (x in 0 until s) { val c = g[y * s + x]; if ((c ushr 24) != 0) sheet[(oy + y) * W + ox + x] = c }
            }
        }
        png("icons", W, H, sheet, 4)
    }

    @Test
    fun scenes() {
        fun sp(k: String, day: Boolean, arc: Double, tw: Float = 0f, cold: Boolean = false, moon: Double = 0.3, wind: Int = 0, season: Int = 2) = SceneArt.Spec(k, day, arc, tw, cold, moon, wind, season)
        val specs = listOf(
            "clear-summer" to sp("clear", true, 0.4), "partly-autumn" to sp("partly", true, 0.65, season = 3),
            "clear-winter" to sp("clear", true, 0.3, cold = true, season = 0), "mostly-dawn" to sp("mostly", true, 0.04, 0.85f, season = 1),
            "partly-dusk" to sp("partly", true, 0.97, 0.9f), "winter-dusk" to sp("mostly", true, 0.95, 0.75f, true, season = 0),
            "snow" to sp("snow", true, 0.3, cold = true, season = 0), "snow-night" to sp("snow", false, 0.3, cold = true, season = 0, wind = 2),
            "rain" to sp("rain", true, 0.6, wind = 1), "showers" to sp("showers", true, 0.35), "thunder" to sp("thunder", true, 0.5, wind = 2),
            "fog" to sp("fog", true, 0.2, season = 3), "clear-night" to sp("clear", false, 0.3, moon = 0.42), "winter-night" to sp("mostly", false, 0.62, cold = true, moon = 0.15, season = 0),
            "cloudy" to sp("cloudy", true, 0.5), "afterglow" to SceneArt.Spec("mostly", false, 0.35, 0.7f, false, 0.2, 0, 2, true),
            "new-moon" to sp("clear", false, -1.0, cold = true, season = 0),
        )
        for ((name, spec) in specs) png("scene-$name", 128, 72, SceneArt.render(128, 72, spec, 41), 4)
        for ((name, spec) in specs.filter { it.first in setOf("clear-summer", "clear-winter", "clear-night") }) png("tall-$name", 128, 124, SceneArt.render(128, 124, spec, 4), 4)
        for (land in listOf("prairie", "city", "coast", "city+peaks", "coast+peaks")) for ((name, spec) in specs)
            png("$land-$name", 128, 72, SceneArt.render(128, 72, spec.copy(land = Landscape.parse(land)), 41), 4)
        for (land in listOf("prairie", "city", "coast")) png("tall-$land", 128, 124, SceneArt.render(128, 124, specs[1].second.copy(land = Landscape.parse(land)), 4), 4)
        png("short-partly-autumn", 128, 56, SceneArt.render(128, 56, specs[1].second, 4), 4)
    }
}
