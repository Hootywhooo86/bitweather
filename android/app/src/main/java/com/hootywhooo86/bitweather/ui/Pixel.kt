package com.hootywhooo86.bitweather.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hootywhooo86.bitweather.pixel.PixelGlyphs
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/** Rounded corners drawn as pixel staircases. */
class PixelShape(private val step: Dp, private val steps: Int) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val u = with(density) { step.toPx() }
        val n = steps
        val tl = buildList {
            for (k in 0 until n) { add(k to n - k); add(k + 1 to n - k) }
            add(n to 0)
        }
        val w = size.width; val h = size.height
        val p = Path()
        fun pt(x: Float, y: Float, first: Boolean) = if (first) p.moveTo(x, y) else p.lineTo(x, y)
        tl.forEachIndexed { i, (x, y) -> pt(x * u, y * u, i == 0) }
        tl.reversed().forEach { (x, y) -> pt(w - x * u, y * u, false) }
        tl.forEach { (x, y) -> pt(w - x * u, h - y * u, false) }
        tl.reversed().forEach { (x, y) -> pt(x * u, h - y * u, false) }
        p.close()
        return Outline.Generic(p)
    }
}

/** Pixel staircase roughly matching a corner radius. */
fun pixelShape(radius: Dp): Shape {
    // small 2dp steps: smooth-looking rounded corners that are still made of pixels
    val steps = (radius.value / 2.5f).toInt().coerceIn(1, 6)
    return PixelShape(radius / steps / 1.6f, steps)
}

@Composable
fun Glyph(name: String, size: Dp, color: Color, modifier: Modifier = Modifier) {
    val g = PixelGlyphs.of(name) ?: return
    Canvas(modifier.size(size)) {
        val u = floor(minOf(this.size.width / g.w, this.size.height / g.h))
        val ox = floor((this.size.width - u * g.w) / 2); val oy = floor((this.size.height - u * g.h) / 2)
        for (y in 0 until g.h) for (x in 0 until g.w) if (g.on[y * g.w + x]) {
            drawRect(color, Offset(ox + x * u, oy + y * u), Size(u, u))
        }
    }
}

/** Big temperature with a pixel degree ring hugging the digits. */
@Composable
fun BigTemp(text: String, size: androidx.compose.ui.unit.TextUnit, color: Color = Color.White, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(modifier) {
        T(text.removeSuffix("°"), size, color, shadow = true)
        Glyph("degree", (size.value * 0.3f).dp, color, Modifier.padding(start = (size.value * 0.08f).dp, top = (size.value * 0.25f).dp))
    }
}

/**
 * The living landscape. Frames are painted on a background thread into one of two bitmaps, then flipped in while
 * drawing: the screen never waits for the art and nothing recomposes.
 */
@Composable
fun SceneView(spec: com.hootywhooo86.bitweather.pixel.SceneArt.Spec, modifier: Modifier = Modifier) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        // about 128 art pixels across, each drawn as exactly k x k screen pixels
        val wPx = with(density) { maxWidth.toPx() }; val hPx = with(density) { maxHeight.toPx() }
        val k = maxOf(1, kotlin.math.round(wPx / 128f).toInt())
        val w = kotlin.math.ceil(wPx / k).toInt(); val h = kotlin.math.ceil(hPx / k).toInt()
        val pages = remember(w, h) { List(2) { android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888) } }
        val images = remember(pages) { pages.map { it.asImageBitmap() } }
        val shown = remember(pages) { androidx.compose.runtime.mutableIntStateOf(-1) }
        if (animateFx) androidx.compose.runtime.LaunchedEffect(spec, pages) {
            androidx.compose.runtime.snapshotFlow { AppModel.frame }.conflate().collect { f ->
                val next = shown.intValue + 1
                withContext(kotlinx.coroutines.Dispatchers.Default) {
                    pages[next % 2].setPixels(com.hootywhooo86.bitweather.pixel.SceneArt.render(w, h, spec, f), 0, w, 0, 0, w, h)
                }
                shown.intValue = next
            }
        } else remember(spec, pages) {
            pages[0].setPixels(com.hootywhooo86.bitweather.pixel.SceneArt.render(w, h, spec, 4), 0, w, 0, 0, w, h); shown.intValue = 0
        }
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            val i = shown.intValue
            if (i >= 0) drawImage(images[i % 2], dstSize = androidx.compose.ui.unit.IntSize(w * k, h * k), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
        }
    }
}

