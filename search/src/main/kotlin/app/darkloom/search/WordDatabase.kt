package app.darkloom.search

import android.content.Context
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Fts4
import androidx.room3.FtsOptions
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.sqlite.driver.AndroidSQLiteDriver

/** Which photos have been read. [tries] is counted before reading, so it survives a crash. */
@Entity(tableName = "photo")
data class PhotoRow(@PrimaryKey val id: Long, val modifiedS: Long, val tries: Int, val done: Boolean)

/** What was found in each photo. This tokenizer ignores case and accents. */
@Fts4(tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "photo_words")
data class WordsRow(@PrimaryKey @ColumnInfo(name = "rowid") val id: Long, val words: String)

@Dao
interface WordDao {
    @Query("SELECT * FROM photo")
    suspend fun photos(): List<PhotoRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(photo: PhotoRow)

    @Insert
    suspend fun put(words: WordsRow)

    @Query("SELECT rowid FROM photo_words WHERE photo_words MATCH :query")
    suspend fun find(query: String): List<Long>

    @Query("DELETE FROM photo WHERE id IN (:ids)")
    suspend fun forgetPhotos(ids: List<Long>)

    @Query("DELETE FROM photo_words WHERE rowid IN (:ids)")
    suspend fun forgetWords(ids: List<Long>)

    @Query("DELETE FROM photo")
    suspend fun forgetAllPhotos()

    @Query("DELETE FROM photo_words")
    suspend fun forgetAllWords()

    @Transaction
    suspend fun save(photo: PhotoRow, words: String) {
        put(photo)
        forgetWords(listOf(photo.id))
        if (words.isNotBlank()) put(WordsRow(photo.id, words))
    }

    @Transaction
    suspend fun forget(ids: List<Long>) {
        // SQLite limits how many values one statement can take.
        for (some in ids.chunked(500)) {
            forgetPhotos(some)
            forgetWords(some)
        }
    }

    @Transaction
    suspend fun forgetEverything() {
        forgetAllPhotos()
        forgetAllWords()
    }
}

@Database(entities = [PhotoRow::class, WordsRow::class], version = 1)
abstract class WordDatabase : RoomDatabase() {
    abstract fun words(): WordDao

    companion object {
        fun open(context: Context): WordDatabase =
            Room.databaseBuilder<WordDatabase>(context, "search.db")
                .setDriver(AndroidSQLiteDriver())
                .build()
    }
}
