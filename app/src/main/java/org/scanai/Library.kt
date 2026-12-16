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
    val pages get() = entries.sortedBy { it.position }
    fun matches(q: String) = doc.title.contains(q, true) || doc.folder.contains(q, true) ||
        entries.any { it.text.contains(q, true) || it.mayek?.contains(q, true)==true }
}

@Dao
interface Library {
    @Transaction @Query("SELECT * FROM Document ORDER BY modified DESC")
    fun all(): Flow<List<Scan>>
    @Upsert suspend fun save(doc: Document)
    @Upsert suspend fun save(pages: List<Page>)
    @Query("UPDATE Document SET modified=:time WHERE id=:id")
    suspend fun touch(id: String, time: Long)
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
