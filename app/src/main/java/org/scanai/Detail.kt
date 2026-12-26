package org.scanai

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File

private enum class Panel { RENAME, DELETE, EXPORT }

// The scanner ViewModel retains one open review through rotation, including the
// target of an in-flight OCR callback. Keep full page text out of saved bundles.
internal class ReviewState {
    var active by mutableStateOf<ReviewSession?>(null)
        private set

    fun open(page: Page, convert: Boolean = false) { active = ReviewSession(page, convert) }
    fun close(session: ReviewSession) {
        if (active === session) active = null
    }
}

internal class ReviewSession(val page: Page, convert: Boolean) {
    val draft = if (convert) MayekScript.convert(page.text) else null
    val initial = if (convert) page.mayek ?: requireNotNull(draft).text else page.text
    val edits = mutableStateOf(initial)
    val result = mutableStateOf<Page?>(null)
    val resultEdits = mutableStateOf("")
    val comparing = mutableStateOf(false)
    val language = mutableStateOf(Language.entries.firstOrNull { it.code == page.language } ?: Language.ENGLISH)
    val editedResult get() = result.value?.text?.let { it != resultEdits.value } == true
    val editedOriginal get() = edits.value != initial

    fun receive(alternative: Page) {
        if (alternative.id != page.id) return
        result.value = alternative
        resultEdits.value = alternative.text
        comparing.value = true
    }
}

