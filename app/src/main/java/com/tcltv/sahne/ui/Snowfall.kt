package com.tcltv.sahne.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tcltv.sahne.data.Snowfall
import java.time.LocalDate
import java.time.Month
import kotlin.math.sin
import kotlin.random.Random

/** Whether snow falls today: Automatic means from the start of December to mid-January. */
fun Snowfall.isActive(today: LocalDate = LocalDate.now()): Boolean = when (this) {
    Snowfall.ON -> true
    Snowfall.OFF -> false
    Snowfall.AUTO -> today.month == Month.DECEMBER || (today.month == Month.JANUARY && today.dayOfMonth <= AUTO_LAST_JANUARY_DAY)
}

/**
 * Soft snow drifting down behind the home screen's cards. It draws in a layer of its own, so a new frame repaints only
 * the flakes and not the glass around them, runs about thirty times a second, and stops while the screen is hidden.
 */
@Composable
fun SnowfallLayer(modifier: Modifier = Modifier) {
    val flakes = remember { List(FLAKE_COUNT) { Flake.random(Random(it * 7919)) } }
    var elapsed by remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var start = -1L
            var last = 0L
            while (true) {
                withFrameMillis { now ->
                    if (start < 0) start = now - elapsed
                    // Every other frame is enough for something this slow, and halves the work on a weak GPU.
                    if (now - last >= FRAME_INTERVAL_MS) {
                        last = now
                        elapsed = now - start
                    }
                }
            }
        }
    }
    Canvas(modifier.fillMaxSize().graphicsLayer()) {
        val seconds = elapsed / 1000f
        val scale = size.height / DESIGN_HEIGHT
        for (flake in flakes) {
            val travel = size.height + flake.radius * 4 * scale
            val y = ((flake.startY * travel + seconds * flake.speed * scale) % travel) - flake.radius * 2 * scale
            val x = (flake.x * size.width + sin(seconds * flake.sway + flake.phase) * flake.drift * scale)
            drawCircle(Color.White.copy(alpha = flake.alpha), radius = flake.radius * scale, center = Offset(x, y))
        }
    }
}

private class Flake(
    val x: Float,
    val startY: Float,
    /** In design pixels (a 540-tall screen) per second. */
    val speed: Float,
    val radius: Float,
    val alpha: Float,
    val drift: Float,
    val sway: Float,
    val phase: Float,
) {
    companion object {
        fun random(r: Random): Flake {
            // Nearer flakes are larger, brighter and faster, which gives the fall some depth.
            val depth = r.nextFloat()
            return Flake(
                x = r.nextFloat(),
                startY = r.nextFloat(),
                speed = 14f + depth * 30f,
                radius = 0.8f + depth * 1.9f,
                alpha = 0.3f + depth * 0.5f,
                drift = 6f + r.nextFloat() * 10f,
                sway = 0.3f + r.nextFloat() * 0.5f,
                phase = r.nextFloat() * 6.28f,
            )
        }
    }
}

private const val FLAKE_COUNT = 70
private const val FRAME_INTERVAL_MS = 30L
private const val DESIGN_HEIGHT = 540f
private const val AUTO_LAST_JANUARY_DAY = 15
