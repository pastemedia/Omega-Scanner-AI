package org.scanai

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity
data class Document(
    @PrimaryKey val id: String, val title: String, val folder: String = "",
    val modified: Long = System.currentTimeMillis()
)

@Entity(foreignKeys = [ForeignKey(entity = Document::class, parentColumns = ["id"],
    childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)], indices = [Index("documentId")])
data class Page(
    @PrimaryKey val id: String, val documentId: String, val position: Int,
    val language: String, val text: String, val boxes: String
)

data class Scan(
    @Embedded val doc: Document,
    @Relation(parentColumn = "id", entityColumn = "documentId") val entries: List<Page>
) {
    val pages get() = entries.sortedBy { it.position }
    fun matches(q: String) = doc.title.contains(q, true) || doc.folder.contains(q, true) ||
        entries.any { it.text.contains(q, true) }
}

@Dao
interface Library {
    @Transaction @Query("SELECT * FROM Document ORDER BY modified DESC")
    fun all(): Flow<List<Scan>>
    @Upsert suspend fun save(doc: Document)
    @Upsert suspend fun save(pages: List<Page>)
    @Delete suspend fun delete(page: Page)
    @Delete suspend fun delete(doc: Document)
}

@Database(entities = [Document::class, Page::class], version = 1, exportSchema = false)
abstract class DatabaseStore : RoomDatabase() {
    abstract fun library(): Library
}
