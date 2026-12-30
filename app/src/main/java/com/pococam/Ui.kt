package com.pococam

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Accent = Color(0xFFFFC233)

/** Frosted "liquid glass" surface: soft gradient fill with a light rim. */
fun Modifier.glass(shape: Shape): Modifier = clip(shape)
    .background(Brush.verticalGradient(listOf(Color(0x40FFFFFF), Color(0x1AFFFFFF))))
    .background(Color(0x33000000))
    .border(1.dp, Brush.verticalGradient(listOf(Color(0x80FFFFFF), Color(0x14FFFFFF))), shape)

/** Click with a bouncy press animation. */
fun Modifier.springClick(onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.86f else 1f, spring(0.45f, 500f), label = "press")
    graphicsLayer { scaleX = scale; scaleY = scale }.clickable(source, null, onClick = onClick)
}

enum class Icon { FLASH, TIMER, ENHANCE, GRID, AR, FILTER, FLIP }

@Composable
fun Glyph(icon: Icon, color: Color, modifier: Modifier) = Canvas(modifier) {
    val u = size.minDimension / 24f
    val line = Stroke(1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    fun path(vararg p: Float, close: Boolean = true) = Path().apply {
        moveTo(p[0] * u, p[1] * u)
        for (i in 2 until p.size step 2) lineTo(p[i] * u, p[i + 1] * u)
        if (close) close()
    }
    fun star(x: Float, y: Float, r: Float) = drawPath(path(x, y - r, x + r / 4, y - r / 4, x + r, y, x + r / 4, y + r / 4,
        x, y + r, x - r / 4, y + r / 4, x - r, y, x - r / 4, y - r / 4), color)
    when (icon) {
        Icon.FLASH -> drawPath(path(13f, 2f, 5f, 14f, 11f, 14f, 10f, 22f, 19f, 9f, 13f, 9f), color, style = line)
        Icon.TIMER -> {
            drawCircle(color, 8f * u, o(12f, 13f), style = line)
            drawLine(color, o(12f, 13f), o(12f, 8f), line.width, StrokeCap.Round)
            drawLine(color, o(9f, 2f), o(15f, 2f), line.width, StrokeCap.Round)
        }
        Icon.ENHANCE -> { star(10f, 13f, 8f); star(18f, 5f, 4f) }
        Icon.GRID -> {
            drawRoundRect(color, o(3f, 3f), Size(18f * u, 18f * u), CornerRadius(3f * u), line)
            for (v in listOf(9f, 15f)) {
                drawLine(color, o(v, 3f), o(v, 21f), line.width); drawLine(color, o(3f, v), o(21f, v), line.width)
            }
        }
        Icon.AR -> {
            drawCircle(color, 9f * u, o(12f, 12f), style = line)
            drawCircle(color, 1.4f * u, o(9f, 10f)); drawCircle(color, 1.4f * u, o(15f, 10f))
            drawArc(color, 20f, 140f, false, o(7f, 7f), Size(10f * u, 10f * u), style = line)
        }
        Icon.FILTER -> for (p in listOf(o(12f, 8f), o(8f, 15f), o(16f, 15f))) drawCircle(color, 5.5f * u, p, style = line)
        Icon.FLIP -> {
            drawArc(color, 200f, 140f, false, o(4f, 4f), Size(16f * u, 16f * u), style = line)
            drawArc(color, 20f, 140f, false, o(4f, 4f), Size(16f * u, 16f * u), style = line)
            drawPath(path(21f, 5f, 20f, 11f, 15f, 9f, close = false), color, style = line)
            drawPath(path(3f, 19f, 4f, 13f, 9f, 15f, close = false), color, style = line)
        }
    }
}

@Composable
fun IconButtonGlass(icon: Icon, on: Boolean, label: String, onClick: () -> Unit) =
    Column(Modifier.width(52.dp).springClick(onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val color by androidx.compose.animation.animateColorAsState(if (on) Accent else Color.White, label = "tint")
        Glyph(icon, color, Modifier.size(22.dp))
        Text(label, color = color, fontSize = 9.sp)
    }

/** A row of equal slots with a highlight that slides to the selected one. */
@Composable
fun Sliding(items: List<String>, selected: Int, slot: Dp, modifier: Modifier, onSelect: (Int) -> Unit) = Box(modifier) {
    val x by animateDpAsState(slot * selected.coerceAtLeast(0), spring(0.7f, 350f), label = "slide")
    Box(Modifier.offset(x = x).size(slot, 34.dp).clip(CircleShape).background(Accent))
    Row {
        items.forEachIndexed { i, text ->
            Box(Modifier.size(slot, 34.dp).springClick { onSelect(i) }, Alignment.Center) {
                Text(text, color = if (i == selected) Color.Black else Color.White, fontSize = 12.sp, maxLines = 1,
                    fontWeight = if (i == selected) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@Composable
fun Shutter(shooting: Boolean, processing: Boolean, night: Boolean, onClick: () -> Unit) =
    Box(Modifier.size(82.dp).springClick(onClick), Alignment.Center) {
        val inner by animateDpAsState(if (shooting) 36.dp else 66.dp, spring(0.5f, 300f), label = "inner")
        Box(Modifier.fillMaxSize().border(3.dp, Color.White, CircleShape))
        Box(Modifier.size(inner).clip(CircleShape).background(
            Brush.radialGradient(if (night) listOf(Color(0xFFFFE29A), Accent) else listOf(Color.White, Color(0xFFDADAE4)))))
        if (processing) {
            val angle by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f,
                infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
            Canvas(Modifier.fillMaxSize()) { drawArc(Accent, angle, 90f, false, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round)) }
        }
    }

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) = Text(
    text, color = if (selected) Color.Black else Color.White, fontSize = 12.sp,
    modifier = Modifier.springClick(onClick).glass(CircleShape)
        .background(if (selected) Accent else Color.Transparent).padding(horizontal = 12.dp, vertical = 7.dp))

@Composable
fun Swatch(label: String, colors: List<Color>, glyph: String, selected: Boolean, onClick: () -> Unit) =
    Column(Modifier.width(58.dp).springClick(onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(48.dp).border(2.dp, if (selected) Accent else Color(0x55FFFFFF), CircleShape)
            .padding(4.dp).clip(CircleShape).background(Brush.linearGradient(colors)), Alignment.Center) {
            Text(glyph, color = Color.White, fontSize = 18.sp)
        }
        Text(label, color = if (selected) Accent else Color.White, fontSize = 10.sp, textAlign = TextAlign.Center, maxLines = 1)
    }

/** Preview colours for a filter: its matrix applied to a sky and a warm tone. */
fun lookColors(look: Processing.Look): List<Color> = listOf(floatArrayOf(110f, 170f, 230f), floatArrayOf(225f, 160f, 120f)).map { c ->
    val m = look.matrix
    fun ch(r: Int) = ((m[r] * c[0] + m[r + 1] * c[1] + m[r + 2] * c[2] + m[r + 4]) / 255f).coerceIn(0f, 1f)
    Color(ch(0), ch(5), ch(10))
}

@Composable
fun Strip(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable
fun Dial(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) =
    Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).glass(CircleShape).padding(horizontal = 14.dp).height(34.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(80.dp), Color.White, fontSize = 12.sp)
        Slider(value, onChange, valueRange = range)
    }
