package com.hootywhooo86.bitweather.data

import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the country around a place looks like, so the scene matches where you are.
 * [kind] is mountains, prairie, city or coast; [peaks] means high mountains stand on the horizon.
 */
data class Landscape(val kind: String, val peaks: Boolean) {
    /** Compact form kept with the saved forecast. */
    override fun toString() = if (peaks) "$kind+peaks" else kind

    companion object {
        val DEFAULT = Landscape("mountains", true)
        private val KINDS = setOf("mountains", "prairie", "city", "coast")

        fun parse(s: String): Landscape {
            val kind = s.substringBefore('+')
            return if (kind in KINDS) Landscape(kind, s.endsWith("+peaks")) else DEFAULT
        }

        private val RINGS_KM = doubleArrayOf(4.0, 12.0, 25.0, 45.0, 70.0)
        private const val BEARINGS = 8
        private const val CITY_PEOPLE = 100_000

        /**
         * Decide from [ground] heights in metres (the place itself, then 8 bearings for each ring going outward)
         * and the town's [population].
         */
        fun classify(ground: List<Double>, population: Int): Landscape {
            val rise = ground.max() - ground.first()
            // the height model puts the sea at exactly zero; look within 12 km
            val sea = ground.subList(1, 1 + 2 * BEARINGS).count { it <= 0.0 }
            val kind = when {
                population >= CITY_PEOPLE -> "city"
                sea >= 3 -> "coast"
                rise >= 350 -> "mountains"
                else -> "prairie"
            }
            return Landscape(kind, rise >= 800 || kind == "mountains")
        }

        /** Look up terrain and town size around [p]. Null when offline or busy; the next refresh tries again. */
        fun lookup(p: Place): Landscape? = runCatching {
            val lat = ArrayList<Double>(); val lon = ArrayList<Double>()
            lat += p.lat; lon += p.lon
            for (km in RINGS_KM) for (k in 0 until BEARINGS) {
                val a = 2 * PI * k / BEARINGS
                lat += (p.lat + km / 111.2 * cos(a)).coerceIn(-89.9, 89.9)
                val x = p.lon + km / 111.2 * sin(a) / cos(Math.toRadians(p.lat)).coerceAtLeast(0.05)
                lon += (x + 540) % 360 - 180
            }
            fun list(v: List<Double>) = v.joinToString(",") { String.format(Locale.US, "%.4f", it) }
            val e = JSONObject(Api.get("https://api.open-meteo.com/v1/elevation?latitude=${list(lat)}&longitude=${list(lon)}", 10000)).getJSONArray("elevation")
            classify(List(e.length()) { e.getDouble(it) }, population(p))
        }.getOrNull()

        private fun population(p: Place): Int {
            val j = JSONObject(Api.get("https://geocoding-api.open-meteo.com/v1/search?count=10&name=" + URLEncoder.encode(p.name, "UTF-8"), 8000))
            val a = j.optJSONArray("results") ?: return 0
            return (0 until a.length()).map { a.getJSONObject(it) }
                .filter { abs(it.optDouble("latitude") - p.lat) < 0.25 && abs(it.optDouble("longitude") - p.lon) < 0.35 }
                .maxOfOrNull { it.optInt("population") } ?: 0
        }
    }
}
