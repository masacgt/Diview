package com.kurogane.dividend.data

import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate

internal data class RestorePortfolioState(
    val holdings: List<Holding>, val watchlist: List<WatchlistStock>,
    val benefits: Map<String, List<ShareholderBenefit>>, val excludedCodes: Set<String>,
    val climates: Map<String, StockClimate>, val history: Map<String, List<DividendHistoryOverride>>
)

internal data class PreparedPortfolioRestore(
    val expected: Map<String, String?>,
    val replacement: Map<String, String>,
    val encryptedRecovery: String
)

internal class RestoreStorageChangedException : IllegalStateException("Restore source state changed")
