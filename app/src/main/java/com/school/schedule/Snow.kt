package com.school.schedule

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import kotlin.math.sin
import kotlin.random.Random

private class Flake(val x: Float, val y: Float, val radius: Float, val speed: Float, val phase: Float)

/** Falling snow drawn above the screen; it does not intercept touches. */
@Composable
fun Snowfall(color: Color, modifier: Modifier = Modifier) {
    val flakes = remember {
        List(60) {
            Flake(Random.nextFloat(), Random.nextFloat(), 1.2f + Random.nextFloat() * 2.3f,
                0.03f + Random.nextFloat() * 0.06f, Random.nextFloat() * 6.28f)
        }
    }
    var seconds by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { seconds = (it - start) / 1_000_000_000f }
    }
    Canvas(modifier) {
        for (f in flakes) {
            val y = (f.y + seconds * f.speed) % 1f
            val x = f.x * size.width + sin(seconds + f.phase) * 12f * density
            drawCircle(color, f.radius * density, Offset(x, y * size.height))
        }
    }
}
