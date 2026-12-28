package dev.rexile.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb

/** Soft fields of color that drift into each other: dusk blue, lilac and pink over a warm horizon. */
private val day = listOf(Color(0xFF8C9BF2), Color(0xFFC6A8F4), Color(0xFFF3BEE4), Color(0xFFF08250), Color(0xFFF5604E))
private val night = listOf(Color(0xFF2B47B0), Color(0xFF1B2C6B), Color(0xFF55307C), Color(0xFF8A3A5C), Color(0xFF3E2150))

private const val FIELD = """
uniform float2 size;
uniform float time;
layout(color) uniform half4 a;
layout(color) uniform half4 b;
layout(color) uniform half4 c;
layout(color) uniform half4 d;
layout(color) uniform half4 e;

float hash(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

float blob(float2 p, float2 at, float r) {
    float2 v = p - at;
    return exp(-dot(v, v) / (r * r));
}

half4 main(float2 xy) {
    float2 p = xy / size;
    // Bend the plane a little, so that no edge runs straight.
    p += 0.05 * float2(sin(p.y * 5.0 + time * 0.55), cos(p.x * 4.0 - time * 0.45));
    float wa = blob(p, float2(0.12 + 0.08 * sin(time * 0.31), 0.12), 0.55) * 1.15;
    float wb = blob(p, float2(0.72, 0.20 + 0.07 * cos(time * 0.37)), 0.46);
    float wc = blob(p, float2(0.92 + 0.05 * sin(time * 0.43), 0.46), 0.36);
    float wd = blob(p, float2(0.78 + 0.10 * cos(time * 0.29), 0.80), 0.40) * 1.1;
    float we = blob(p, float2(0.22 + 0.12 * sin(time * 0.35), 1.02), 0.44) * 1.1;
    float w = wa + wb + wc + wd + we + 0.0001;
    half3 rgb = half3((a.rgb * wa + b.rgb * wb + c.rgb * wc + d.rgb * wd + e.rgb * we) / w);
    rgb += (hash(xy) - 0.5) * 0.028;
    return half4(clamp(rgb, 0.0, 1.0), 1.0);
}
"""

@RequiresApi(33)
private class Field(dark: Boolean) {
    private val shader = RuntimeShader(FIELD).apply {
        (if (dark) night else day).forEachIndexed { i, v -> setColorUniform("abcde"[i].toString(), v.toArgb()) }
    }

    fun brush(width: Float, height: Float, time: Float): Brush {
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("time", time)
        // A new brush each time, because Compose draws an equal one from its cache.
        return object : ShaderBrush() {
            override fun createShader(size: androidx.compose.ui.geometry.Size) = shader
        }
    }
}

private fun DrawScope.plainField(dark: Boolean) {
    val c = if (dark) night else day
    drawRect(Brush.verticalGradient(listOf(c[0], c[1], c[4])))
    fun spot(color: Color, x: Float, y: Float, r: Float) = Offset(size.width * x, size.height * y).let { at ->
        drawRect(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), at, size.maxDimension * r))
    }
    spot(c[2], 0.95f, 0.42f, 0.42f)
    spot(c[3], 0.8f, 0.82f, 0.45f)
    spot(c[4], 0.15f, 1f, 0.42f)
}

@Composable
fun Aurora(dark: Boolean, modifier: Modifier = Modifier, moving: Boolean = true) {
    var time by remember { mutableFloatStateOf(0f) }
    if (Build.VERSION.SDK_INT >= 33) {
        if (moving && animated()) VisibleEffect(Unit) {
            val base = time
            val start = withFrameNanos { it }
            // Slow background drift doesn't need the panel's full refresh rate.
            while (true) {
                delay(48)
                withFrameNanos { time = base + (it - start) / 1e9f }
            }
        }
        val field = remember(dark) { Field(dark) }
        Canvas(modifier) { drawRect(field.brush(size.width, size.height, time + 2f)) }
    } else {
        Canvas(modifier) { plainField(dark) }
    }
}
