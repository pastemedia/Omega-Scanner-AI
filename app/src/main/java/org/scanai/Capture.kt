package org.scanai

import android.graphics.Color as AndroidColor
import android.os.SystemClock
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.concurrent.Executors

@Composable
fun CameraScreen(model: ScannerModel) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
        setBackgroundColor(AndroidColor.BLACK)
    } }
    val capture = remember { ImageCapture.Builder().build() }
    val main = remember { ContextCompat.getMainExecutor(context) }
    var automatic by remember { mutableStateOf(true) }
    var detected by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<CaptureHint?>(null) }
    var outline by remember { mutableStateOf<FloatArray?>(null) }
    var bound by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var autoAvailable by remember { mutableStateOf(true) }
    var ready by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }

    fun shoot() {
        if (!ready || taking || !model.camera || !view.isAttachedToWindow) return
        taking = true
        val file = File(context.cacheDir,"capture-${System.nanoTime()}.jpg")
        capture.targetRotation = view.display.rotation
        capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),main,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    if (model.camera) model.capture(file) else file.delete()
                }
                override fun onError(exception: ImageCaptureException) {
                    file.delete()
                    taking = false
                    model.message = "Capture failed. Please try again."
                }
            })
    }

    DisposableEffect(owner) {
        val provider = ProcessCameraProvider.getInstance(context)
        val executor = Executors.newSingleThreadExecutor()
        var active = true
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        provider.addListener({
            if (active) try {
                val camera = provider.get()
                preview.setSurfaceProvider(view.surfaceProvider)
                val stable = Stability()
                var last = 0L
                analysis.setAnalyzer(executor) { proxy ->
                    try {
                        val now = SystemClock.elapsedRealtime()
                        if (now-last >= 155) {
                            last=now
                            val plane = proxy.planes.first()
                            val w = proxy.width
                            val h = proxy.height
                            val direct = plane.pixelStride==1 && plane.buffer.isDirect
                            val points = runCatching {
                                if (direct) detectLuma(plane.buffer,plane.rowStride,w,h)
                                else {
                                    val bitmap = proxy.toBitmap()
                                    try { detect(bitmap) } finally { bitmap.recycle() }
                                }
                            }.getOrNull()
                            val issue = if (points!=null && direct)
                                qualityHint(plane.buffer,plane.rowStride,w,h,points) else null
                            val sensor = points?.let {
                                val locations=FloatArray(8) { i ->
                                    if (i%2==0) it[i/2].x*w else it[i/2].y*h
                                }
                                val inverse=Matrix()
                                if (proxy.imageInfo.sensorToBufferTransformMatrix.invert(inverse)) {
                                    inverse.mapPoints(locations)
                                    locations
                                } else null
                            }
                            val settled = stable.ready(if (issue==null) points else null,now)
                            main.execute {
                                if (active) {
                                    detected = points!=null
                                    hint = issue
                                    outline = sensor?.let { xy ->
                                        view.sensorToViewTransform?.let { matrix ->
                                            matrix.mapPoints(xy)
                                            xy
                                        }
                                    }
                                    if (automatic && settled) shoot()
                                }
                            }
                        }
                    } finally { proxy.close() }
                }
                bound = try {
                    camera.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,preview,capture,analysis)
                } catch (_: IllegalArgumentException) {
                    autoAvailable=false
                    automatic=false
                    model.message="Use the shutter to capture on this device."
                    camera.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,preview,capture)
                }
                ready = true
            } catch (e: Exception) {
                model.camera=false
                model.message="Camera unavailable. Try importing a photo."
            }
        },main)
        onDispose {
            active=false
            analysis.clearAnalyzer()
            if (provider.isDone) runCatching { provider.get().unbind(preview,capture,analysis) }
            executor.shutdown()
        }
    }
    Column(Modifier.fillMaxSize().background(Color.Black), horizontalAlignment=Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={ model.camera=false }) { Text("Cancel",color=Color.White) }
            Spacer(Modifier.weight(1f))
            if (bound?.cameraInfo?.hasFlashUnit()==true) {
                TextButton(onClick={
                    val camera=bound ?: return@TextButton
                    torch=!torch
                    camera.cameraControl.enableTorch(torch)
                }) { Text(if(torch) "Torch off" else "Torch on",color=Color.White) }
            }
            Text("Auto  ",color=Color.White)
            Switch(automatic,{ automatic=it },enabled=autoAvailable)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(factory={view},modifier=Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize().pointerInput(bound) {
                detectTapGestures { tap ->
                    val point=view.meteringPointFactory.createPoint(tap.x,tap.y)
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
            }
        }
        Text(when {
            taking -> "Capturing…"
            hint!=null -> hint!!.message
            detected && automatic -> "Hold steady"
            detected -> "Page detected"
            else -> "Fit all four edges in the frame"
        },color=Color.White,modifier=Modifier.padding(12.dp))
        Button(enabled=ready && !taking,onClick={ shoot() },modifier=Modifier.padding(bottom=20.dp).height(60.dp)) {
            Text("Capture page")
        }
    }
}
