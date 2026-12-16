package org.scanai

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity
data class Document(
    @PrimaryKey val id: String, val title: String, val folder: String = "",
    val modified: Long = System.currentTimeMillis()
)

@Entity(foreignKeys = [ForeignKey(entity = Document::class, parentColumns = ["id"],
    childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)], indices = [Index("documentId")])
data class Page(
    @PrimaryKey val id: String, val documentId: String, val position: Int,
    val language: String, val text: String, val boxes: String,
    val mayek: String? = null,
    @ColumnInfo(defaultValue = "0") val mayekNeedsReview: Boolean = false
) {
    fun revise(text: String, boxes: String, language: String) = copy(
        text=text, boxes=boxes, language=language,
        mayekNeedsReview=mayek!=null && (mayekNeedsReview || text != this.text)
    )

    fun withMayek(draft: String?) = copy(mayek=draft?.takeIf { it.isNotBlank() },mayekNeedsReview=false)
}

data class Scan(
    @Embedded val doc: Document,
    @Relation(parentColumn = "id", entityColumn = "documentId") val entries: List<Page>
) {
    @Ignore val pages = entries.sortedBy { it.position }
    fun matches(q: String) = doc.title.contains(q, true) || doc.folder.contains(q, true) ||
        entries.any { it.text.contains(q, true) || it.mayek?.contains(q, true)==true }
}

// Loading a thumbnail must not materialize the text and line boxes of every page.
data class ScanSummary(@Embedded val doc: Document, val firstPageId: String, val pageCount: Int)

@Dao
interface Library {
    @Query("""SELECT d.*, (SELECT id FROM Page WHERE documentId=d.id ORDER BY position,id LIMIT 1) AS firstPageId,
              (SELECT COUNT(*) FROM Page WHERE documentId=d.id) AS pageCount
              FROM Document d WHERE EXISTS (SELECT 1 FROM Page WHERE documentId=d.id)
              ORDER BY d.modified DESC""")
    fun summaries(): Flow<List<ScanSummary>>

    // instr treats % and _ literally. The three OCR scripts only need ASCII case folding.
    @Query("""SELECT DISTINCT documentId FROM Page WHERE instr(lower(text),lower(:term)) > 0
            OR instr(lower(mayek),lower(:term)) > 0""")
    fun matchingPages(term: String): Flow<List<String>>

    @Transaction @Query("SELECT * FROM Document WHERE id=:id")
    fun watch(id: String): Flow<Scan?>

    @Query("SELECT id FROM Page WHERE documentId=:id ORDER BY position,id")
    suspend fun orderedIds(id: String): List<String>
    @Query("SELECT COALESCE(MAX(position)+1,0) FROM Page WHERE documentId=:id")
    suspend fun nextPosition(id: String): Int
    @Insert suspend fun insert(doc: Document)
    @Insert suspend fun insert(page: Page)
    @Update suspend fun rename(doc: Document): Int
    @Query("UPDATE Document SET modified=:time WHERE id=:id")
    suspend fun touch(id: String, time: Long): Int

    // Only update the fields being edited. A previous UI snapshot can have a stale
    // position or conversion by the time the next transaction starts.
    @Query("""UPDATE Page SET text=:value, boxes=:boxes, language=:language,
        mayekNeedsReview=CASE WHEN mayek IS NOT NULL AND text!=:value THEN 1 ELSE mayekNeedsReview END
        WHERE id=:id""")
    suspend fun updateText(id: String, value: String, boxes: String, language: String): Int
    @Query("UPDATE Page SET mayek=:value, mayekNeedsReview=0 WHERE id=:id AND text=:source")
    suspend fun updateMayek(id: String, source: String, value: String?): Int
    @Query("UPDATE Page SET position=:position WHERE id=:id")
    suspend fun setPosition(id: String, position: Int)
    @Query("UPDATE Page SET position=position-1 WHERE documentId=:id AND position>:after")
    suspend fun shiftLeft(id: String, after: Int)
    @Delete suspend fun delete(page: Page)
    @Delete suspend fun delete(doc: Document)
}

val addMayek = object : Migration(1,2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Page ADD COLUMN mayek TEXT")
        db.execSQL("ALTER TABLE Page ADD COLUMN mayekNeedsReview INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(entities = [Document::class, Page::class], version = 2, exportSchema = false)
abstract class DatabaseStore : RoomDatabase() {
    abstract fun library(): Library
}
