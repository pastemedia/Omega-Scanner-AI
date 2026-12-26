package org.scanai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import org.opencv.android.OpenCVLoader
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val model by viewModels<ScannerModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialized = OpenCVLoader.initLocal()
        setContent {
            val palette = if (isSystemInDarkTheme()) darkColorScheme(
                primary=Color(0xFF96E6CB),onPrimary=Color(0xFF00382B),
                background=Color(0xFF101816),surface=Color(0xFF16201D),surfaceVariant=Color(0xFF253730))
            else lightColorScheme(primary=Color(0xFF146252),background=Color(0xFFF5F7F3),
                surface=Color.White,surfaceVariant=Color(0xFFE4EEE8),secondaryContainer=Color(0xFFC8EEDF))
            MaterialTheme(colorScheme=palette) {
                Surface(Modifier.fillMaxSize(),color=palette.background) {
                    Box(Modifier.safeDrawingPadding().imePadding()) {
                        if (initialized) App(model) else Text("Image processing unavailable on this device.")
                    }
                }
            }
        }
    }
}

@Composable
private fun App(vm: ScannerModel) {
    val selected = vm.selected
    val context = LocalContext.current
    var cameraDenied by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) {
            vm.batchCount = 0
            vm.camera = true
        } else {
            cameraDenied = true
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importPhotos(uris)
    }
    val camera = {
        if (ContextCompat.checkSelfPermission(context,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) {
            vm.batchCount = 0
            vm.camera = true
        } else permission.launch(Manifest.permission.CAMERA)
    }
    val importImage = { pick.launch(arrayOf("image/*")) }
    val draft = vm.draft
    fun back() {
        when {
            vm.busy!=null -> vm.cancelBusy()
            draft?.result!=null -> vm.draft=draft.copy(result=null)
            draft!=null -> confirmDiscard = true
            vm.camera -> {
                vm.camera = false
                vm.batchCount = 0
            }
            else -> vm.selected=null
        }
    }
    BackHandler(vm.camera || draft!=null || vm.selected!=null || vm.busy!=null) { back() }
    when {
        draft!=null -> Editor(vm,draft,::back)
        vm.camera -> CameraScreen(vm)
        selected!=null -> key(selected) {
            val scan by remember(selected) { vm.scan(selected) }.collectAsStateWithLifecycle(initialValue = null)
            scan?.let { Detail(vm,it,camera,importImage) }
                ?: Box(Modifier.fillMaxSize(), contentAlignment=Alignment.Center) { CircularProgressIndicator() }
        }
        else -> LibraryScreen(vm,camera,importImage)
    }
    if (confirmDiscard && draft != null) {
        val remaining = vm.importRemaining
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard this scan?") },
            text = {
                Text(if (remaining > 0) "This page will not be saved. $remaining more imported photo${if (remaining > 1) "s are" else " is"} waiting."
                    else "Your crop and captured photo will not be saved.")
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") }
            },
            confirmButton = {
                Row {
                    if (remaining > 0) {
                        TextButton(onClick = {
                            confirmDiscard = false
                            vm.discardDraft(clearQueue = true)
                        }) { Text("Discard all", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = {
                        confirmDiscard = false
                        vm.discardDraft(clearQueue = false)
                    }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
                }
            }
        )
    }
    if (cameraDenied) {
        AlertDialog(
            onDismissRequest = { cameraDenied = false },
            title = { Text("Camera access needed") },
            text = { Text("Allow camera access in Android Settings to scan with your camera, or import an existing photo instead.") },
            dismissButton = {
                TextButton(onClick = {
                    cameraDenied = false
                    importImage()
                }) { Text("Import image") }
            },
            confirmButton = {
                TextButton(onClick = {
                    cameraDenied = false
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                        })
                    }.onFailure {
                        vm.message = "Allow camera access in Settings or import an image."
                    }
                }) { Text("Open Settings") }
            }
        )
    }
    vm.busy?.let { label ->
        Dialog(onDismissRequest={ if (vm.busyCancellable) vm.cancelBusy() }) {
            Surface(shape=RoundedCornerShape(20.dp)) {
                Row(Modifier.padding(start=24.dp,top=20.dp,bottom=20.dp,end=if (vm.busyCancellable) 12.dp else 24.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=3.dp)
                    Text(label,Modifier.padding(start=16.dp).weight(1f, fill = false))
                    if (vm.busyCancellable) {
                        TextButton(onClick = vm::cancelBusy, modifier = Modifier.padding(start = 8.dp)) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(vm.message) {
        vm.message?.let { Toast.makeText(context,it,Toast.LENGTH_LONG).show() }
        vm.message=null
    }
}

@Composable
internal fun documentFont(value: String, mayek: Boolean = false): FontFamily {
    val hasMayek = mayek || value.any { it in '\uabc0'..'\uabff' || it in '\uaae0'..'\uaaff' }
    return if (hasMayek) remember { FontFamily(Font(R.font.mayek)) } else FontFamily.Default
}

@Composable
fun SavedImage(page: Page, modifier: Modifier, size: Int = 220) =
    SavedImage(page.id, page.position, modifier, size)

@Composable
internal fun ZoomPage(page: Page, modifier: Modifier, zoom: PageZoom = remember(page.id) { PageZoom() }) {
    SavedImage(page.id,page.position,modifier,1600,zoom)
}

@Composable
private fun SavedImage(id: String, position: Int, modifier: Modifier, size: Int = 220, zoom: PageZoom? = null) {
    val context = LocalContext.current
    var bitmap by remember(id,size) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(id,size) {
        bitmap = withContext(Dispatchers.IO) {
            try { decode(context.photo(id),size).asImageBitmap() } catch (_: Exception) { null }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center) {
        bitmap?.let {
            val description = "Page ${position+1}"
            if (zoom == null) Image(it,description,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else InspectImage(it,description,zoom,Modifier.fillMaxSize())
        }
    }
}

@Composable
fun ScanButtons(label: String, camera: ()->Unit, pick: ()->Unit) {
    Row(Modifier.fillMaxWidth().padding(16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick=pick,modifier=Modifier.heightIn(min=54.dp)) { Text("Import") }
        Button(onClick=camera,modifier=Modifier.weight(1f).heightIn(min=54.dp)) {
            Icon(Icons.Default.Add,null)
            Text(label,Modifier.padding(start=6.dp),fontWeight=FontWeight.Bold)
        }
    }
}

@Composable
private fun AboutScanAI(close: () -> Unit) {
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text("About ScanAI") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Author", style = MaterialTheme.typography.labelMedium)
                Text("SB Luwang", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                Text("Company", style = MaterialTheme.typography.labelMedium)
                Text("Omega Offset Printers", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                Text("Website", style = MaterialTheme.typography.labelMedium)
                TextButton(contentPadding = PaddingValues(0.dp), onClick = {
                    try {
                        browser.openUri("https://omegaoffsetprinters.in")
                    } catch (_: IllegalArgumentException) {
                        Toast.makeText(context,"No browser available",Toast.LENGTH_SHORT).show()
                    }
                }) { Text("omegaoffsetprinters.in") }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } }
    )
}

@Composable
private fun LibraryScreen(vm: ScannerModel,camera: ()->Unit,pick: ()->Unit) {
    var about by rememberSaveable { mutableStateOf(false) }
    if (about) AboutScanAI { about = false }
    var query by rememberSaveable { mutableStateOf("") }
    val loaded by vm.summaries.collectAsStateWithLifecycle(initialValue = null)
    val scans = loaded.orEmpty()
    val folders = remember(scans) { scans.map { it.doc.folder }.filter { it.isNotEmpty() }.distinct().sorted() }
    LaunchedEffect(loaded,folders) { if (loaded != null && vm.folder !in folders) vm.folder="" }
    val term = query.trim()
    val hits = key(term) {
        val ids by remember(term) { vm.matchingPages(term) }.collectAsStateWithLifecycle(initialValue = null)
        ids
    }
    val documents = remember(scans, vm.folder, term, hits) {
        scans.filter { (vm.folder.isEmpty() || vm.folder==it.doc.folder) &&
            (term.isEmpty() || it.doc.title.contains(term,true) || it.doc.folder.contains(term,true) ||
                hits?.contains(it.doc.id) == true) }
    }
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(Modifier.fillMaxSize()) {
        if (!keyboardOpen) Row(Modifier.padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
            Image(painterResource(R.drawable.logo),null,Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)))
            Text("ScanAI",Modifier.padding(start=10.dp),fontSize=26.sp,fontWeight=FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("On device",color=MaterialTheme.colorScheme.primary,fontSize=13.sp)
            IconButton(onClick = { about = true }) {
                Icon(Icons.Default.Info, contentDescription = "About ScanAI")
            }
        }
        if (scans.isNotEmpty()) {
            OutlinedTextField(query,{query=it},Modifier.padding(horizontal=16.dp).fillMaxWidth(),
                placeholder={Text("Search names and scanned text")},singleLine=true,shape=RoundedCornerShape(18.dp),
                textStyle=MaterialTheme.typography.bodyLarge.copy(fontFamily=documentFont(query)),
                leadingIcon={Icon(Icons.Default.Search,null)},trailingIcon={
                    if (query.isNotEmpty()) IconButton(onClick={query=""}) {
                        Icon(Icons.Default.Close,"Clear search")
                    }
                })
            if (folders.isNotEmpty()) LazyRow(Modifier.padding(top=8.dp),contentPadding=PaddingValues(horizontal=16.dp),
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                items(listOf("")+folders) { f ->
                    FilterChip(vm.folder==f,{vm.folder=f},{ Text(f.ifBlank { "All scans" },fontFamily=documentFont(f)) })
                }
            }
        }
        if (documents.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(26.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                if (loaded == null || term.isNotEmpty() && hits == null) {
                    CircularProgressIndicator()
                } else if (scans.isEmpty()) {
                    Canvas(Modifier.size(176.dp)) {
                        fun p(x: Float,y: Float) = androidx.compose.ui.geometry.Offset(size.width*x,size.height*y)
                        drawCircle(Color(0xFFDBEFE5))
                        drawRoundRect(Color(0xFF91CBB6),p(.28f,.19f),size*.53f,androidx.compose.ui.geometry.CornerRadius(24f))
                        drawRoundRect(Color.White,p(.23f,.23f),androidx.compose.ui.geometry.Size(size.width*.53f,size.height*.61f),
                            androidx.compose.ui.geometry.CornerRadius(24f))
                        repeat(5) { i -> drawLine(Color(0xFF9AAFA8),p(.32f,.35f+i*.09f),
                            p(if(i==4) .52f else .67f,.35f+i*.09f),4.dp.toPx(),StrokeCap.Round) }
                        drawLine(Color(0xFF146252),p(.1f,.49f),p(.9f,.49f),4.dp.toPx(),StrokeCap.Round)
                    }
                    Text("Your first scan",Modifier.padding(top=24.dp),fontSize=25.sp,fontWeight=FontWeight.Bold)
                    Text("Scan or import a page to create a searchable PDF offline. Choose English, Bengali or experimental Meitei Mayek OCR.",
                        Modifier.padding(top=10.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                } else Text("No matching scans")
            }
        } else LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item { Text("Documents  ·  ${documents.size}",fontWeight=FontWeight.SemiBold) }
            items(documents,key={it.doc.id}) { scan ->
                Surface(onClick={ vm.selected=scan.doc.id; vm.current=scan.firstPageId },
                    shape=RoundedCornerShape(18.dp)) {
                    Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                        SavedImage(scan.firstPageId,0,Modifier.size(58.dp,76.dp).clip(RoundedCornerShape(6.dp)))
                        Column(Modifier.weight(1f).padding(horizontal=14.dp)) {
                            Text(scan.doc.title,fontFamily=documentFont(scan.doc.title),
                                fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text("${scan.pageCount} page${if (scan.pageCount>1) "s" else ""} · ${DateFormat.getDateInstance().format(Date(scan.doc.modified))}",
                                fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if (scan.doc.folder.isNotBlank()) Text(scan.doc.folder,fontFamily=documentFont(scan.doc.folder),
                                fontSize=13.sp,color=MaterialTheme.colorScheme.primary)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
                    }
                }
            }
        }
        if (!keyboardOpen) ScanButtons("New scan",camera,pick)
    }
}
