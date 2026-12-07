package com.example.cattasticpos.data.repository

import androidx.room.withTransaction
import com.example.cattasticpos.data.local.PosDatabase
import com.example.cattasticpos.data.local.record
import com.example.cattasticpos.data.local.entity.InventoryEntity
import com.example.cattasticpos.domain.model.InventoryItem
import com.example.cattasticpos.domain.repository.InventoryRepository
import org.json.JSONObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class InventoryRepositoryImpl(
    private val database: PosDatabase
) : InventoryRepository {
    private val inventoryDao = database.inventoryDao()
    private val stockOperations = database.stockOperationDao()

    override fun getAllInventory(): Flow<List<InventoryItem>> {
        return inventoryDao.getAllInventory().map { entities ->
            entities.map { entity -> entity.toDomain() }
        }
    }

    override suspend fun getInventoryItemById(itemId: String): InventoryItem? {
        return inventoryDao.getInventoryItemById(itemId)?.toDomain()
    }

    override suspend fun insertInventoryItems(items: List<InventoryItem>) {
        database.withTransaction {
            for (item in items) {
                require(item.currentStock.isFinite() && item.currentStock in 0.0..1e9)
                require(item.reorderThreshold.isFinite() && item.reorderThreshold in 0.0..1e9)
                if (inventoryDao.getInventoryItemById(item.id) != null) continue
                val entity = InventoryEntity(item.id, item.itemName, item.unit, item.currentStock, item.reorderThreshold)
                inventoryDao.insertInventoryItems(listOf(entity))
                stockOperations.record(item.id, "ingredient", fields = ingredient("create", entity))
            }
        }
    }

    override suspend fun updateInventoryItem(item: InventoryItem) {
        require(item.reorderThreshold.isFinite() && item.reorderThreshold in 0.0..1e9)
        database.withTransaction {
            val before = inventoryDao.getInventoryItemById(item.id) ?: return@withTransaction
            val expected = item.expectedBeforeCount
            if (expected != null) {
                require(kotlin.math.abs(before.currentStock - expected) <= 1e-9) {
                    "Stock changed while you were editing. Open the item again and recount."
                }
                require(item.currentStock.isFinite() && item.currentStock in 0.0..1e9)
            }
            val next = before.copy(
                itemName = item.itemName,
                currentStock = if (expected != null) item.currentStock else before.currentStock,
                reorderThreshold = item.reorderThreshold
            )
            inventoryDao.updateInventoryItem(next)
            if (before.itemName != next.itemName || before.reorderThreshold != next.reorderThreshold) {
                stockOperations.record(item.id, "ingredient", fields = ingredient("edit", next))
            }
            if (expected != null) stockOperations.record(item.id, "count", item.currentStock, expected)
        }
    }

    override suspend fun decrementStock(inventoryId: String, amount: Double) = changeStock(inventoryId, -amount)

    override suspend fun restockItem(itemId: String, addedAmount: Double) = changeStock(itemId, addedAmount)

    private suspend fun changeStock(itemId: String, delta: Double) {
        require(delta.isFinite() && kotlin.math.abs(delta) <= 1e9)
        if (delta == 0.0) return
        database.withTransaction {
            if (inventoryDao.getInventoryItemById(itemId) == null) return@withTransaction
            inventoryDao.restockItem(itemId, delta)
            stockOperations.record(itemId, "delta", delta)
        }
    }

    override suspend fun deleteInventoryItem(itemId: String) {
        database.withTransaction {
            if (inventoryDao.getInventoryItemById(itemId) == null) return@withTransaction
            inventoryDao.deleteInventoryItem(itemId)
            database.recipeDao().deleteMappingsForInventory(itemId)
            stockOperations.record(itemId, "ingredient", fields =
                JSONObject().put("p_action", "delete").put("p_fields", JSONObject()))
        }
    }

    private fun ingredient(action: String, item: InventoryEntity): JSONObject =
        JSONObject().put("p_action", action).put("p_fields", JSONObject()
            .put("name", item.itemName).put("unit", item.unit).put("low_at", item.reorderThreshold)
            .apply { if (action == "create") put("initial", item.currentStock) })

    private fun InventoryEntity.toDomain() = InventoryItem(
        id = id,
        itemName = itemName,
        unit = unit,
        currentStock = currentStock,
        reorderThreshold = reorderThreshold
    )
}
