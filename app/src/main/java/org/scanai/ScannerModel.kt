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
                 val language: Language = Language.ENGLISH, val result: Bitmap? = null, val manipuri: Boolean = false) {
    init {
        require(!manipuri || language == Language.BENGALI) { "Conversion requires Bengali-script input" }
    }
}

class ScannerModel(val app: Application) : AndroidViewModel(app) {
    private val db = Room.databaseBuilder(app,DatabaseStore::class.java,"library.db").addMigrations(addMayek).build()
    private val library = db.library()
    val scans = library.all().stateIn(viewModelScope,SharingStarted.Eagerly, emptyList())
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
            val image = decode(file)
            Draft(image, detect(image) ?: frame, language=language, manipuri=manipuri)
        }
    }

    fun turn(d: Draft) = task("Rotating") {
        val rotated = withContext(Dispatchers.Default) { rotate(d.image) }
        draft = d.copy(image=rotated,corners=listOf(3,0,1,2).map {
            val p = d.corners[it]
            Corner(1f-p.y,p.x)
        },result=null)
    }

    fun preview(d: Draft) = task("Preparing page") {
        draft = d.copy(result=withContext(Dispatchers.Default) { process(d.image,d.corners,d.filter) })
    }

    fun commit(d: Draft) = task(if (d.manipuri) "Reading Manipuri in Bengali script" else "Reading ${d.language.label} text") {
        val bitmap = requireNotNull(d.result)
        val existing = scans.value.find { it.doc.id==selected }
        val doc = existing?.doc ?: Document(UUID.randomUUID().toString(),
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("'Scan' · d MMM yyyy HHmmss")),folder)
        val id = UUID.randomUUID().toString()
        val file = app.photo(id)
        try {
            releaseJob?.cancel()
            val ocr = try {
                withContext(Dispatchers.IO) {
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,94,it)) }
                    val precise = if (d.manipuri) try {
                        OfflineReader.precise(app,bitmap,Language.BENGALI)
                    } catch (_: Exception) { null } else null
                    precise?.takeIf { it.text.isNotBlank() } ?: try {
                        OfflineReader.read(app,bitmap,d.language)
                    } catch (_: Exception) { null }
                }
            } finally { releaseAfterBatch() }
            val page = Page(id,doc.id,existing?.entries?.size ?: 0,d.language.code,ocr?.text.orEmpty(),ocr?.boxes.orEmpty())
            db.withTransaction {
                library.save(doc.copy(modified=System.currentTimeMillis()))
                library.save(listOf(page))
            }
            language = d.language
            manipuri = d.manipuri
            selected = doc.id
            current = id
            draft = null
            if (d.manipuri && MayekScript.hasSource(page.text)) reviewMayekId=id
            else if (ocr==null) message = "Image saved. Text recognition failed. Retry from the text editor."
            else if (page.text.isBlank()) message = "Image saved. No text found."
            else if (d.manipuri) message = "No Bengali script found. Check the recognized text."
        } catch (e: Exception) {
            if (e !is CancellationException) file.delete()
            throw e
        }
    }

    fun rename(doc: Document) = task("Saving") {
        library.save(doc.copy(modified=System.currentTimeMillis()))
        folder = doc.folder
    }

    fun update(page: Page) = task("Saving text") { library.save(listOf(page)) }

    fun saveMayek(page: Page, text: String?) = task("Saving Meitei Mayek") {
        db.withTransaction {
            library.save(listOf(page.withMayek(text)))
            library.touch(page.documentId,System.currentTimeMillis())
        }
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
        val pages = scan.pages.toMutableList()
        pages.add(to,pages.removeAt(from))
        library.save(pages.mapIndexed { i,p -> p.copy(position=i) })
    }

    fun remove(scan: Scan, page: Page?) = task("Deleting") {
        val keep = scan.pages.filter { page!=null && it.id!=page.id }
        db.withTransaction {
            if (keep.isEmpty()) library.delete(scan.doc)
            else {
                library.delete(requireNotNull(page))
                library.save(keep.mapIndexed { i,p -> p.copy(position=i) })
            }
        }
        if (keep.isEmpty()) selected=null
        current=keep.firstOrNull()?.id
        withContext(Dispatchers.IO) {
            scan.pages.filter { it !in keep }.forEach { app.photo(it.id).delete() }
        }
    }

    fun output(scan: Scan,page: Page,format: Format,uri: Uri?,share: (File)->Unit) = task("Exporting") {
        val target = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir,"exports/${UUID.randomUUID()}").apply { mkdirs() }
            val file = File(dir,format.fileName(scan.doc.title))
            try {
                file.outputStream().use { export(app,scan,page,format,it) }
                if (uri!=null) requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
                file
            } finally { if (uri!=null) dir.deleteRecursively() }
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
