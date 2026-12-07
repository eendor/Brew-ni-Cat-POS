package com.example.cattasticpos.worker

import androidx.room.withTransaction
import com.example.cattasticpos.BuildConfig
import kotlin.math.abs
import com.example.cattasticpos.data.local.PosDatabase
import com.example.cattasticpos.data.local.entity.InventoryEntity
import com.example.cattasticpos.data.local.entity.RecipeMappingEntity
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Realtime only asks for a download. It never creates another catalog upload. */
internal class SharedCatalogSync(
    private val client: OkHttpClient,
    private val database: PosDatabase,
    private val base: String,
    private val key: String,
    private val bearer: String,
    private val deviceId: String
) {
    companion object {
        private val mutex = Mutex()
    }

    private val queue = database.stockOperationDao()

    suspend fun sync(push: Boolean) = mutex.withLock {
        if (push) StockOperationUploader(client, queue).drain(base, key, bearer)
        val ready = client.newCall(request("$base/rest/v1/rpc/inv_stock_ready")).execute().use {
            it.isSuccessful && it.body?.string()?.trim() == "true"
        }
        val inventory = rows("inventory","id,item_name,unit,current_stock,reorder_threshold").map {
            InventoryEntity(it.getString("id"), it.getString("item_name"), it.getString("unit"),
                it.getDouble("current_stock"), it.getDouble("reorder_threshold"))
        }
        val menu = rows("items","id,is_available")
        val recipes = rows("recipe_mappings","id,menu_item_id,size_variant_name,inventory_item_id,deduction_quantity")
            .filterNot { it.isNull("menu_item_id") || it.isNull("inventory_item_id") }.map {
                RecipeMappingEntity(it.getString("id"), it.getString("menu_item_id"),
                    it.optString("size_variant_name").takeUnless { _ -> it.isNull("size_variant_name") },
                    it.getString("inventory_item_id"), it.getDouble("deduction_quantity"))
            }
        val verification = database.withTransaction {
            // Check after the GET, under the same Room transaction as the mirror.
            // An offline checkout or a form save during the GET must keep its local result.
            val inventoryDao = database.inventoryDao()
            val localStock = inventoryDao.getAllInventory().first().associateBy { it.id }
            val remoteStock = inventory.associateBy { it.id }
            val differences = localStock.values.count { local ->
                val server = remoteStock[local.id]
                server == null || server.unit != local.unit || abs(server.currentStock - local.currentStock) > 1e-9
            }
            if (!queue.hasInventoryWrites()) {
                // During an in-place upgrade, don't erase pre-upgrade quantities before a
                // reconciliation. Only add IDs that the device does not already track.
                val changes = inventory.filter { if (ready) localStock[it.id] != it else it.id !in localStock }
                if (changes.isNotEmpty()) inventoryDao.insertInventoryItems(changes)
                if (ready) {
                    val deleted = localStock.keys.filterNot(remoteStock::containsKey)
                    if (deleted.isNotEmpty()) inventoryDao.deleteInventoryItemsByIds(deleted)
                }
            }
            if (!queue.hasCatalogWrite("availability")) {
                for (row in menu) {
                    val id = row.getString("id")
                    val isAvailable = row.optBoolean("is_available", true)
                    database.menuDao().setAvailability(id, isAvailable)
                }
            }

            if (!queue.hasCatalogWrite("recipe") && !queue.hasInventoryWrites()) {
                val dao = database.recipeDao()
                val local = dao.getAllMappingsOnce().associateBy { it.id }
                val changes = recipes.filter { local[it.id] != it }
                if (changes.isNotEmpty()) dao.insertMappings(changes)
                if (ready || recipes.isNotEmpty()) {
                    val remoteIds = recipes.mapTo(mutableSetOf()) { it.id }
                    val deleted = local.keys.filterNot(remoteIds::contains)
                    if (deleted.isNotEmpty()) dao.deleteMappingsByIds(deleted)
                }
            }
            queue.pendingCount() to differences
        }
        // Deployment evidence only; never turn the gate on from a terminal.
        if (push && !ready) reportReadiness(verification.first, verification.second)
    }

    private fun reportReadiness(queued: Int, differing: Int) {
        val body = JSONObject().put("p_device_id", deviceId).put("p_build", BuildConfig.VERSION_CODE)
            .put("p_queued", queued).put("p_differing_quantities", differing)
        val report = request("$base/rest/v1/rpc/inv_report_pos_stock_ready").newBuilder()
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        try {
            client.newCall(report).execute().close()
        } catch (_: IOException) {
            // The next periodic sync can report again.
        }
    }

    private fun request(url: String): Request = Request.Builder().url(url)
        .header("apikey", key)
        .header("Authorization", "Bearer $bearer")
        .header("X-Client-Info", "brew-ni-cat-pos-stock").get().build()

    private fun rows(table: String, select: String): List<JSONObject> {
        val all = mutableListOf<JSONObject>()
        var cursor: String? = null
        repeat(50) {
            val builder = "$base/rest/v1/$table".toHttpUrl().newBuilder()
                .addQueryParameter("select", select)
                .addQueryParameter("order", "id.asc")
                .addQueryParameter("limit", "500")
            cursor?.let { builder.addQueryParameter("id", "gt.$it") }
            val page = client.newCall(request(builder.build().toString())).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Shared catalog HTTP ${response.code}")
                JSONArray(response.body?.string() ?: throw IOException("Shared catalog response missing"))
            }
            for (i in 0 until page.length()) all.add(page.getJSONObject(i))
            if (page.length() < 500) return all
            val next = all.last().getString("id")
            if (next == cursor) throw IOException("Shared catalog pagination did not advance")
            cursor = next
        }
        throw IOException("Shared catalog pagination limit reached")
    }
}