@Composable
fun Detail(vm: ScannerModel,scan: Scan,camera: ()->Unit,pick: ()->Unit) {
    val context=LocalContext.current
    val clipboard=LocalClipboardManager.current
    val doc=scan.doc
    val pages=scan.pages
    val page=pages.find { it.id==vm.current } ?: pages.firstOrNull() ?: return
    val index=pages.indexOf(page)
    val issues=remember(page) { uncertainLines(page.text,page.boxes).size }
    val zoom=remember(page.id) { PageZoom() }
    val pagerState=rememberPagerState(initialPage = index.coerceAtLeast(0)) { pages.size }
    LaunchedEffect(index, pages.size) {
        if (index in pages.indices && pagerState.currentPage != index) {
            pagerState.animateScrollToPage(index)
        }
    }
    LaunchedEffect(pagerState.settledPage, pages) {
        pages.getOrNull(pagerState.settledPage)?.let { settled ->
            if (vm.current != settled.id) vm.current = settled.id
        }
    }
    var panel by rememberSaveable(page.id) { mutableStateOf<Panel?>(null) }
    var format by rememberSaveable(page.id) { mutableStateOf(Format.PDF) }
    var pdfQuality by rememberSaveable(doc.id) { mutableStateOf(PdfQuality.ORIGINAL) }
    var pendingPage by rememberSaveable(doc.id) { mutableStateOf<String?>(null) }
    var pendingFormat by rememberSaveable(doc.id) { mutableStateOf<Format?>(null) }
    var pendingQuality by rememberSaveable(doc.id) { mutableStateOf(PdfQuality.ORIGINAL) }
    val hasMayek = remember(pages) { pages.any { it.mayek != null } }
    val stale = remember(pages) { pages.filter { it.mayekNeedsReview }.map { it.position+1 } }
    val canConvert = remember(page) { page.mayek != null || MayekScript.hasSource(page.text) }
    LaunchedEffect(vm.reviewMayekId,page.id) {
        vm.review.active?.takeIf { it.page.id != page.id }?.let(vm.review::close)
        if (vm.reviewMayekId==page.id && canConvert) {
            vm.reviewMayekId=null
            vm.review.open(page,convert=true)
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val requested = pendingFormat
        val quality = pendingQuality
        val original = pages.find { it.id == pendingPage }
        pendingFormat = null
        pendingPage = null
        if (result.resultCode == android.app.Activity.RESULT_OK) result.data?.data?.let { uri ->
            if (requested == null || original == null || (requested.converted && (!hasMayek || stale.isNotEmpty()))) {
                vm.message = "The scan changed. Review it and export again."
            } else vm.output(scan,original,requested,uri,quality) {}
        }
    }
    fun share(file: File, selected: Format) {
        val uri=FileProvider.getUriForFile(context,"org.scanai.files",file)
        val intent=Intent(Intent.ACTION_SEND).apply {
            type=selected.mime
            putExtra(Intent.EXTRA_STREAM,uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent,"Share scan"))
    }
    fun close() { panel=null }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(6.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick={vm.selected=null}) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft,"Library") }
            Text(doc.title,Modifier.weight(1f).clickable { panel=Panel.RENAME },maxLines=1,
                overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold,fontFamily=documentFont(doc.title))
            TextButton(onClick=zoom::toggle) { Text(if (zoom.scale > 1f) "Fit" else "Zoom") }
            IconButton(onClick={panel=Panel.RENAME}) { Icon(Icons.Default.Edit,"Rename and organize") }
            IconButton(onClick={panel=Panel.DELETE}) { Icon(Icons.Default.Delete,"Delete") }
        }
        PageLayout(Modifier.fillMaxWidth().weight(1f),page={ area ->
            if (pages.size > 1) {
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = zoom.scale <= 1.01f,
                    modifier = area
                ) { pageIdx ->
                    val item = pages[pageIdx]
                    if (item.id == page.id) ZoomPage(item, Modifier.fillMaxSize(), zoom)
                    else ZoomPage(item, Modifier.fillMaxSize())
                }
            } else {
                ZoomPage(page, area, zoom)
            }
        }) {
            if (pages.size>1) {
                val state=rememberLazyListState()
                LaunchedEffect(index) { state.animateScrollToItem(index) }
                LazyRow(Modifier.padding(top=10.dp),state=state,contentPadding=PaddingValues(horizontal=16.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(pages,key={it.id}) { p ->
                        val shape=RoundedCornerShape(6.dp)
                        SavedImage(p,Modifier.size(44.dp,58.dp).clip(shape).clickable {vm.current=p.id}
                            .then(if (p==page) Modifier.border(2.dp,MaterialTheme.colorScheme.primary,shape) else Modifier))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                if (pages.size>1) TextButton(enabled=index>0,onClick={vm.move(scan,index,index-1)}) { Text("Move left") }
                Text("Page ${index+1} of ${pages.size}",Modifier.padding(8.dp))
                if (pages.size>1) TextButton(enabled=index<pages.lastIndex,onClick={vm.move(scan,index,index+1)}) { Text("Move right") }
            }
            if (canConvert) {
                TextButton(onClick={vm.review.open(page,convert=true)},modifier=Modifier.align(Alignment.CenterHorizontally)) {
                    Text(when {
                        page.mayekNeedsReview -> "Check Meitei Mayek · source changed"
                        page.mayek!=null -> "View Meitei Mayek"
                        else -> "Convert Manipuri to Meitei Mayek"
                    })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick={vm.review.open(page)},modifier=Modifier.weight(1f)) {
                    Text(when {
                        issues > 0 -> "Review ($issues)"
                        page.text.isBlank() -> "Read text"
                        else -> "Edit text"
                    })
                }
                if (page.text.isNotBlank()) {
                    OutlinedButton(onClick={
                        clipboard.setText(AnnotatedString(page.text))
                        if (android.os.Build.VERSION.SDK_INT < 33) {
                            Toast.makeText(context, "Text copied", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("Copy") }
                }
                FilledTonalButton(onClick={format=Format.PDF; panel=Panel.EXPORT},modifier=Modifier.weight(1f)) { Text("Export") }
            }
            ScanButtons("Add page",camera,pick)
        }
    }
    vm.review.active?.takeIf { it.page.id == page.id }?.let { session ->
        val closeReview = { vm.review.close(session) }
        if (session.draft != null) MayekReview(vm,session,closeReview)
        else ReviewText(vm,session,closeReview)
    }
    when (panel) {
        Panel.RENAME -> {
            var title by rememberSaveable { mutableStateOf(doc.title) }
            var folder by rememberSaveable { mutableStateOf(doc.folder) }
            AlertDialog(onDismissRequest=::close,title={Text("Organize scan")},text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title,{title=it},label={Text("Name")},singleLine=true,
                        textStyle=MaterialTheme.typography.bodyLarge.copy(fontFamily=documentFont(title)))
                    OutlinedTextField(folder,{folder=it},label={Text("Folder (optional)")},singleLine=true,
                        textStyle=MaterialTheme.typography.bodyLarge.copy(fontFamily=documentFont(folder)))
                }
            },confirmButton={ TextButton(enabled=title.isNotBlank(),onClick={
                vm.rename(doc.copy(title=title.trim(),folder=folder.trim()),::close)
            }) { Text("Save") } },dismissButton={ TextButton(onClick=::close) { Text("Cancel") } })
        }
        Panel.DELETE -> AlertDialog(onDismissRequest=::close,title={Text("Delete from this device?")},
            text={Text("This permanently removes the selected pages and their text.")},
            confirmButton={ Column {
                if (pages.size>1) TextButton(onClick={vm.remove(scan,page);close()}) { Text("Delete page ${index+1}") }
                TextButton(onClick={vm.remove(scan,null);close()}) { Text("Delete document",color=MaterialTheme.colorScheme.error) }
            } },dismissButton={TextButton(onClick=::close){Text("Cancel")}})
        Panel.EXPORT -> AlertDialog(onDismissRequest=::close,title={Text("Export scan")},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Format.entries.filter { !it.converted || hasMayek }.forEach { f ->
                    Row(Modifier.fillMaxWidth().clickable {format=f},verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(format==f,onClick={format=f})
                        Text(f.title)
                    }
                }
                if (format == Format.PDF || format == Format.MAYEK_PDF) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("PDF size", style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(bottom = 4.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PdfQuality.entries.forEach { q ->
                            FilterChip(selected = pdfQuality == q, onClick = { pdfQuality = q },
                                label = { Text(q.label) })
                        }
                    }
                }
                if (!format.converted && format!=Format.JPEG && pages.any { it.language == Language.MAYEK.code }) {
                    Text("Includes text read directly from printed Meitei Mayek. Check the recognition before sharing.")
                }
                if (format.converted) {
                    if (stale.isNotEmpty()) {
                        Text("Review the saved Mayek text on pages ${stale.joinToString()} before export.",
                            color=MaterialTheme.colorScheme.error)
                    } else {
                        if (format==Format.MAYEK_PDF)
                            Text("The scan stays visible. Search and copy use the saved Meitei Mayek text.")
                        if (pages.any { it.mayek==null })
                            Text("Pages without a saved conversion keep their original text.")
                    }
                }
                if (format!=Format.JPEG && pages.any { it.text.isBlank() && (!format.converted || it.mayek==null) })
                    Text("Some pages have no OCR text yet (images will still export).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },confirmButton={TextButton(enabled=!format.converted || (hasMayek && stale.isEmpty()),onClick={
            pendingPage=page.id
            pendingFormat=format
            pendingQuality=pdfQuality
            close()
            save.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type=format.mime
                putExtra(Intent.EXTRA_TITLE,format.fileName(doc.title))
            })
        }) { Text("Save as…") }},dismissButton={TextButton(enabled=!format.converted || (hasMayek && stale.isEmpty()),onClick={
            val selected = format
            val quality = pdfQuality
            close()
            vm.output(scan,page,selected,null,quality) { share(it,selected) }
        }) { Text("Share") }})
        null -> Unit
    }
}
