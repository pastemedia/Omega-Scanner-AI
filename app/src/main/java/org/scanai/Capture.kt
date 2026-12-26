package org.scanai

import android.graphics.Color as AndroidColor
import android.os.SystemClock
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.Executors

private data class PageFrame(
    val points: List<Corner>,
    val sensor: FloatArray,
    val hint: CaptureHint?
)

// The use cases share a viewport, but their pixel dimensions and crop offsets can differ.
private fun analyzePage(proxy: ImageProxy): PageFrame? {
    val plane = proxy.planes.first()
    val rect = proxy.cropRect
    val w = rect.width()
    val h = rect.height()
    val direct = plane.pixelStride == 1 && plane.buffer.isDirect
    val y = plane.buffer.duplicate()
    if (direct) y.position(y.position() + rect.top*plane.rowStride + rect.left)
    val points = if (direct) {
        detectLuma(y,plane.rowStride,w,h)
    } else {
        val image = proxy.toBitmap()
        try {
            val cropped = android.graphics.Bitmap.createBitmap(image,rect.left,rect.top,w,h)
            try { detect(cropped) } finally { if (cropped !== image) cropped.recycle() }
        } finally { image.recycle() }
    } ?: return null
    val inverse = Matrix()
    if (!proxy.imageInfo.sensorToBufferTransformMatrix.invert(inverse)) return null
    val sensor = FloatArray(8) { i ->
        if (i%2==0) rect.left + points[i/2].x*(w-1) else rect.top + points[i/2].y*(h-1)
    }
    inverse.mapPoints(sensor)
    val hint = if (direct) qualityHint(y,plane.rowStride,w,h,points) else null
    return PageFrame(points,sensor,hint)
}

