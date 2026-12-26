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
                 val focalHint: Double? = null, val smoothWrinkles: Boolean = true, val readText: Boolean = false) {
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
    var busyCancellable by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var folder by mutableStateOf("")
    var language by mutableStateOf(Language.ENGLISH)
    var ocrEnabled by mutableStateOf(false)
    var importRemaining by mutableIntStateOf(0)
    var batchCount by mutableIntStateOf(0)
    private var manipuri = false
    private var releaseJob: Job? = null
    private var activeJob: Job? = null
    private val importQueue = ArrayDeque<Uri>()
    private var pendingNextImport: Uri? = null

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

    fun cancelBusy() {
        if (!busyCancellable) return
        activeJob?.cancel()
    }

    private fun task(label: String, cancellable: Boolean = false, block: suspend ()->Unit) {
        if (busy!=null) return
        busy = label
        busyCancellable = cancellable
        activeJob = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) {
                if (cancellable) message = "Cancelled"
                throw e
            }
            catch (e: Exception) { message = e.localizedMessage ?: "Unable to complete this action" }
            finally {
                busy = null
                busyCancellable = false
                activeJob = null
                val next = pendingNextImport
                pendingNextImport = null
                if (next != null) importPhoto(next)
            }
        }
    }

    fun importPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        importQueue.clear()
        for (i in 1 until uris.size) importQueue.addLast(uris[i])
        importRemaining = importQueue.size
        importPhoto(uris.first())
    }

    fun importPhoto(uri: Uri) = task("Opening image", cancellable = true) {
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

    fun discardDraft(clearQueue: Boolean = false) {
        draft = null
        if (clearQueue) {
            importQueue.clear()
            importRemaining = 0
            return
        }
        val next = importQueue.removeFirstOrNull()
        importRemaining = importQueue.size
        if (next != null) importPhoto(next)
    }

    fun capture(file: File) = task("Finding edges", cancellable = true) {
        camera = false
        try { open(file) } finally { file.delete() }
    }

    fun batchCapture(file: File, onComplete: () -> Unit = {}) = task("Adding page to batch", cancellable = true) {
        val id = UUID.randomUUID().toString()
        val imageFile = PendingPhoto(app.photo(id))
        var committed = false
        try {
            val bitmap = withContext(Dispatchers.Default) {
                val device = app.getSystemService(android.app.ActivityManager::class.java)
                val side = scanLimit(device.memoryClass, device.isLowRamDevice)
                val raw = decode(file, side)
                val corners = detect(raw) ?: frame
                val hint = cameraHint(file, raw)
                try {
                    process(raw, corners, Filter.SMART, PaperShape.AUTO, hint, true)
                } finally {
                    raw.recycle()
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    imageFile.write { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
                }
            } finally {
                bitmap.recycle()
            }
            val existing = selected
            val docId = existing ?: UUID.randomUUID().toString()
            val doc = if (existing != null) null else Document(
                docId,
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("'Scan' · d MMM yyyy · HH:mm")),
                folder
            )
            busyCancellable = false
            withContext(NonCancellable) {
                db.withTransaction {
                    if (doc != null) library.insert(doc)
                    else check(library.touch(docId, System.currentTimeMillis()) == 1) { "Document was removed" }
                    library.insert(Page(id, docId, library.nextPosition(docId), language.code, "", ""))
                    imageFile.publish()
                }
                committed = true
            }
            selected = docId
            current = id
            batchCount++
            onComplete()
        } finally {
            file.delete()
            if (!committed) imageFile.discard()
        }
    }

    private suspend fun open(file: File) {
        draft = withContext(Dispatchers.IO) {
            val device = app.getSystemService(android.app.ActivityManager::class.java)
            val side = scanLimit(device.memoryClass,device.isLowRamDevice)
            val image = decode(file,side)
            val automatic = detect(image)
            Draft(image, automatic ?: frame, language=language, manipuri=manipuri, autoCorners=automatic,
                focalHint=cameraHint(file,image), readText=ocrEnabled)
        }
    }

    fun turn(d: Draft) = task("Rotating", cancellable = true) {
        val stayOnReview = d.result != null
        val next = withContext(Dispatchers.Default) {
            val rotated = rotate(d.image)
            val corners = rotateCorners(d.corners)
            val auto = d.autoCorners?.let(::rotateCorners)
            val updated = d.copy(image = rotated, corners = corners, autoCorners = auto, result = null)
            if (stayOnReview) updated.copy(result = process(rotated, corners, d.filter, d.shape, d.focalHint, d.smoothWrinkles))
            else updated
        }
        draft = next
    }

    fun preview(d: Draft) = task("Preparing page", cancellable = true) {
        draft = d.copy(result=withContext(Dispatchers.Default) {
            process(d.image,d.corners,d.filter,d.shape,d.focalHint,d.smoothWrinkles)
        })
    }

    fun commit(d: Draft, runOcr: Boolean = d.readText) = task(
        when {
            !runOcr -> "Saving page"
            d.manipuri -> "Reading Manipuri in Bengali script"
            else -> "Reading ${d.language.label} text"
        },
        cancellable = true
    ) {
        val bitmap = requireNotNull(d.result)
        val existing = selected
        val docId = existing ?: UUID.randomUUID().toString()
        val doc = if (existing != null) null else Document(docId,
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("'Scan' · d MMM yyyy · HH:mm")),folder)
        val id = UUID.randomUUID().toString()
        val image = PendingPhoto(app.photo(id))
        var committed = false
        try {
            if (runOcr) releaseJob?.cancel()
            val ocr = try {
                withContext(Dispatchers.IO) {
                    image.write { check(bitmap.compress(Bitmap.CompressFormat.JPEG,96,it)) }
                    if (!runOcr) null
                    else try {
                        if (d.manipuri) OfflineReader.readManipuri(app,bitmap)
                        else OfflineReader.read(app,bitmap,d.language)
                    } catch (_: Exception) { null }
                }
            } finally { if (runOcr) releaseAfterBatch() }
            val text = ocr?.text.orEmpty()
            // Once the transaction starts, do not let cancellation separate a committed
            // row from its JPEG. Cancellation during OCR still cleans up the file.
            busyCancellable = false
            withContext(NonCancellable) {
                db.withTransaction {
                    if (doc != null) library.insert(doc)
                    else check(library.touch(docId,System.currentTimeMillis()) == 1) { "Document was removed" }
                    library.insert(Page(id,docId,library.nextPosition(docId),d.language.code,text,ocr?.boxes.orEmpty()))
                    image.publish()
                }
                committed = true
            }
            ocrEnabled = runOcr
            language = d.language
            manipuri = d.manipuri
            selected = docId
            current = id
            draft = null
            val nextUri = importQueue.removeFirstOrNull()
            importRemaining = importQueue.size
            if (nextUri != null) {
                pendingNextImport = nextUri
            } else if (!runOcr) {
                // Saved cleanly without OCR; user can run Read text anytime in Detail.
            } else if (d.manipuri && MayekScript.hasSource(text)) reviewMayekId=id
            else if (ocr==null) message = "Image saved. Text recognition failed. Retry from the text editor."
            else if (text.isBlank()) message = "Image saved. No text found."
            else if (d.manipuri) message = "No Bengali script found. Check the recognized text."
        } finally {
            if (!committed) image.discard()
        }
    }

    fun rename(doc: Document, onSaved: () -> Unit) = task("Saving") {
        check(library.rename(doc.copy(modified=System.currentTimeMillis())) == 1) { "Document was removed" }
        folder = doc.folder
        onSaved()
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

    fun reread(page: Page, lang: Language, preview: (Page)->Unit) = task("Running deep OCR", cancellable = true) {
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

    fun output(scan: Scan,page: Page,format: Format,uri: Uri?,
               quality: PdfQuality = PdfQuality.ORIGINAL, share: (File)->Unit) = task("Exporting", cancellable = true) {
        val target = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir,"exports/${UUID.randomUUID()}").apply { mkdirs() }
            val file = File(dir,format.fileName(scan.doc.title))
            var readyToShare = false
            try {
                file.outputStream().use { export(app,scan,page,format,it,quality) }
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
            cleanTemporaryScans(app.filesDir,app.cacheDir)
        }
    }
}
