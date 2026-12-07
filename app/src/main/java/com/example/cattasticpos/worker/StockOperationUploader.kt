package com.example.cattasticpos.worker

import com.example.cattasticpos.data.local.dao.StockOperationDao
import com.example.cattasticpos.data.local.entity.StockOperationEntity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Drain in Room sequence order. Retries reuse the original UUID and payload. */
internal class StockOperationUploader(
    private val client: OkHttpClient,
    private val dao: StockOperationDao
) {
    fun request(base: String, key: String, bearer: String, operation: StockOperationEntity): Request {
        val args = operation.payload?.let(::JSONObject) ?: JSONObject()
            .put("p_kind", operation.kind)
            .put("p_amount", operation.amount)
            .put("p_expected", operation.expected ?: JSONObject.NULL)
        args.put("p_id", operation.operationId)
        args.put("p_item_id", operation.itemId)
        val rpc = when (operation.kind) {
            "delta", "count" -> "inv_apply_stock_operation"
            "ingredient" -> "inv_mutate_ingredient"
            "availability" -> "inv_set_menu_availability"
            "recipe" -> "inv_mutate_recipe_line"
            else -> error("Unknown stock command")
        }
        return Request.Builder()
            .url("${base.trimEnd('/')}/rest/v1/rpc/$rpc")
            .header("apikey", key)
            .header("Authorization", "Bearer $bearer")
            .header("X-Client-Info", "brew-ni-cat-pos-stock")
            .post(args.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    suspend fun drain(base: String, key: String, bearer: String): Boolean {
        val operations = dao.oldest(50)
        for (operation in operations) {
            client.newCall(request(base, key, bearer, operation)).execute().use { response ->
                if (response.isSuccessful) {
                    dao.acknowledge(operation.sequence, operation.operationId)
                } else {
                    // A missing RPC (staging), authentication failure, timeout or closed gate
                    // must retain the command. Only reject recognizable business conflicts.
                    val code = runCatching { JSONObject(response.body?.string().orEmpty()).optString("code") }.getOrDefault("")
                    val problem = rejection(code, operation.kind) ?: return false
                    dao.reject(operation.sequence, operation.operationId, problem)
                }
            }
        }
        return operations.size < 50
    }

    companion object {
        internal fun rejection(code: String, kind: String): String? = when (code) {
            "PT409" -> if (kind == "count") "Stock changed; review and count it again." else "The shared record changed. Review it before trying again."
            "PT404", "23503" -> "The item or ingredient is no longer in shared stock."
            "22023", "23505", "23514" -> "The shared database did not accept this edit. Review the item details."
            else -> null
        }
    }
}
