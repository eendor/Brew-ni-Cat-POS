package com.example.cattasticpos.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Ordered, persistent commands. The local sequence and rejection reason stay on the device. */
@Entity(tableName = "stock_operations")
data class StockOperationEntity(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val operationId: String,
    val itemId: String,
    val kind: String,
    val amount: Double,
    val expected: Double? = null,
    val payload: String? = null,
    val problem: String? = null
)
