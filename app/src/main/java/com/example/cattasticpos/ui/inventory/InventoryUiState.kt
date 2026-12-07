package com.example.cattasticpos.ui.inventory

import com.example.cattasticpos.domain.model.InventoryItem
import com.example.cattasticpos.domain.model.RecipeMapping
import com.example.cattasticpos.domain.model.Item

data class InventoryUiState(
    val inventoryItems: List<InventoryItem> = emptyList(),
    val menuItems: List<Item> = emptyList(),
    val selectedMenuItemId: String? = null,
    val selectedVariantName: String? = null,
    val currentRecipeMappings: List<RecipeMapping> = emptyList(),
    val showAddRawMaterialDialog: Boolean = false,
    val showLinkIngredientDialog: Boolean = false,
    val editingInventoryItem: InventoryItem? = null,
    val waiting: Int = 0,
    val rejected: List<StockIssue> = emptyList(),
    val editError: String? = null
)

data class StockIssue(val sequence: Long, val itemId: String, val message: String)
