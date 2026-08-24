package com.polymath.musicplayer.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import android.content.Context

@Entity(tableName = "response_cache")
data class CacheEntity(
    @PrimaryKey val key: String,
    val json: String,
    val timestamp: Long
)

@Dao
interface CacheDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: CacheEntity)

    @Query("SELECT * FROM response_cache WHERE `key` = :key")
    suspend fun get(key: String): CacheEntity?

    @Query("DELETE FROM response_cache WHERE timestamp < :cutoff")
    suspend fun prune(cutoff: Long)

    @Query("DELETE FROM response_cache")
    suspend fun clear()
}

@Database(entities = [CacheEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun cacheDao(): CacheDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "music_cache.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
