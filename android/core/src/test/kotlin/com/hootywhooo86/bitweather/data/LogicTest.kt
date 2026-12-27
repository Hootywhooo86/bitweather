package com.hootywhooo86.bitweather.data

import com.hootywhooo86.bitweather.pixel.SceneArt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun warning(until: String) = Alert("warning", "Snowfall warning", "Snowfall warning in effect", "text", until)

    @Test
    fun anExtendedWarningNotifiesOnce() {
        val seen = LinkedHashSet<String>()
        assertEquals(1, Alert.takeNew(listOf(warning("2026-12-27T06:00Z")), seen).size)
        assertEquals("re-issued with a later end time", 0, Alert.takeNew(listOf(warning("2026-12-27T18:00Z")), seen).size)
        assertEquals("it ended", 0, Alert.takeNew(emptyList(), seen).size)
        assertEquals("a new one next week", 1, Alert.takeNew(listOf(warning("2027-01-03T06:00Z")), seen).size)
    }

    @Test
    fun customAlertsAreNotForgottenBetweenChecks() {
        val seen = linkedSetOf("cold-20.02026-12-27")
        Alert.takeNew(emptyList(), seen)
        assertTrue("cold-20.02026-12-27" in seen)
    }

    @Test
    fun hourAndDayLookup() {
        val now = System.currentTimeMillis() / 3600_000 * 3600_000
        fun iso(ms: Long) = java.time.Instant.ofEpochMilli(ms).toString().take(16)
        val hours = (-3..5).joinToString(",") { "\"${iso(now + it * 3600_000L)}\"" }
        val days = (-1..3).joinToString(",") { "\"${iso(now + it * 86400_000L).take(10)}\"" }
        val w = Weather("""{"utc_offset_seconds":0,"hourly":{"time":[$hours]},"daily":{"time":[$days]}}""")
        assertEquals(3, w.i0()); assertEquals(1, w.d0())
        assertEquals("no data must not crash", 0, Weather("{}").i0())
    }

    @Test
    fun stillPartsOfTheSceneAreCachedAndFramesMove() {
        val s = SceneArt.Spec("snow", true, 0.4, 0f, true, 0.3)
        assertTrue(SceneArt.scene(128, 72, s) === SceneArt.scene(128, 72, s.copy()))
        assertArrayEquals(SceneArt.render(128, 72, s, 7), SceneArt.render(128, 72, s, 7))
        assertFalse(SceneArt.render(128, 72, s, 7).contentEquals(SceneArt.render(128, 72, s, 8)))
    }

    /** Shapes and populations measured from the live elevation and town data. */
    @Test
    fun landscapeMatchesRealPlaces() {
        fun place(here: Double, highest: Double, seaPoints: Int, people: Int): String {
            val g = MutableList(41) { here }
            for (i in 1..seaPoints) g[i] = 0.0
            g[40] = highest
            return Landscape.classify(g, people).toString()
        }
        assertEquals("Edson", "mountains+peaks", place(920.0, 1448.0, 0, 7_975))
        assertEquals("Banff", "mountains+peaks", place(1389.0, 2682.0, 0, 8_305))
        assertEquals("Swift Current", "prairie", place(750.0, 915.0, 0, 16_604))
        assertEquals("Regina", "city", place(580.0, 746.0, 0, 226_404))
        assertEquals("Vancouver", "city+peaks", place(40.0, 2190.0, 7, 662_248))
        assertEquals("Miami Beach", "coast", place(6.0, 29.0, 14, 92_312))
        assertEquals("not looked up yet", Landscape.DEFAULT, Landscape.parse(""))
        assertEquals(Landscape("city", true), Landscape.parse(Landscape("city", true).toString()))
    }

    /** Every kind of weather at every widget shape, day and night, including the extremes. */
    @Test
    fun scenesNeverCrash() {
        for (k in listOf("clear", "mostly", "partly", "cloudy", "fog", "drizzle", "rain", "freezing", "showers", "snow", "thunder"))
            for ((w, h) in listOf(128 to 72, 128 to 40, 96 to 160, 146 to 60, 60 to 30, 160 to 160)) for (season in 0..3)
                for ((day, arc) in listOf(true to 0.0, true to 1.0, false to -1.0, false to 0.5)) for (land in listOf("mountains", "prairie", "city+peaks", "coast"))
                    SceneArt.render(w, h, SceneArt.Spec(k, day, arc, 1f, season == 0, 0.5, season, season, land = Landscape.parse(land)), 41 * season + 1)
    }
}
