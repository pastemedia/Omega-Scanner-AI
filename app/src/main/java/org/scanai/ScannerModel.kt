package org.scanai

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

data class Draft(val image: Bitmap, val corners: List<Corner>, val filter: Filter = Filter.SMART,
                 val language: Language = Language.ENGLISH, val result: Bitmap? = null, val manipuri: Boolean = false,
                 val autoCorners: List<Corner>? = null, val shape: PaperShape = PaperShape.AUTO,
                 val focalHint: Double? = null, val smoothWrinkles: Boolean = true) {
    init {
        require(!manipuri || language == Language.BENGALI) { "Conversion requires Bengali-script input" }
    }
}

class ScannerModel(val app: Application) : AndroidViewModel(app) {
    private val db = Room.databaseBuilder(app,DatabaseStore::class.java,"library.db").addMigrations(addMayek).build()
    private val library = db.library()
    internal val review = ReviewState()
    val summaries = library.summaries()
    fun scan(id: String) = library.watch(id)
    fun matchingPages(term: String) = flow {
        if (term.isEmpty()) emit(emptySet())
        else {
            delay(150)
            emitAll(library.matchingPages(term).map { it.toSet() })
        }
    }
    var selected by mutableStateOf<String?>(null)
    var reviewMayekId by mutableStateOf<String?>(null)
    var current by mutableStateOf<String?>(null)
    var camera by mutableStateOf(false)
    var draft by mutableStateOf<Draft?>(null)
    var busy by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var folder by mutableStateOf("")
    var language by mutableStateOf(Language.ENGLISH)
    private var manipuri = false
    private var releaseJob: Job? = null

    private fun releaseAfterBatch() {
        releaseJob?.cancel()
        releaseJob = viewModelScope.launch(Dispatchers.Default) {
            delay(60_000)
            OfflineReader.release()
        }
    }

    override fun onCleared() {
        // Do not wait for native recognition on the UI thread.
        java.util.concurrent.ForkJoinPool.commonPool().execute { OfflineReader.release() }
        super.onCleared()
    }

