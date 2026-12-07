package com.example.cattasticpos.data.local

import com.example.cattasticpos.data.local.dao.StockOperationDao
import com.example.cattasticpos.data.local.entity.StockOperationEntity
import java.util.UUID
import org.json.JSONObject

/** Call inside the transaction that applies the optimistic change to Room. */
internal suspend fun StockOperationDao.record(
    itemId: String,
    kind: String,
    amount: Double = 0.0,
    expected: Double? = null,
    fields: JSONObject? = null
) {
    enqueue(StockOperationEntity(
        operationId = UUID.randomUUID().toString(),
        itemId = itemId,
        kind = kind,
        amount = amount,
        expected = expected,
        payload = fields?.toString()
    ))
}
