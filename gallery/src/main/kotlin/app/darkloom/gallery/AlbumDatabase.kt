package app.darkloom.gallery

import android.content.Context
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "album")
data class AlbumRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

/** Adding a photo to an album only records its id, so the file never moves. */
@Entity(
    tableName = "album_item",
    primaryKeys = ["albumId", "mediaId"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumRow::class,
            parentColumns = ["id"],
            childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class AlbumItemRow(@ColumnInfo(index = true) val albumId: Long, val mediaId: Long)

@Dao
interface AlbumDao {
    @Query("SELECT * FROM album")
    fun albums(): Flow<List<AlbumRow>>

    @Query("SELECT * FROM album_item")
    fun items(): Flow<List<AlbumItemRow>>

    @Insert
    suspend fun create(album: AlbumRow): Long

    @Query("UPDATE album SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM album WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(items: List<AlbumItemRow>)

    @Query("DELETE FROM album_item WHERE albumId = :albumId AND mediaId IN (:mediaIds)")
    suspend fun remove(albumId: Long, mediaIds: List<Long>)
}

@Database(entities = [AlbumRow::class, AlbumItemRow::class], version = 1)
abstract class AlbumDatabase : RoomDatabase() {
    abstract fun albums(): AlbumDao

    companion object {
        fun open(context: Context): AlbumDatabase =
            Room.databaseBuilder<AlbumDatabase>(context, "albums.db")
                .setDriver(AndroidSQLiteDriver())
                .build()
    }
}