private fun rnd(i: Int, salt: Int): Float {
    val v = sin((i * 12.9898 + salt * 78.233)) * 43758.5453
    return (v - floor(v)).toFloat()
}

/** Off in screenshot tests so the endless animation doesn't stall rendering. */
var animateFx = true

// ---------------------------------------------------------------- animation helpers

/** 0→1 when first shown (and again when [key] changes), so bars, gauges and arcs sweep in. Instant in tests. */
@Composable
fun rememberReveal(key: Any? = Unit, millis: Int = 700): Float {
    if (!animateFx) return 1f
    val a = remember(key) { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(key) { a.animateTo(1f, tween(millis, easing = LinearEasing)) }
    // stepped, so it moves in chunky pixel increments rather than smoothly
    return floor(a.value * 12f) / 12f
}

/** Arcade-style number that ticks up/down to [target] one step at a time. */
@Composable
fun rollingInt(target: Int): Int {
    if (!animateFx) return target
    val shown = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(target) {
        val steps = kotlin.math.abs(target - shown.intValue).coerceAtLeast(1)
        val pause = (600L / steps).coerceIn(15L, 70L)
        while (shown.intValue != target) {
            shown.intValue += if (target > shown.intValue) 1 else -1
            kotlinx.coroutines.delay(pause)
        }
    }
    return shown.intValue
}

/** Big temperature that rolls up like a score counter. */
@Composable
fun RollingTemp(celsius: Double, size: androidx.compose.ui.unit.TextUnit, color: Color = Color.White, modifier: Modifier = Modifier) {
    if (celsius.isNaN()) { BigTemp("--°", size, color, modifier); return }
    val unit = com.hootywhooo86.bitweather.data.Fmt.t(celsius).removeSuffix("°").toIntOrNull()
    if (unit == null) { BigTemp(com.hootywhooo86.bitweather.data.Fmt.t(celsius), size, color, modifier); return }
    BigTemp("${rollingInt(unit)}°", size, color, modifier)
}

/** Screen change / place swipe: the new screen dissolves in block by block. */
@Composable
fun PixelWipe(key: Any, modifier: Modifier = Modifier) {
    if (!animateFx) return
    val p = remember { androidx.compose.animation.core.Animatable(0f) }
    val first = remember { booleanArrayOf(true) } // no wipe when the app first opens
    androidx.compose.runtime.LaunchedEffect(key) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        p.snapTo(1f); p.animateTo(0f, tween(320, easing = LinearEasing))
    }
    if (p.value <= 0f) return
    Canvas(modifier) {
        val b = 18.dp.toPx()
        val cols = (size.width / b).toInt() + 1; val rows = (size.height / b).toInt() + 1
        for (y in 0 until rows) for (x in 0 until cols) {
            if (rnd(x * 131 + y, 11) < p.value) drawRect(C.bg, Offset(x * b, y * b), Size(b + 1, b + 1))
        }
    }
}

/** Retro loading bar: a block bouncing along while weather refreshes. */
@Composable
fun PixelLoadingBar(modifier: Modifier = Modifier) = Canvas(modifier.height(6.dp)) {
    val n = 24
    val pos = AppModel.frame % (2 * n - 2)
    val head = if (pos < n) pos else 2 * n - 2 - pos
    val cell = size.width / n
    for (i in 0 until n) {
        val d = kotlin.math.abs(i - head)
        drawRect(if (d == 0) C.orange else if (d == 1) C.purple else C.edge, Offset(i * cell, 0f), Size(cell - 2.dp.toPx(), size.height))
    }
}