@Composable
fun CameraScreen(model: ScannerModel) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val view = remember(context,owner) { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
        setBackgroundColor(AndroidColor.BLACK)
    } }
    val capture = remember(view) {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(97)
            .build()
    }
    val shutter = remember(view) { AutoShutter() }
    var active by remember(view) { mutableStateOf(true) }
    val main = remember { ContextCompat.getMainExecutor(context) }
    // A rotation starts a new camera session but must not re-enable the shutter.
    var automatic by rememberSaveable { mutableStateOf(true) }
    var batch by rememberSaveable { mutableStateOf(false) }
    var detected by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<CaptureHint?>(null) }
    var outline by remember { mutableStateOf<FloatArray?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var bound by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var autoAvailable by remember { mutableStateOf(true) }
    var streaming by remember(view) { mutableStateOf(false) }
    var taking by remember(view) { mutableStateOf(false) }

    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1200)
            focusPoint = null
        }
    }

    fun reset() {
        shutter.reset(SystemClock.elapsedRealtime())
        detected = false
        outline = null
        hint = null
    }

    fun live() = active && model.camera && model.busy == null && streaming && !taking &&
        view.isAttachedToWindow && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    fun finishCamera() {
        model.camera = false
        model.batchCount = 0
    }

    fun shoot() {
        if (!live()) return
        val display = view.display ?: return
        taking = true
        reset()
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val file = File(context.cacheDir,"capture-${System.nanoTime()}.jpg")
        fun failed() {
            file.delete()
            if (!active || !model.camera) return
            taking = false
            automatic = false
            model.message = "Capture failed. Tap the shutter to retry."
        }
        try {
            capture.targetRotation = display.rotation
            capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),main,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        // A previous session may finish after cancellation and immediate reopening.
                        if (active && model.camera && model.busy == null) {
                            if (batch) {
                                model.batchCapture(file) {
                                    if (active) {
                                        taking = false
                                        reset()
                                    }
                                }
                            } else {
                                model.capture(file)
                            }
                        } else {
                            file.delete()
                            if (active) taking = false
                        }
                    }
                    override fun onError(exception: ImageCaptureException) = failed()
                })
        } catch (_: RuntimeException) { failed() }
    }

    DisposableEffect(view) {
        val provider = ProcessCameraProvider.getInstance(context)
        val executor = Executors.newSingleThreadExecutor()
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val streamObserver = Observer<PreviewView.StreamState> {
            streaming = it == PreviewView.StreamState.STREAMING
            reset()
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_RESUME) reset()
        }
        view.previewStreamState.observe(owner,streamObserver)
        owner.lifecycle.addObserver(lifecycleObserver)
        var last = 0L
        analysis.setAnalyzer(executor) { proxy ->
            try {
                val start = SystemClock.elapsedRealtime()
                if (start-last >= 155) {
                    last = start
                    val frame = try { analyzePage(proxy) } catch (_: RuntimeException) { null }
                    main.execute {
                        if (!live()) return@execute
                        val now = SystemClock.elapsedRealtime()
                        val mapped = frame?.sensor?.takeIf { xy ->
                            val matrix = view.sensorToViewTransform ?: return@takeIf false
                            matrix.mapPoints(xy)
                            visibleOutline(xy,view.width,view.height) && shutter.isCurrent(start,now)
                        }
                        outline = mapped
                        detected = mapped != null
                        hint = if (detected) frame?.hint else null
                        val accepted = if (detected && hint == null && automatic) frame?.points else null
                        if (shutter.ready(accepted,start,now)) shoot()
                    }
                }
            } finally { proxy.close() }
        }
        provider.addListener({
            if (active) view.doOnLayout {
                if (!active || !model.camera) return@doOnLayout
                try {
                    val camera = provider.get()
                    preview.setSurfaceProvider(view.surfaceProvider)
                    fun bind(withAnalysis: Boolean): Camera {
                        val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(capture)
                        if (withAnalysis) group.addUseCase(analysis)
                        view.viewPort?.let { group.setViewPort(it) }
                        return camera.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,group.build())
                    }
                    bound = try {
                        bind(true)
                    } catch (_: IllegalArgumentException) {
                        analysis.clearAnalyzer()
                        autoAvailable = false
                        automatic = false
                        model.message = "Use the shutter to capture on this device."
                        bind(false)
                    }
                } catch (_: Exception) {
                    model.camera = false
                    model.message = "Camera unavailable. Try importing a photo."
                }
            }
        },main)
        onDispose {
            active = false
            view.previewStreamState.removeObserver(streamObserver)
            owner.lifecycle.removeObserver(lifecycleObserver)
            analysis.clearAnalyzer()
            if (provider.isDone) runCatching { provider.get().unbind(preview,capture,analysis) }
            executor.shutdown()
        }
    }
    DisposableEffect(bound) {
        val state = bound?.cameraInfo?.torchState
        val observer = Observer<Int> { torch = it == TorchState.ON }
        state?.observe(owner,observer)
        onDispose { state?.removeObserver(observer) }
    }

    val statusText = when {
        taking -> "Capturing…"
        hint!=null -> hint!!.message
        detected && automatic -> "Hold steady"
        detected -> "Page detected"
        batch && model.batchCount > 0 -> "Batch · ${model.batchCount} page${if (model.batchCount>1) "s" else ""} added"
        else -> "Fit all four edges in the frame"
    }

    @Composable
    fun viewfinder(modifier: Modifier) {
        Box(modifier) {
            AndroidView(factory={view},modifier=Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize().pointerInput(bound) {
                detectTapGestures { tap ->
                    if (!live()) return@detectTapGestures
                    focusPoint = tap
                    val point=view.meteringPointFactory.createPoint(tap.x,tap.y)
                    reset()
                    bound?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                }
            }) {
                outline?.let { xy ->
                    val color=if(hint==null) Color(0xFF6AF9BD) else Color(0xFFFFCB75)
                    val border=Path().apply {
                        moveTo(xy[0],xy[1])
                        for(i in 1..3) lineTo(xy[i*2],xy[i*2+1])
                        close()
                    }
                    drawPath(border,color.copy(alpha=.07f))
                    drawPath(border,color,style=Stroke(2.dp.toPx()))
                    for(i in 0..3) drawCircle(color,4.dp.toPx(),Offset(xy[i*2],xy[i*2+1]))
                }
                focusPoint?.let { p ->
                    drawCircle(Color.Black.copy(alpha = .45f), 26.dp.toPx(), p, style = Stroke(3.dp.toPx()))
                    drawCircle(Color(0xFF6AF9BD), 26.dp.toPx(), p, style = Stroke(1.8.dp.toPx()))
                    drawCircle(Color.White, 3.dp.toPx(), p)
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val landscape = maxWidth > maxHeight && maxHeight < 500.dp
        if (landscape) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                viewfinder(Modifier.weight(1f).fillMaxHeight())
                Column(
                    Modifier.width(172.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
                ) {
                    TextButton(onClick = ::finishCamera) {
                        Text(if (model.batchCount > 0) "Done (${model.batchCount})" else "Cancel", color = Color.White)
                    }
                    if (bound?.cameraInfo?.hasFlashUnit() == true) {
                        TextButton(onClick = {
                            val camera = bound ?: return@TextButton
                            if (!live()) return@TextButton
                            reset()
                            camera.cameraControl.enableTorch(!torch)
                        }) { Text(if (torch) "Torch off" else "Torch on", color = Color.White) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Auto ", color = Color.White)
                        Switch(automatic, { reset(); automatic = it }, enabled = autoAvailable && !taking)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Batch ", color = Color.White)
                        Switch(batch, { batch = it }, enabled = !taking)
                    }
                    Text(statusText, color = Color.White, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall)
                    Button(enabled = streaming && !taking, onClick = { shoot() },
                        modifier = Modifier.fillMaxWidth().height(54.dp)) {
                        Text("Capture")
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp, vertical=8.dp), verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick=::finishCamera) {
                        Text(if (model.batchCount > 0) "Done (${model.batchCount})" else "Cancel", color=Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    if (bound?.cameraInfo?.hasFlashUnit()==true) {
                        TextButton(onClick={
                            val camera=bound ?: return@TextButton
                            if (!live()) return@TextButton
                            reset()
                            camera.cameraControl.enableTorch(!torch)
                        }) { Text(if(torch) "Torch off" else "Torch on",color=Color.White) }
                    }
                    Text("Batch ",color=Color.White,style=MaterialTheme.typography.labelLarge)
                    Switch(batch,{ batch=it },enabled=!taking)
                    Spacer(Modifier.width(8.dp))
                    Text("Auto ",color=Color.White,style=MaterialTheme.typography.labelLarge)
                    Switch(automatic,{ reset(); automatic=it },enabled=autoAvailable && !taking)
                }
                viewfinder(Modifier.weight(1f).fillMaxWidth())
                Text(statusText,color=Color.White,modifier=Modifier.padding(12.dp),textAlign=TextAlign.Center)
                Button(enabled=streaming && !taking,onClick={ shoot() },modifier=Modifier.padding(bottom=20.dp).height(60.dp)) {
                    Text(if (batch) "Add page" else "Capture page")
                }
            }
        }
    }
}
