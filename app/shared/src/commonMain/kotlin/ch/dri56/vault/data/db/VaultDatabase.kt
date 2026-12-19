package ch.dri56.vault.data.db

import androidx.room3.ConstructedBy
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow

/**
 * 送信待ち（要件 4.1）。オフラインの間の書き込みをためて、WorkManager がつながったときに送る。
 * 骨組みの段階では表を作るだけ。中身（送る API・本文）は朝の振り分けを作るときに決める。
 */
@Entity(tableName = "outbox")
data class OutboxEntry(
    /** Idempotency-Key に使う、アプリが作る操作 ID（要件 3.1） */
    @PrimaryKey val opId: String,
    val method: String,
    val path: String,
    val body: String,
    /** 本人が操作した時刻（ISO 8601、日本時間）。API の `at` に送る */
    val at: String,
)

@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(entry: OutboxEntry)

    @Query("SELECT COUNT(*) FROM outbox")
    fun countFlow(): Flow<Int>
}

@Database(entities = [OutboxEntry::class], version = 1)
@ConstructedBy(VaultDatabaseConstructor::class)
abstract class VaultDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
}

// 実装は Room のコンパイラ（KSP）が作る
@Suppress("KotlinNoActualForExpect")
expect object VaultDatabaseConstructor : RoomDatabaseConstructor<VaultDatabase> {
    override fun initialize(): VaultDatabase
}

fun buildVaultDatabase(builder: RoomDatabase.Builder<VaultDatabase>): VaultDatabase =
    builder
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
