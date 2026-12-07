package com.example.cattasticpos.data.repository

import androidx.room.withTransaction
import com.example.cattasticpos.data.local.PosDatabase
import com.example.cattasticpos.data.local.record
import com.example.cattasticpos.data.local.dao.RecipeDao
import com.example.cattasticpos.data.local.entity.RecipeMappingEntity
import com.example.cattasticpos.domain.model.RecipeMapping
import com.example.cattasticpos.domain.repository.RecipeRepository
import com.example.cattasticpos.domain.usecase.RecipeDeductionResolver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

class RecipeRepositoryImpl(
    private val recipeDao: RecipeDao,
    private val database: PosDatabase
) : RecipeRepository {

    private fun RecipeMappingEntity.toDomain(): RecipeMapping {
        return RecipeMapping(
            id = id,
            menuItemId = menuItemId,
            variantName = variantName,
            inventoryItemId = inventoryItemId,
            deductionQuantity = deductionQuantity
        )
    }

    private fun RecipeMapping.toEntity(): RecipeMappingEntity {
        return RecipeMappingEntity(
            id = id,
            menuItemId = menuItemId,
            variantName = variantName,
            inventoryItemId = inventoryItemId,
            deductionQuantity = deductionQuantity
        )
    }

    override fun getAllMappings(): Flow<List<RecipeMapping>> {
        return recipeDao.getAllMappings().map { list -> list.map { it.toDomain() } }
    }

    override suspend fun getAllMappingsOnce(): List<RecipeMapping> {
        return recipeDao.getAllMappingsOnce().map { it.toDomain() }
    }

    override fun getMappingsForMenu(menuItemId: String): Flow<List<RecipeMapping>> {
        return recipeDao.getMappingsForMenu(menuItemId).map { list -> list.map { it.toDomain() } }
    }

    override suspend fun getMappingsForCheckout(menuItemId: String, variantName: String?): List<RecipeMapping> {
        return recipeDao.getMappingsForCheckout(menuItemId, variantName).map { it.toDomain() }
    }

    override suspend fun resolveCheckoutMappings(
        menuItemId: String,
        sizeVariantName: String?,
        flavor: String?
    ): List<RecipeMapping> {
        val mappings = recipeDao.getMappingsForMenuOnce(menuItemId).map { it.toDomain() }
        return RecipeDeductionResolver.resolve(mappings, sizeVariantName, flavor)
    }

    override suspend fun insertMapping(mapping: RecipeMapping) = insertMappings(listOf(mapping))

    override suspend fun insertMappings(mappings: List<RecipeMapping>) {
        if (mappings.isEmpty()) return
        database.withTransaction {
            recipeDao.insertMappings(mappings.map { it.toEntity() })
            for (mapping in mappings) record("create", mapping)
        }
    }

    override suspend fun deleteMapping(mapping: RecipeMapping) {
        database.withTransaction {
            recipeDao.deleteMapping(mapping.toEntity())
            record("delete", mapping)
        }
    }

    private suspend fun record(action: String, mapping: RecipeMapping) {
        database.stockOperationDao().record(mapping.menuItemId, "recipe", fields = JSONObject()
            .put("p_action", action).put("p_mapping_id", mapping.id)
            .put("p_target", mapping.variantName ?: JSONObject.NULL)
            .put("p_ingredient_id", mapping.inventoryItemId).put("p_qty", mapping.deductionQuantity))
    }

    override suspend fun deleteMappingsForInventory(inventoryItemId: String) {
        recipeDao.deleteMappingsForInventory(inventoryItemId)
    }
}
