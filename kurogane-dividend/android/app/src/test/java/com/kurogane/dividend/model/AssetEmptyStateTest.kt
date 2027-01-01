package com.kurogane.dividend.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AssetEmptyStateTest {
    @Test fun restorationAndListLoadingAreNeverShownAsUnregistered() {
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(false, false, false, false, false))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(false, true, false, false, false))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(true, false, false, false, false))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(true, false, true, true, false))
    }

    @Test fun genuinelyEmptyPortfolioCanAccessGuideEvenWithOldFilter() {
        assertEquals(AssetEmptyState.UNREGISTERED, assetEmptyState(true, true, false, false, false))
        assertEquals(AssetEmptyState.UNREGISTERED, assetEmptyState(true, true, false, true, false))
    }

    @Test fun populatedPortfolioWithNoFilterMatchesIsNotFirstUse() {
        assertEquals(AssetEmptyState.FILTERED, assetEmptyState(true, true, true, true, false))
    }

    @Test fun failedLocalLoadIsRecoveryNotUnregisteredEvenWhenDerivedListIsEmpty() {
        assertEquals(AssetEmptyState.RECOVERY_REQUIRED, assetEmptyState(true, false, false, false, true))
        assertEquals(AssetEmptyState.RECOVERY_REQUIRED, assetEmptyState(true, true, false, true, true))
        assertEquals(AssetEmptyState.RECOVERY_REQUIRED, assetEmptyState(true, true, false, false, true))
        assertEquals(AssetEmptyState.RECOVERY_REQUIRED, assetEmptyState(true, true, true, true, true))
        assertEquals(AssetEmptyState.LOADING, assetEmptyState(false, false, false, false, true))
    }

    @Test fun authoritativeClickGateRequiresCompletedSuccessfulEmptyRestore() {
        assertEquals(false, AssetHoldingsReadiness(false, false, false).canOpenFirstUse)
        assertEquals(false, AssetHoldingsReadiness(true, true, false).canOpenFirstUse)
        assertEquals(false, AssetHoldingsReadiness(true, false, true).canOpenFirstUse)
        assertEquals(true, AssetHoldingsReadiness(true, false, false).canOpenFirstUse)
    }

    @Test fun populatedPortfolioWithoutFiltersDoesNotClaimUnregistered() {
        assertEquals(AssetEmptyState.UNAVAILABLE, assetEmptyState(true, true, true, false, false))
    }
}
