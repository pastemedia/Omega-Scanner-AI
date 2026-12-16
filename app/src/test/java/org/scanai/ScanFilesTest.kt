package org.scanai

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

class ScanFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun newImageIsPublishedOnlyAtCommitAndCanBeRolledBack() {
        val target = File(tmp.root, "page.jpg")
        val image = PendingPhoto(target)
        image.write { it.write(41) }
        assertFalse(target.exists())
        image.publish()
        assertArrayEquals(byteArrayOf(41), target.readBytes())
        assertEquals(listOf("page.jpg"), tmp.root.list()?.toList())
        image.discard()
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test fun failedWriteOrCollisionCannotDeleteExistingScan() {
        val target = tmp.newFile("page.jpg").apply { writeText("saved") }
        val interrupted = PendingPhoto(target)
        assertThrows(IOException::class.java) {
            interrupted.write { it.write(1); throw IOException("Full storage") }
        }
        interrupted.discard()
        val duplicate = PendingPhoto(target)
        duplicate.write { it.write(2) }
        assertThrows(IllegalStateException::class.java) { duplicate.publish() }
        duplicate.discard()
        assertEquals("saved", target.readText())
        assertEquals(listOf("page.jpg"), tmp.root.list()?.toList())
    }

    @Test fun cleanupOnlyAgesAbandonedInputsStagingAndShareFiles() {
        val files = tmp.newFolder("files")
        val cache = tmp.newFolder("cache")
        val now = System.currentTimeMillis()
        fun old(file: File) = file.apply { assertTrue(setLastModified(now - 90_000_000L)) }
        fun fixture(folder: File, name: String) = File(folder, name).apply { writeText("data") }

        val page = File(files, UUID.randomUUID().toString() + ".jpg")
        PendingPhoto(page).write { it.write(3) }
        val pending = old(files.listFiles()!!.single())
        val active = PendingPhoto(page).apply { write { it.write(4) } }
        val shared = tmp.newFolder("cache", "exports", UUID.randomUUID().toString())
        val expired = listOf(pending,old(fixture(cache,"capture-12.jpg")),
            old(File.createTempFile("import",".jpg",cache)),old(fixture(shared,"Copy.pdf")),old(shared))
        val keep = listOf(old(fixture(files,"archived.jpg")), old(fixture(files,".scanai-other.pending")),
            old(fixture(cache,"capture-not-a-number.jpg")), fixture(cache,"capture-44.jpg"),
            old(fixture(shared.parentFile!!,"notes.pdf")))

        cleanTemporaryScans(files,cache,now)
        expired.forEach { assertFalse(it.name,it.exists()) }
        keep.forEach { assertTrue(it.name,it.exists()) }
        active.publish()
        old(page)
        cleanTemporaryScans(files,cache,now)
        assertArrayEquals(byteArrayOf(4), page.readBytes())
    }
}
