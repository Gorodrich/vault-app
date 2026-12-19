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
 * 送信待ち（要件 4.1）。API への書き込みを、まずここに入れてから入れた順に送る（data/sync/OpSender）。
 * つながらないときは残り、WorkManager がネットにつながったときに送る。
 */
@Entity(tableName = "outbox")
data class OutboxEntry(
    /** Idempotency-Key に使う、アプリが作る操作 ID（要件 3.1） */
    @PrimaryKey val opId: String,
    val method: String,
    /** /v1/… */
    val path: String,
    /** JSON。本文のない操作は null */
    val body: String?,
    /** 本人が操作した時刻（ISO 8601） */
    val at: String,
    /** 画面に出す説明（例「「〜」を済みに」） */
    val label: String,
    /** 送る順（入れた順に増える） */
    val seq: Long,
    /** pending: これから送る / rejected: 断られた（409・4xx。送り直さず、本人が見て消す） */
    val state: String = STATE_PENDING,
    /** rejected のときの理由 */
    val message: String? = null,
) {
    companion object {
        const val STATE_PENDING = "pending"
        const val STATE_REJECTED = "rejected"
    }
}

@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(entry: OutboxEntry)

    @Query("SELECT * FROM outbox WHERE state = 'pending' ORDER BY seq LIMIT 1")
    suspend fun firstPending(): OutboxEntry?

    @Query("SELECT COALESCE(MAX(seq), 0) FROM outbox")
    suspend fun maxSeq(): Long

    @Query("SELECT COUNT(*) FROM outbox WHERE state = 'pending'")
    fun pendingCountFlow(): Flow<Int>

    @Query("SELECT * FROM outbox WHERE state = 'rejected' ORDER BY seq")
    fun rejectedFlow(): Flow<List<OutboxEntry>>

    @Query("DELETE FROM outbox WHERE opId = :opId")
    suspend fun delete(opId: String): Int

    /** まだ送っていないものだけ消す。消せたら 1 */
    @Query("DELETE FROM outbox WHERE opId = :opId AND state = 'pending'")
    suspend fun deletePending(opId: String): Int

    /** 同じ日の plan の、まだ送っていない古いもの（新しい一覧が含むので要らない） */
    @Query("DELETE FROM outbox WHERE state = 'pending' AND method = 'PUT' AND path = :path")
    suspend fun deletePendingPut(path: String): Int

    @Query("UPDATE outbox SET state = 'rejected', message = :message WHERE opId = :opId")
    suspend fun markRejected(opId: String, message: String)

    @Query("DELETE FROM outbox WHERE state = 'rejected'")
    suspend fun clearRejected()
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
