package de.kitshn.offline

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.Upsert
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

const val OFFLINE_CACHE_DB_FILE = "kitshn-offline-cache.db"

@Entity(
    tableName = "cached_response",
    indices = [Index("kind")]
)
data class CachedResponseEntity(
    @PrimaryKey val cacheKey: String,
    val kind: String?,
    val body: String,
    val storedAt: Long
)

@Dao
interface CachedResponseDao {
    @Query("SELECT body FROM cached_response WHERE cacheKey = :cacheKey")
    suspend fun get(cacheKey: String): String?

    @Upsert
    suspend fun upsert(entity: CachedResponseEntity)

    @Query("SELECT body FROM cached_response WHERE kind = :kind AND cacheKey LIKE :keyPrefix || '%'")
    suspend fun bodiesOfKind(kind: String, keyPrefix: String): List<String>

    @Query("DELETE FROM cached_response WHERE storedAt < :before AND (kind IS NULL OR kind != 'meta')")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM cached_response")
    suspend fun deleteAll()
}

/**
 * Separate database on purpose: it is a pure cache (destructive migrations are fine) and
 * keeps the schema of [de.kitshn.AppDatabase] untouched.
 */
@Database(
    entities = [CachedResponseEntity::class],
    version = 1,
    exportSchema = true
)
@ConstructedBy(OfflineCacheDatabaseConstructor::class)
abstract class OfflineCacheDatabase : RoomDatabase() {
    abstract fun cachedResponseDao(): CachedResponseDao
}

expect object OfflineCacheDatabaseConstructor : RoomDatabaseConstructor<OfflineCacheDatabase> {
    override fun initialize(): OfflineCacheDatabase
}

fun buildOfflineCacheDatabase(builder: RoomDatabase.Builder<OfflineCacheDatabase>): OfflineCacheDatabase {
    return builder
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

@OptIn(ExperimentalTime::class)
class RoomTandoorResponseCache(
    private val dao: CachedResponseDao
) : TandoorResponseCache {

    override suspend fun get(key: String): String? = dao.get(key)

    override suspend fun put(key: String, kind: String?, body: String) {
        dao.upsert(
            CachedResponseEntity(
                cacheKey = key,
                kind = kind,
                body = body,
                storedAt = Clock.System.now().toEpochMilliseconds()
            )
        )
    }

    override suspend fun bodiesOfKind(kind: String, keyPrefix: String): List<String> =
        dao.bodiesOfKind(kind, keyPrefix)

    override suspend fun deleteOlderThan(epochMillis: Long) = dao.deleteOlderThan(epochMillis)

    override suspend fun clear() = dao.deleteAll()
}
