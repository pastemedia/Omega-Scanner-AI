package org.scanai

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Resolve an APK model against the private copy left by earlier installs. */
internal class ModelStore(private val root: File, private val open: (String) -> InputStream) {
    private val hashes = open("models.sha256").bufferedReader().useLines { lines ->
        lines.filter { it.isNotBlank() }.associate {
            it.substringAfter("  ") to it.substringBefore("  ")
        }
    }
    private val verified = mutableMapOf<String, Pair<Long, Long>>()

    // Reads run under OfflineReader's lock. Avoid rehashing warm models when switching scripts.
    fun ensure(path: String) {
        val expected = hashes.getValue(path)
        val target = File(root,path)
        if (target.isFile && verified[path] == (target.length() to target.lastModified())) return
        if (!target.isFile || target.sha256() != expected) {
            val dir = requireNotNull(target.parentFile)
            dir.mkdirs()
            val tmp = File.createTempFile("model",".tmp",dir)
            try {
                open(path).use { input -> tmp.outputStream().use { input.copyTo(it,64*1024) } }
                check(tmp.sha256() == expected) { "Could not verify the bundled text model" }
                Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }
        verified[path] = target.length() to target.lastModified()
    }
}

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64*1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer,0,count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
