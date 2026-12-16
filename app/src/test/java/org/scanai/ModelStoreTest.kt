package org.scanai

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val path = "accurate/tessdata/mni.traineddata"

    @Test fun packagedFilesMatchManifest() {
        val assets = File("src/main/assets")
        val entries = File(assets,"models.sha256").readLines().associate {
            it.substringAfter("  ") to it.substringBefore("  ")
        }
        val paths = Language.entries.flatMap {
            listOf("tessdata/${it.code}.traineddata","accurate/tessdata/${it.code}.traineddata")
        }
        assertEquals(paths.toSet(),entries.keys)
        for (name in paths) assertEquals(name,entries[name],File(assets,name).sha256())
    }

    @Test fun replacesStaleOrTruncatedCopyOnceAndReusesValidFile() {
        val asset = temp.newFile().apply { writeText("new") }
        val target = File(temp.root,path).apply { requireNotNull(parentFile).mkdirs(); writeText("old") }
        var copies = 0
        fun store() = ModelStore(temp.root) { name ->
            when (name) {
                "models.sha256" -> "${asset.sha256()}  $path\n".byteInputStream()
                path -> { copies++; asset.inputStream() }
                else -> error(name)
            }
        }
        val models = store()
        models.ensure(path)
        assertEquals("new",target.readText())
        models.ensure(path)
        store().ensure(path)
        assertEquals(1,copies)
        target.writeText("n")
        models.ensure(path)
        assertEquals(2,copies)
        assertEquals("new",target.readText())
        assertEquals(listOf(target),requireNotNull(target.parentFile).listFiles()!!.toList())
    }

    @Test fun damagedAssetLeavesPreviousCopyIntact() {
        val target = File(temp.root,path).apply { requireNotNull(parentFile).mkdirs(); writeText("old") }
        val expected = temp.newFile().apply { writeText("new") }.sha256()
        val models = ModelStore(temp.root) {
            if (it == "models.sha256") "$expected  $path".byteInputStream() else "bad".byteInputStream()
        }
        assertThrows(IllegalStateException::class.java) { models.ensure(path) }
        assertEquals("old",target.readText())
        assertEquals(listOf(target),requireNotNull(target.parentFile).listFiles()!!.toList())
    }
}