    private fun task(label: String, block: suspend ()->Unit) {
        if (busy!=null) return
        busy = label
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.localizedMessage ?: "Unable to complete this action" }
            finally { busy = null }
        }
    }

    fun importPhoto(uri: Uri) = task("Opening image") {
        val file = File.createTempFile("import",".jpg",app.cacheDir)
        try {
            withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openInputStream(uri)).use { src ->
                    file.outputStream().use { src.copyTo(it) }
                }
            }
            open(file)
        } finally { file.delete() }
    }

    fun capture(file: File) = task("Finding edges") {
        camera = false
        try { open(file) } finally { file.delete() }
    }

    private suspend fun open(file: File) {
        draft = withContext(Dispatchers.IO) {
            val device = app.getSystemService(android.app.ActivityManager::class.java)
            val side = scanLimit(device.memoryClass,device.isLowRamDevice)
            val image = decode(file,side)
            val automatic = detect(image)
            Draft(image, automatic ?: frame, language=language, manipuri=manipuri, autoCorners=automatic,
                focalHint=cameraHint(file,image))
        }
    }

    fun turn(d: Draft) = task("Rotating") {
        val rotated = withContext(Dispatchers.Default) { rotate(d.image) }
        draft = d.copy(image=rotated,corners=rotateCorners(d.corners),
            autoCorners=d.autoCorners?.let(::rotateCorners),result=null)
    }

    fun preview(d: Draft) = task("Preparing page") {
        draft = d.copy(result=withContext(Dispatchers.Default) {
            process(d.image,d.corners,d.filter,d.shape,d.focalHint,d.smoothWrinkles)
        })
    }

    fun commit(d: Draft) = task(if (d.manipuri) "Reading Manipuri in Bengali script" else "Reading ${d.language.label} text") {
        val bitmap = requireNotNull(d.result)
        val existing = selected
        val docId = existing ?: UUID.randomUUID().toString()
        val doc = if (existing != null) null else Document(docId,
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("'Scan' · d MMM yyyy HHmmss")),folder)
        val id = UUID.randomUUID().toString()
        val file = app.photo(id)
        var committed = false
        try {
            releaseJob?.cancel()
            val ocr = try {
                withContext(Dispatchers.IO) {
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,96,it)) }
                    try {
                        if (d.manipuri) OfflineReader.readManipuri(app,bitmap)
                        else OfflineReader.read(app,bitmap,d.language)
                    } catch (_: Exception) { null }
                }
            } finally { releaseAfterBatch() }
            val text = ocr?.text.orEmpty()
            // Once the transaction starts, do not let cancellation separate a committed
            // row from its JPEG. Cancellation during OCR still cleans up the file.
            withContext(NonCancellable) {
                db.withTransaction {
                    if (doc != null) library.insert(doc)
                    else check(library.touch(docId,System.currentTimeMillis()) == 1) { "Document was removed" }
                    library.insert(Page(id,docId,library.nextPosition(docId),d.language.code,text,ocr?.boxes.orEmpty()))
                }
                committed = true
            }
            language = d.language
            manipuri = d.manipuri
            selected = docId
            current = id
            draft = null
            if (d.manipuri && MayekScript.hasSource(text)) reviewMayekId=id
            else if (ocr==null) message = "Image saved. Text recognition failed. Retry from the text editor."
            else if (text.isBlank()) message = "Image saved. No text found."
            else if (d.manipuri) message = "No Bengali script found. Check the recognized text."
        } finally {
            if (!committed) file.delete()
        }
    }

    fun rename(doc: Document) = task("Saving") {
        check(library.rename(doc.copy(modified=System.currentTimeMillis())) == 1) { "Document was removed" }
        folder = doc.folder
    }

    fun update(page: Page, onSaved: () -> Unit) = task("Saving text") {
        db.withTransaction {
            check(library.updateText(page.id,page.text,page.boxes,page.language) == 1) { "Page was removed" }
            library.touch(page.documentId,System.currentTimeMillis())
        }
        onSaved()
    }

    fun saveMayek(page: Page, text: String?, onSaved: () -> Unit) = task("Saving Meitei Mayek") {
        db.withTransaction {
            val draft = text?.takeIf { it.isNotBlank() }
            check(library.updateMayek(page.id,page.text,draft) == 1) { "Page changed. Check the source text." }
            library.touch(page.documentId,System.currentTimeMillis())
        }
        onSaved()
        message=if (text.isNullOrBlank()) "Conversion removed" else "Meitei Mayek saved separately"
    }

    fun reread(page: Page, lang: Language, preview: (Page)->Unit) = task("Running deep OCR") {
        releaseJob?.cancel()
        val result = try {
            withContext(Dispatchers.IO) {
                val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeFile(app.photo(page.id).path))
                try { OfflineReader.precise(app,bitmap,lang) } finally { bitmap.recycle() }
            }
        } finally { releaseAfterBatch() }
        if (result.text.isBlank()) message = "No text found. Previous text retained."
        else preview(page.copy(language=lang.code,text=result.text,boxes=result.boxes))
    }

    fun move(scan: Scan, from: Int, to: Int) = task("Reordering") {
        val sourceId = scan.pages[from].id
        val targetId = scan.pages[to].id
        db.withTransaction {
            val ids = library.orderedIds(scan.doc.id).toMutableList()
            val start = ids.indexOf(sourceId)
            val end = ids.indexOf(targetId)
            check(start >= 0 && end >= 0) { "Page order changed" }
            ids.add(end,ids.removeAt(start))
            for (i in minOf(start,end)..maxOf(start,end)) library.setPosition(ids[i],i)
            library.touch(scan.doc.id,System.currentTimeMillis())
        }
    }

    fun remove(scan: Scan, page: Page?) = task("Deleting") {
        val docId = scan.doc.id
        val keep = withContext(Dispatchers.IO + NonCancellable) {
            val ids = db.withTransaction {
                val all = library.orderedIds(docId)
                if (page == null || all.size == 1 && all.first() == page.id) {
                    library.delete(scan.doc)
                } else {
                    val index = all.indexOf(page.id)
                    check(index >= 0) { "Page was removed" }
                    library.delete(page)
                    library.shiftLeft(docId,index)
                    library.touch(docId,System.currentTimeMillis())
                }
                all
            }
            for (id in ids) if (page == null || page.id == id) app.photo(id).delete()
            if (page == null) emptyList() else ids.filterNot { it == page.id }
        }
        if (keep.isEmpty()) selected=null
        current=keep.firstOrNull()
    }

    fun output(scan: Scan,page: Page,format: Format,uri: Uri?,share: (File)->Unit) = task("Exporting") {
        val target = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir,"exports/${UUID.randomUUID()}").apply { mkdirs() }
            val file = File(dir,format.fileName(scan.doc.title))
            var readyToShare = false
            try {
                file.outputStream().use { export(app,scan,page,format,it) }
                if (uri!=null) requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
                readyToShare = uri == null
                file
            } finally { if (!readyToShare) dir.deleteRecursively() }
        }
        if (uri==null) share(target) else message="Saved ${target.name}"
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            File(app.cacheDir,"exports").listFiles()?.filter {
                System.currentTimeMillis()-it.lastModified()>86400000
            }?.forEach { it.deleteRecursively() }
        }
    }
}
