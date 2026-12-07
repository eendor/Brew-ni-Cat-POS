package com.example.cattasticpos.worker

import com.example.cattasticpos.data.local.dao.StockOperationDao
import com.example.cattasticpos.data.local.entity.StockOperationEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StockOperationUploaderTest {
    private val server = "https://fixture.invalid"
    private val base = StockOperationEntity(1, "first-operation", "milk", "delta", -4.0)

    @Test
    fun closedGateRetainsTheExactOperationUntilItCanBeRetried() = runBlocking {
        val queue = Queue(base)
        var open = false
        val requests = mutableListOf<Pair<String,String>>()
        val uploader = StockOperationUploader(mock { path, args ->
            requests.add(path to args.toString())
            if (open) 200 to "96" else 503 to """{"code":"PT503"}"""
        }, queue)

        assertFalse(uploader.drain(server, "key", "token"))
        assertEquals(listOf(base), queue.rows)
        open = true
        assertTrue(uploader.drain(server, "key", "token"))
        assertTrue(queue.rows.isEmpty())
        assertEquals(requests[0], requests[1])
    }

    @Test
    fun staleCountIsKeptForReviewAndDoesNotBlockTheNextDelta() = runBlocking {
        val count = base.copy(kind = "count", amount = 80.0, expected = 93.0)
        val sale = base.copy(sequence = 2, operationId = "other-operation", amount = -5.0)
        val queue = Queue(count, sale)
        val seen = mutableListOf<String>()
        val uploader = StockOperationUploader(mock { _, args ->
            seen.add(args.getString("p_id"))
            if (args.getString("p_kind") == "count") {
                assertEquals(93.0, args.getDouble("p_expected"), 0.0)
                409 to """{"code":"PT409"}"""
            } else {
                assertTrue(args.isNull("p_expected"))
                200 to "91"
            }
        }, queue)
        assertTrue(uploader.drain(server, "key", "token"))
        assertEquals(listOf(count.operationId, sale.operationId), seen)
        assertEquals("Stock changed; review and count it again.", queue.rows.single().problem)
    }

    @Test
    fun recipeAndAvailabilityCommandsGoToTheirExplicitRpc() {
        val uploader = StockOperationUploader(OkHttpClient(), Queue())
        val payload = JSONObject().put("p_available",false).put("p_expected",true).toString()
        val req = uploader.request(server,"key","token",base.copy(kind="availability",payload=payload))
        assertEquals("/rest/v1/rpc/inv_set_menu_availability",req.url.encodedPath)
        val args = JSONObject(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
        assertEquals("first-operation",args.getString("p_id"))
        assertFalse(args.getBoolean("p_available"))
        val recipe = uploader.request(server,"key","token",base.copy(kind="recipe",payload="""{"p_action":"delete"}"""))
        assertEquals("/rest/v1/rpc/inv_mutate_recipe_line",recipe.url.encodedPath)
    }

    private fun mock(reply: (String, JSONObject) -> Pair<Int,String>) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val (status, text) = reply(request.url.encodedPath, JSONObject(body))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("fixture").body(text.toResponseBody("application/json".toMediaType())).build()
        }.build()

    private class Queue(vararg seed: StockOperationEntity) : StockOperationDao {
        val rows = seed.toMutableList()
        override suspend fun enqueue(row: StockOperationEntity) { rows.add(row) }
        override suspend fun oldest(limit: Int) = rows.filter { it.problem == null }.take(limit)
        override suspend fun hasInventoryWrites() = rows.any { it.problem == null && it.kind in setOf("delta","count","ingredient") }
        override suspend fun hasCatalogWrite(kind: String) = rows.any { it.problem == null && it.kind == kind }
        override suspend fun pendingCount() = rows.count { it.problem == null }
        override fun waiting() = MutableStateFlow(rows.count { it.problem == null })
        override fun rejected() = MutableStateFlow(rows.filter { it.problem != null })
        override suspend fun reject(sequence: Long, operationId: String, problem: String) {
            val index = rows.indexOfFirst { it.sequence == sequence && it.operationId == operationId }
            rows[index] = rows[index].copy(problem = problem)
        }
        override suspend fun acknowledge(sequence: Long, operationId: String) {
            rows.removeAll { it.sequence == sequence && it.operationId == operationId }
        }
        override suspend fun dismissRejection(sequence: Long) { rows.removeAll { it.sequence == sequence && it.problem != null } }
    }
}
