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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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
    var timer by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var grid by remember { mutableStateOf(false) }
    var focus by remember { mutableStateOf<Offset?>(null) }
    var turns by remember { mutableIntStateOf(0) }
    val flashAlpha = remember { Animatable(0f) }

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
        view.setLayerType(if (look == Processing.Look.NATURAL) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE, paint)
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
                if (timer > 0) for (n in timer downTo 1) { countdown = n; delay(1000) }
                countdown = 0
                launch { flashAlpha.snapTo(0.7f); flashAlpha.animateTo(0f, tween(260)) }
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
    val dim by animateFloatAsState(if (ready) 0f else 1f, tween(280), label = "dim")
    val ring = remember { Animatable(1f) }
    LaunchedEffect(focus) { if (focus != null) { ring.snapTo(1.6f); ring.animateTo(1f, spring(0.5f)); delay(700); focus = null } }

    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF15151C), Color.Black)))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).glass(CircleShape).padding(horizontal = 6.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButtonGlass(Icon.FLASH, flash != 0, listOf("Off", "Auto", "On", "Torch")[flash]) { flash = (flash + 1) % 4; applyFlash() }
            IconButtonGlass(Icon.TIMER, timer != 0, if (timer == 0) "Timer" else "${timer}s") { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }
            IconButtonGlass(Icon.ENHANCE, dr, "Enhance") { dr = !dr }
            IconButtonGlass(Icon.GRID, grid, "Grid") { grid = !grid }
            if (mode != Mode.HIRES) {
                IconButtonGlass(Icon.AR, ar != ArFx.OFF, "AR") { panel = if (panel == "AR") "" else "AR" }
                IconButtonGlass(Icon.FILTER, look != Processing.Look.NATURAL, "Filters") { panel = if (panel == "Filters") "" else "Filters" }
            }
        }

        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(24.dp))) {
            AndroidView({ view }, Modifier.fillMaxSize().graphicsLayer(scaleX = extraZoom, scaleY = extraZoom))
            Canvas(Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        panel = ""
                        focus = p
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
                }) {
                drawIntoCanvas { drawAr(it.nativeCanvas, ar, size.width, size.height, time) }
                if (grid) for (i in 1..2) {
                    val c = Color(0x55FFFFFF)
                    drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 2f)
                    drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 2f)
                }
                focus?.let { drawCircle(Accent, 34.dp.toPx() * ring.value, it, style = Stroke(2.dp.toPx())) }
                if (dim > 0f) drawRect(Color.Black, alpha = dim)
                if (flashAlpha.value > 0f) drawRect(Color.White, alpha = flashAlpha.value)
            }

            if (countdown > 0) Text("$countdown", Modifier.align(Alignment.Center), Color.White, 96.sp)
            if (shooting && countdown == 0 && (mode == Mode.NIGHT || mode == Mode.PHOTO))
                Text("Hold still", Modifier.align(Alignment.TopCenter).padding(12.dp).glass(CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp), Color.White, 13.sp)

            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedVisibility(panel == "Filters", enter = fadeIn() + slideInVertically { it }, exit = fadeOut() + slideOutVertically { it }) {
                    Strip { Processing.Look.entries.forEach { Swatch(it.label, lookColors(it), "", look == it) { look = it } } }
                }
                AnimatedVisibility(panel == "AR", enter = fadeIn() + slideInVertically { it }, exit = fadeOut() + slideOutVertically { it }) {
                    Strip { ArFx.entries.forEach {
                        Swatch(it.label, listOf(Color(0xFF3A3A55), Color(0xFF15151C)), it.glyph.ifEmpty { "∅" }, ar == it) { ar = it } } }
                }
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
                val zooms = listOf(1f, 2f, 5f, 10f)
                Sliding(zooms.map { "${it.toInt()}×" }, zooms.indexOf(zoom), 46.dp, Modifier.glass(CircleShape).padding(4.dp)) {
                    zoom = zooms[it]; extraZoom = engine.setZoom(zoom)
                }
            }
        }

        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Sliding(Mode.entries.map { it.label.removePrefix("Super ") }, mode.ordinal, 68.dp,
                Modifier.glass(CircleShape).padding(4.dp)) { select(Mode.entries[it]) }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Box(Modifier.size(54.dp).springClick {
                    last?.let {
                        try { context.startActivity(Intent(Intent.ACTION_VIEW, it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                        catch (e: Exception) { toast("No gallery app found") }
                    } ?: toast("Take a photo first")
                }.glass(CircleShape)) { thumb?.let { Image(it, "Last photo", Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop) } }
                Shutter(shooting, pending > 0, mode == Mode.NIGHT) { shoot() }
                val angle by animateFloatAsState(turns * 180f, spring(0.6f, 200f), label = "flip")
                Box(Modifier.size(54.dp).springClick { if (!shooting) { front = !front; turns++ } }.glass(CircleShape), Alignment.Center) {
                    Glyph(Icon.FLIP, Color.White, Modifier.size(26.dp).graphicsLayer(rotationZ = angle))
                }
            }
        }
    }
}
