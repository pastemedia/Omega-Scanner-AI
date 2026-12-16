package org.scanai

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

// Keep the compressed photo private and identifiable as temporary throughout
// OCR. Publish as the last step inside the Room transaction, on the same volume.
internal class PendingPhoto(private val target: File) {
    private var owned: File? = null

    fun write(encode: (OutputStream) -> Unit) {
        check(owned == null)
        val temp = File.createTempFile(".scanai-", ".pending", requireNotNull(target.parentFile))
        owned = temp
        temp.outputStream().use(encode)
    }

    fun publish() {
        check(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "Page image already exists" }
        Files.move(checkNotNull(owned).toPath(), target.toPath(), ATOMIC_MOVE)
        owned = target
    }

    // If the transaction failed after the move, discard the new JPEG as well.
    fun discard() { owned?.delete() }
}

private val pendingFile = Regex("""\.scanai--?[0-9]{1,20}\.pending""")
private val inputFile = Regex("""(?:import|capture-)-?[0-9]{1,20}\.jpg""")
private val exportId = Regex("""[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}""")
private val exportedFile = Regex(""".+\.(?:pdf|jpg|txt)""")

// Process death can bypass finally blocks. Never use the age of a saved JPEG
// to infer whether the user still needs it. Only known temporary names qualify.
internal fun cleanTemporaryScans(files: File, cache: File, now: Long = System.currentTimeMillis()) {
    val cutoff = now - 86_400_000L
    fun expired(file: File) = file.lastModified() in 1L until cutoff
    fun clean(folder: File, pattern: Regex) {
        folder.listFiles { _, name -> pattern.matches(name) }?.forEach {
            if (Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) && expired(it)) it.delete()
        }
    }
    clean(files, pendingFile)
    clean(cache, inputFile)
    val exports = File(cache, "exports")
    if (!Files.isDirectory(exports.toPath(), NOFOLLOW_LINKS)) return
    exports.listFiles { _, name -> exportId.matches(name) }?.forEach { dir ->
        if (Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS) && expired(dir)) {
            clean(dir, exportedFile)
            dir.delete()
        }
    }
}
