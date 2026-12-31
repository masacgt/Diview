package com.kurogane.dividend.model

/** Distinguish a true new/empty portfolio from an asynchronous or filtered list. */
internal enum class AssetEmptyState { LOADING, UNREGISTERED, FILTERED, UNAVAILABLE }

internal fun assetEmptyState(
    restored: Boolean,
    listReady: Boolean,
    hasRegisteredHoldings: Boolean,
    hasActiveFilters: Boolean
): AssetEmptyState = when {
    !restored || !listReady -> AssetEmptyState.LOADING
    !hasRegisteredHoldings -> AssetEmptyState.UNREGISTERED
    hasActiveFilters -> AssetEmptyState.FILTERED
    else -> AssetEmptyState.UNAVAILABLE
}
