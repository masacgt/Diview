package com.kurogane.dividend.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AssetEmptyStateTest {
    @Test fun restorationAndListLoadingAreNeverShownAsUnregistered() {
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(false, false, false, false))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(false, true, false, false))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(true, false, false, false))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(true, false, true, true))
    }

    @Test fun genuinelyEmptyPortfolioCanAccessGuideEvenWithOldFilter() {
        assertEquals(AssetEmptyState.UNREGISTERED, assetEmptyState(true, true, false, false))
        assertEquals(AssetEmptyState.UNREGISTERED, assetEmptyState(true, true, false, true))
    }

    @Test fun populatedPortfolioWithNoFilterMatchesIsNotFirstUse() {
        assertEquals(AssetEmptyState.FILTERED, assetEmptyState(true, true, true, true))
    }

    @Test fun populatedPortfolioWithoutFiltersDoesNotClaimUnregistered() {
        assertEquals(AssetEmptyState.UNAVAILABLE, assetEmptyState(true, true, true, false))
    }
}
