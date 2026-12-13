package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "local_pdf_sources",
    indices = [Index(value = ["userId"])]
)
data class LocalPdfSourceEntity(
    @PrimaryKey val pdfId: String,
    val userId: String,
    val slotIndex: Int,
    val fileName: String,
    val localFilePath: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val language: String,
    val status: String,
    val originType: String,
    val originUrl: String?,
    val errorMessage: String?,
    val updatedAtMs: Long
)

@Entity(
    tableName = "pdf_chunks",
    indices = [
        Index(value = ["userId"]),
        Index(value = ["pdfId"]),
        Index(value = ["pdfId", "pageNumber"])
    ]
)
data class PdfChunkEntity(
    @PrimaryKey(autoGenerate = true) val chunkId: Long = 0,
    val userId: String,
    val pdfId: String,
    val fileName: String,
    val pageNumber: Int,
    val chunkIndex: Int,
    val text: String,
    val normalizedText: String
)

@Dao
interface PdfIndexDao {
    @Query("SELECT * FROM local_pdf_sources WHERE userId = :userId ORDER BY slotIndex ASC")
    fun observeSources(userId: String): Flow<List<LocalPdfSourceEntity>>

    @Query("SELECT * FROM local_pdf_sources WHERE userId = :userId ORDER BY slotIndex ASC")
    suspend fun getSources(userId: String): List<LocalPdfSourceEntity>

    @Query("SELECT * FROM local_pdf_sources WHERE pdfId = :pdfId LIMIT 1")
    suspend fun getSourceById(pdfId: String): LocalPdfSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSource(source: LocalPdfSourceEntity)

    @Query("DELETE FROM local_pdf_sources WHERE pdfId = :pdfId")
    suspend fun deleteSource(pdfId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<PdfChunkEntity>)

    @Query("DELETE FROM pdf_chunks WHERE pdfId = :pdfId")
    suspend fun deleteChunksForPdf(pdfId: String)

    @Query("SELECT * FROM pdf_chunks WHERE userId = :userId")
    suspend fun getAllChunksForUser(userId: String): List<PdfChunkEntity>

    @Query("SELECT * FROM pdf_chunks WHERE userId = :userId AND pdfId = :pdfId ORDER BY pageNumber ASC, chunkIndex ASC")
    suspend fun getChunksForPdf(userId: String, pdfId: String): List<PdfChunkEntity>

    @Query(
        "SELECT * FROM pdf_chunks WHERE userId = :userId AND pdfId = :pdfId " +
            "AND pageNumber BETWEEN :startPage AND :endPage ORDER BY pageNumber ASC, chunkIndex ASC"
    )
    suspend fun getChunksInPageRange(
        userId: String,
        pdfId: String,
        startPage: Int,
        endPage: Int
    ): List<PdfChunkEntity>

    @Query("SELECT COUNT(*) FROM pdf_chunks WHERE pdfId = :pdfId")
    suspend fun countChunksForPdf(pdfId: String): Int

    @Query("DELETE FROM local_pdf_sources WHERE userId = :userId")
    suspend fun deleteAllSourcesForUser(userId: String)

    @Query("DELETE FROM pdf_chunks WHERE userId = :userId")
    suspend fun deleteAllChunksForUser(userId: String)
}

@Database(
    entities = [LocalPdfSourceEntity::class, PdfChunkEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PdfIndexDatabase : RoomDatabase() {
    abstract fun pdfIndexDao(): PdfIndexDao

    companion object {
        @Volatile
        private var INSTANCE: PdfIndexDatabase? = null

        fun getInstance(context: Context): PdfIndexDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PdfIndexDatabase::class.java,
                    "johngpt_pdf_index.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
