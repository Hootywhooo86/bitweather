package com.hootywhooo86.bitweather.pixel

import com.hootywhooo86.bitweather.data.Derive
import com.hootywhooo86.bitweather.data.Weather
import org.junit.Test
import java.io.File

class BenchTest {
    private fun ms(n: Int, f: (Int) -> Unit): Double {
        repeat(n) { f(it) }
        val t = System.nanoTime(); repeat(n) { f(it) }
        return (System.nanoTime() - t) / 1e6 / n
    }
    @Test fun bench() {
        val o = StringBuilder()
        for (k in listOf("clear", "rain", "snow", "fog"))
            o.appendLine("scene $k 128x72: %.2f ms/frame".format(ms(60) { SceneArt.render(128, 72, SceneArt.Spec(k, true, .4, 0f, true, .3), it) }))
        val w = Weather(javaClass.classLoader!!.getResource("forecast.json")!!.readText())
        o.appendLine("i0+d0 lookup: %.4f ms".format(ms(200) { w.i0(); w.d0() }))
        o.appendLine("days+hours+alerts: %.4f ms".format(ms(200) { Derive.days(w); Derive.hoursAhead(w, 24); Derive.customAlerts(w) }))
        File("build/bench.txt").writeText(o.toString())
    }
}
