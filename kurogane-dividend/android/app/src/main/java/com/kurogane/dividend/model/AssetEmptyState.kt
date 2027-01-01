package com.kurogane.dividend.model

/** Distinguish a true new/empty portfolio from an asynchronous or filtered list. */
internal data class AssetHoldingsReadiness(
    val restored: Boolean,
    val loadFailed: Boolean,
    val hasRegisteredHoldings: Boolean
) {
    val canOpenFirstUse: Boolean get() = restored && !loadFailed && !hasRegisteredHoldings
}

internal enum class AssetEmptyState { LOADING, RECOVERY_REQUIRED, UNREGISTERED, FILTERED, UNAVAILABLE }

internal fun assetEmptyState(
    restored: Boolean,
    listReady: Boolean,
    hasRegisteredHoldings: Boolean,
    hasActiveFilters: Boolean,
    loadFailed: Boolean
): AssetEmptyState = when {
    !restored -> AssetEmptyState.LOADING
    loadFailed -> AssetEmptyState.RECOVERY_REQUIRED
    !listReady -> AssetEmptyState.LOADING
    !hasRegisteredHoldings -> AssetEmptyState.UNREGISTERED
    hasActiveFilters -> AssetEmptyState.FILTERED
    else -> AssetEmptyState.UNAVAILABLE
}
