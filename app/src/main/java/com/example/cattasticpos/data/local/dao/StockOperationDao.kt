package com.example.cattasticpos.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.cattasticpos.data.local.entity.StockOperationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface StockOperationDao {
    @Insert
    suspend fun enqueue(row: StockOperationEntity)

    @Query("SELECT * FROM stock_operations WHERE problem IS NULL ORDER BY sequence LIMIT :limit")
    suspend fun oldest(limit: Int): List<StockOperationEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM stock_operations WHERE problem IS NULL AND kind IN ('delta','count','ingredient'))")
    suspend fun hasInventoryWrites(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM stock_operations WHERE problem IS NULL AND kind = :kind)")
    suspend fun hasCatalogWrite(kind: String): Boolean

    @Query("SELECT COUNT(*) FROM stock_operations WHERE problem IS NULL")
    suspend fun pendingCount(): Int

    @Query("SELECT COUNT(*) FROM stock_operations WHERE problem IS NULL")
    fun waiting(): Flow<Int>

    @Query("SELECT * FROM stock_operations WHERE problem IS NOT NULL ORDER BY sequence")
    fun rejected(): Flow<List<StockOperationEntity>>

    @Query("UPDATE stock_operations SET problem = :problem WHERE sequence = :sequence AND operationId = :operationId")
    suspend fun reject(sequence: Long, operationId: String, problem: String)

    @Query("DELETE FROM stock_operations WHERE sequence = :sequence AND operationId = :operationId")
    suspend fun acknowledge(sequence: Long, operationId: String)

    @Query("DELETE FROM stock_operations WHERE sequence = :sequence AND problem IS NOT NULL")
    suspend fun dismissRejection(sequence: Long)
}
