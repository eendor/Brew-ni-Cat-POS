package com.example.cattasticpos.ui.inventory

import android.content.Context
import com.example.cattasticpos.data.local.dao.StockOperationDao
import com.example.cattasticpos.worker.SyncWorker
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.cattasticpos.CattasticPosApp
import com.example.cattasticpos.domain.model.Item
import com.example.cattasticpos.domain.model.RecipeMapping
import com.example.cattasticpos.domain.repository.RecipeRepository
import com.example.cattasticpos.domain.repository.InventoryRepository
import com.example.cattasticpos.domain.usecase.AdjustInventoryUseCase
import com.example.cattasticpos.domain.usecase.GetMenuUseCase
import com.example.cattasticpos.domain.usecase.RestockItemUseCase
import com.example.cattasticpos.domain.usecase.UpdateInventoryItemUseCase
import com.example.cattasticpos.domain.model.InventoryItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import java.util.UUID

class InventoryViewModel(
    private val inventoryRepository: InventoryRepository,
    private val recipeRepository: RecipeRepository,
    private val getMenuUseCase: GetMenuUseCase,
    private val restockItemUseCase: RestockItemUseCase,
    private val adjustInventoryUseCase: AdjustInventoryUseCase,
    private val updateInventoryItemUseCase: UpdateInventoryItemUseCase,
    private val stockOperations: StockOperationDao,
    private val appContext: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(InventoryUiState())
    val uiState: StateFlow<InventoryUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            stockOperations.waiting().collect { count -> _uiState.update { it.copy(waiting = count) } }
        }
        viewModelScope.launch {
            stockOperations.rejected().collect { rows ->
                val issues = rows.map { StockIssue(it.sequence, it.itemId, it.problem.orEmpty()) }
                _uiState.update { it.copy(rejected = issues) }
            }
        }
        viewModelScope.launch {
            inventoryRepository.getAllInventory().collect { items ->
                _uiState.update { it.copy(inventoryItems = items) }
            }
        }
        viewModelScope.launch {
            getMenuUseCase().collect { menuResult ->
                _uiState.update { it.copy(menuItems = menuResult.items) }
            }
        }
        @OptIn(ExperimentalCoroutinesApi::class)
        viewModelScope.launch {
            _uiState.map { it.selectedMenuItemId }
                .distinctUntilChanged()
                .flatMapLatest { id ->
                    if (id != null) recipeRepository.getMappingsForMenu(id)
                    else kotlinx.coroutines.flow.flowOf(emptyList())
                }
                .collect { mappings ->
                    _uiState.update { it.copy(currentRecipeMappings = mappings) }
                }
        }
    }

    fun syncNow() { SyncWorker.triggerImmediateSync(appContext) }

    fun dismissIssue(sequence: Long) {
        viewModelScope.launch { stockOperations.dismissRejection(sequence) }
    }

    fun dismissEditError() { _uiState.update { it.copy(editError = null) } }

    private fun editStock(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                syncNow()
            } catch (error: IllegalArgumentException) {
                _uiState.update { it.copy(editError = error.message ?: "Review the amounts and try again.") }
            }
        }
    }

    fun restockItem(itemId: String, amount: Double) {
        editStock {
            restockItemUseCase(itemId, amount)
        }
    }

    fun reduceItem(itemId: String, amount: Double) {
        editStock {
            adjustInventoryUseCase(itemId, amount)
        }
    }

    fun updateInventoryItem(
        itemId: String,
        itemName: String,
        unit: String,
        currentStock: Double,
        reorderThreshold: Double
    ) {
        val observed = _uiState.value.editingInventoryItem?.takeIf { it.id == itemId } ?: return
        editStock {
            updateInventoryItemUseCase(itemId, itemName, unit, currentStock, reorderThreshold, observed.currentStock)
            _uiState.update { it.copy(editingInventoryItem = null) }
        }
    }

    fun setEditingInventoryItem(item: InventoryItem?) {
        _uiState.update { it.copy(editingInventoryItem = item) }
    }

    fun addNewRawMaterial(name: String, unit: String, startingStock: Double, threshold: Double) {
        editStock {
            val newItem = InventoryItem(
                id = "inv_${UUID.randomUUID()}",
                itemName = name,
                unit = unit,
                currentStock = startingStock,
                reorderThreshold = threshold
            )
            inventoryRepository.insertInventoryItems(listOf(newItem))
            _uiState.update { it.copy(showAddRawMaterialDialog = false) }
        }
    }

    fun selectMenuItem(menuItemId: String) {
        _uiState.update { it.copy(selectedMenuItemId = menuItemId, selectedVariantName = null) }
    }

    fun selectVariant(variantName: String?) {
        _uiState.update { it.copy(selectedVariantName = variantName) }
    }

    fun recipeTargetGroupsFor(item: Item): List<Pair<String, List<String>>> = item.recipeTargetGroups()

    fun linkIngredient(inventoryItemId: String, deductionQuantity: Double) {
        val state = _uiState.value
        val menuItemId = state.selectedMenuItemId ?: return
        val variantName = state.selectedVariantName
        
        editStock {
            val mapping = RecipeMapping(
                id = "r_${UUID.randomUUID()}",
                menuItemId = menuItemId,
                variantName = variantName,
                inventoryItemId = inventoryItemId,
                deductionQuantity = deductionQuantity
            )
            recipeRepository.insertMapping(mapping)
        }
    }

    fun removeMapping(mapping: RecipeMapping) {
        editStock {
            recipeRepository.deleteMapping(mapping)
        }
    }

    fun deleteInventoryItem(itemId: String) {
        editStock { inventoryRepository.deleteInventoryItem(itemId) }
    }

    fun setShowAddRawMaterialDialog(show: Boolean) {
        _uiState.update { it.copy(showAddRawMaterialDialog = show) }
    }

    fun setShowLinkIngredientDialog(show: Boolean) {
        _uiState.update { it.copy(showLinkIngredientDialog = show) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val application = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as CattasticPosApp
                return InventoryViewModel(
                    application.container.inventoryRepository,
                    application.container.recipeRepository,
                    application.container.getMenuUseCase,
                    application.container.restockItemUseCase,
                    application.container.adjustInventoryUseCase,
                    application.container.updateInventoryItemUseCase,
                    application.container.database.stockOperationDao(),
                    application.applicationContext
                ) as T
            }
        }
    }
}
