package com.example.cattasticpos.domain.usecase

import com.example.cattasticpos.domain.repository.InventoryRepository

class AdjustInventoryUseCase(
    private val inventoryRepository: InventoryRepository
) {
    suspend operator fun invoke(itemId: String, reduceAmount: Double) {
        if (!reduceAmount.isFinite() || reduceAmount <= 0) return
        // This is a removal, not a count. Record the quantity taken rather than
        // replacing a balance that may already include a different terminal's sale.
        inventoryRepository.decrementStock(itemId, reduceAmount)
    }
}
