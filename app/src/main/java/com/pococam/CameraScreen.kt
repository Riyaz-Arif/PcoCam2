package com.pococam

import android.content.Intent
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.hardware.camera2.CameraMetadata
import android.net.Uri
import android.util.Size
import android.view.View
import android.widget.Toast
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlin.math.exp
import kotlin.math.ln
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Accent = Color(0xFFFFC233)

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) = Text(
    text, color = if (selected) Color.Black else Color.White, fontSize = 13.sp,
    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
    modifier = Modifier.clip(CircleShape).background(if (selected) Accent else Color(0x33FFFFFF))
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp))

@Composable
private fun Top(text: String, on: Boolean, onClick: () -> Unit) = Text(
    text, Modifier.clickable(onClick = onClick).padding(8.dp), if (on) Accent else Color.White, 14.sp)

@Composable
private fun Strip(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable
private fun Dial(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) =
    Row(Modifier.padding(horizontal = 16.dp).height(34.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(96.dp), Color.White, fontSize = 12.sp)
        Slider(value, onChange, valueRange = range)
    }

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val engine = remember { CameraEngine(context) }
    val view = remember { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
    } }
    val processing = remember { Mutex() }

    var mode by remember { mutableStateOf(Mode.PHOTO) }
    var front by remember { mutableStateOf(false) }
    var flash by remember { mutableIntStateOf(0) } // off, auto, on, torch
    var zoom by remember { mutableFloatStateOf(1f) }
    var extraZoom by remember { mutableFloatStateOf(1f) }
    var look by remember { mutableStateOf(Processing.Look.NATURAL) }
    var ar by remember { mutableStateOf(ArFx.OFF) }
    var dr by remember { mutableStateOf(true) }
    var blur by remember { mutableFloatStateOf(0.6f) }
    var manual by remember { mutableStateOf(Manual()) }
    var limits by remember { mutableStateOf(Limits()) }
    var ready by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    var pending by remember { mutableIntStateOf(0) }
    var last by remember { mutableStateOf<Uri?>(null) }
    var time by remember { mutableFloatStateOf(0f) }

    fun toast(s: String) = Toast.makeText(context, s, Toast.LENGTH_SHORT).show()
    fun applyFlash() = engine.setFlash(
        when (flash) { 1 -> ImageCapture.FLASH_MODE_AUTO; 2 -> ImageCapture.FLASH_MODE_ON; else -> ImageCapture.FLASH_MODE_OFF },
        flash == 3)

    LaunchedEffect(mode, front) {
        ready = false
        try {
            engine.bind(owner, view, mode, front)
            limits = engine.limits
            manual = Manual()
            extraZoom = engine.setZoom(zoom)
            applyFlash()
            if (mode == Mode.PRO) engine.setManual(manual)
            ready = true
        } catch (e: Exception) { toast("Camera error: ${e.message}") }
    }
    DisposableEffect(Unit) { onDispose { engine.release() } }
    LaunchedEffect(ar) { while (ar != ArFx.OFF) withFrameNanos { time = (it % 1_000_000_000_000L) / 1e9f } }

    // Live colour preview. 50MP saves the untouched sensor image, so it has no look.
    LaunchedEffect(look, mode) {
        val paint = Paint()
        if (mode != Mode.HIRES) paint.colorFilter = ColorMatrixColorFilter(look.matrix)
        view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    fun shoot() {
        if (!ready || shooting || pending >= 2) return
        shooting = true
        // Freeze the settings used for this photo.
        val m = mode; val f = front; val z = extraZoom; val l = look; val fx = ar; val t = time; val d = dr; val b = blur
        val vendor = engine.usingExtension
        val useFlash = flash == 1 || flash == 2
        scope.launch {
            try {
                if (m == Mode.HIRES) {
                    val uri = engine.takeToGallery()
                    last = uri
                    val info = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, info) }
                    toast("Saved ${(info.outWidth * info.outHeight / 1e6).roundToInt()} MP" + if (z > 1f) " (not cropped)" else "")
                    return@launch
                }
                val first = engine.take()
                var stacker: Processing.NightStacker? = null
                val base = withContext(Dispatchers.Default) { Photos.upright(first, f, z) }
                // Several frames are merged to cut noise. With flash, one frame only.
                val frames = when {
                    vendor || useFlash -> 1
                    m == Mode.NIGHT -> 6
                    m == Mode.PHOTO && d -> 3
                    else -> 1
                }
                if (frames > 1) {
                    val w = base.width; val h = base.height
                    val night = withContext(Dispatchers.Default) { Processing.NightStacker(w, h, Photos.pixels(base)) }
                    stacker = night
                    repeat(frames - 1) {
                        val next = engine.take()
                        withContext(Dispatchers.Default) {
                            val bmp = Photos.upright(next, f, z)
                            if (bmp.width == w && bmp.height == h) night.add(Photos.pixels(bmp))
                            bmp.recycle()
                        }
                    }
                }
                pending++
                launch {
                    try {
                        last = processing.withLock { withContext(Dispatchers.Default) {
                            val w = base.width; val h = base.height
                            val px = stacker?.result() ?: Photos.pixels(base)
                            if (d && m != Mode.PRO) {
                                val clean = when (m) { Mode.NIGHT -> 0.85f; Mode.PORTRAIT -> 0.55f; else -> 0.6f }
                                Processing.denoise(px, w, h, clean)
                                if (!vendor) Processing.toneMap(px, w, h, if (m == Mode.NIGHT) 0.6f else 0.3f)
                                Processing.softFinish(px)
                            }
                            if (m == Mode.PORTRAIT) Photos.portrait(base, px, b)
                            base.setPixels(px, 0, w, 0, 0, w, h)
                            Photos.save(context, base, l, fx, t)
                        } }
                    } catch (e: Throwable) { toast("Processing failed: ${e.message}") }
                    finally { pending-- }
                }
            } catch (e: Throwable) { toast("Capture failed: ${e.message}") }
            finally { shooting = false }
        }
    }

    var panel by remember { mutableStateOf("") }      // "", "Filters" or "AR"
    var dial by remember { mutableStateOf("ISO") }    // Pro setting being adjusted
    var thumb by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(last) {
        thumb = last?.let { uri -> withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(160, 160), null).asImageBitmap() }.getOrNull()
        } }
    }
    fun select(m: Mode) { if (!shooting) { mode = m; panel = "" } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 20.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Top("⚡ " + listOf("Off", "Auto", "On", "Torch")[flash], flash != 0) { flash = (flash + 1) % 4; applyFlash() }
            Top("AI", dr) { dr = !dr }
            if (mode != Mode.HIRES) {
                Top("AR", ar != ArFx.OFF) { panel = if (panel == "AR") "" else "AR" }
                Top("Filters", look != Processing.Look.NATURAL) { panel = if (panel == "Filters") "" else "Filters" }
            }
        }

        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clipToBounds()) {
            AndroidView({ view }, Modifier.fillMaxSize().graphicsLayer(scaleX = extraZoom, scaleY = extraZoom))
            Canvas(Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        panel = ""
                        val x = (p.x - size.width / 2f) / extraZoom + size.width / 2f
                        val y = (p.y - size.height / 2f) / extraZoom + size.height / 2f
                        engine.focusAt(view.meteringPointFactory.createPoint(x, y))
                    }
                }
                .pointerInput(Unit) { // swipe to change mode
                    var moved = 0f
                    detectHorizontalDragGestures(onDragStart = { moved = 0f }, onDragEnd = {
                        val step = if (moved < -120f) 1 else if (moved > 120f) -1 else 0
                        Mode.entries.getOrNull(mode.ordinal + step)?.let { if (step != 0) select(it) }
                    }) { _, dx -> moved += dx }
                }) { drawIntoCanvas { drawAr(it.nativeCanvas, ar, size.width, size.height, time) } }

            if (shooting && (mode == Mode.NIGHT || mode == Mode.PHOTO))
                Text("Hold still", Modifier.align(Alignment.TopCenter).padding(12.dp), Color.White, 14.sp)
            if (pending > 0) Text("Processing…", Modifier.align(Alignment.TopEnd).padding(12.dp), Accent, 12.sp)

            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (panel == "Filters") Strip { Processing.Look.entries.forEach { Chip(it.label, look == it) { look = it } } }
                if (panel == "AR") Strip { ArFx.entries.forEach { Chip(it.label, ar == it) { ar = it } } }
                if (panel == "" && mode == Mode.PORTRAIT) Dial("Blur", blur, 0.2f..1f) { blur = it }
                if (panel == "" && mode == Mode.PRO) {
                    fun update(n: Manual) { manual = n; engine.setManual(n) }
                    when (dial) {
                        "ISO" -> limits.iso?.let { r -> Dial("ISO ${manual.iso ?: "auto"}", (manual.iso ?: r.first).toFloat(),
                            r.first.toFloat()..r.last.toFloat()) { update(manual.copy(iso = it.toInt())) } }
                        "Shutter" -> limits.shutter?.let { r ->
                            val lo = ln(r.first.toFloat()); val hi = ln(r.last.toFloat())
                            val label = manual.shutterNs?.let { "1/${(1e9 / it).roundToInt().coerceAtLeast(1)}" } ?: "auto"
                            Dial(label, ln((manual.shutterNs ?: 16_666_666L).toFloat()).coerceIn(lo, hi), lo..hi) {
                                update(manual.copy(shutterNs = exp(it).toLong())) }
                        }
                        "Focus" -> if (limits.minFocus > 0f) Dial("Focus", manual.focus ?: 0f, 0f..limits.minFocus) {
                            update(manual.copy(focus = it)) }
                        "EV" -> if (limits.ev.first < limits.ev.last) Dial("EV ${manual.ev}", manual.ev.toFloat(),
                            limits.ev.first.toFloat()..limits.ev.last.toFloat()) { update(manual.copy(ev = it.roundToInt())) }
                        "WB" -> Strip {
                            listOf("Auto" to CameraMetadata.CONTROL_AWB_MODE_AUTO, "Sun" to CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT,
                                "Cloud" to CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
                                "Bulb" to CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT,
                                "Tube" to CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT)
                                .forEach { (n, v) -> Chip(n, manual.wb == v) { update(manual.copy(wb = v)) } }
                        }
                    }
                    Strip {
                        listOf("ISO", "Shutter", "Focus", "EV", "WB").forEach { Chip(it, dial == it) { dial = it } }
                        Chip("Reset", false) { update(Manual()) }
                    }
                }
                Row(Modifier.clip(CircleShape).background(Color(0x66000000)).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1f, 2f, 5f, 10f).forEach { z ->
                        Box(Modifier.size(36.dp).clip(CircleShape).background(if (zoom == z) Color.White else Color.Transparent)
                            .clickable { zoom = z; extraZoom = engine.setZoom(z) }, Alignment.Center) {
                            Text("${z.toInt()}×", color = if (zoom == z) Color.Black else Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.SpaceEvenly) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                Mode.entries.forEach {
                    Text(it.label.uppercase(), Modifier.clickable { select(it) }.padding(6.dp),
                        if (mode == it) Accent else Color.White, 12.sp,
                        fontWeight = if (mode == it) FontWeight.Bold else FontWeight.Normal)
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFF222222)).clickable {
                    last?.let {
                        try { context.startActivity(Intent(Intent.ACTION_VIEW, it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                        catch (e: Exception) { toast("No gallery app found") }
                    } ?: toast("Take a photo first")
                }) { thumb?.let { Image(it, "Last photo", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                Box(Modifier.size(76.dp).border(3.dp, Color.White, CircleShape).padding(7.dp).clip(CircleShape)
                    .background(if (shooting) Color.Gray else if (mode == Mode.NIGHT) Accent else Color.White)
                    .clickable { shoot() })
                Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFF222222))
                    .clickable { if (!shooting) front = !front }, Alignment.Center) {
                    Text("⟲", color = Color.White, fontSize = 26.sp)
                }
            }
        }
    }
}
