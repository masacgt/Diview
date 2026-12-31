package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.DvmBackupPreview
import com.kurogane.dividend.data.DvmBackupKind
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.data.PortfolioImporter
import com.kurogane.dividend.model.PortfolioMath.refreshPayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PortfolioImportCoordinator(private val localImportStore: LocalImportStore) {
    data class ImportedPortfolio(
        val holdings: List<Holding>,
        val watchlist: List<WatchlistStock>?,
        val benefits: Map<String, List<ShareholderBenefit>>,
        val excludedCodes: Set<String>,
        val climates: Map<String, StockClimate>,
        val dividendHistory: Map<String, List<DividendHistoryOverride>>
    )

    suspend fun importBackups(
        backups: List<DvmBackupPreview>,
        holdings: List<Holding>,
        watchlist: List<WatchlistStock>,
        benefits: Map<String, List<ShareholderBenefit>>,
        excludedCodes: Set<String>,
        climates: Map<String, StockClimate>,
        history: Map<String, List<DividendHistoryOverride>>
    ): ImportedPortfolio {
        val stocks = backups.filter { it.kind == DvmBackupKind.STOCKS }.flatMap { it.stocks }
        val next = PortfolioImporter.importStocks(holdings, stocks).map {
            it.copy(dividendMonths = emptyList()).refreshPayout()
        }
        val extras = backups.map { it.extras }
        val watchlistBackup = extras.mapNotNull { it.watchlist }.lastOrNull()
        val nextWatchlist = watchlist.toMutableList().apply {
            watchlistBackup.orEmpty().forEach { imported ->
                val index = indexOfFirst { it.code.equals(imported.code, ignoreCase = true) }
                if (index >= 0) this[index] = imported else add(imported)
            }
        }
        val nextBenefits = benefits.toMutableMap().apply { extras.forEach { putAll(it.shareholderBenefits) } }
        val nextExcludedCodes = excludedCodes + extras.flatMap { it.yieldExcludedCodes }
        val nextClimates = climates.toMutableMap().apply { extras.forEach { putAll(it.stockClimateOverrides) } }
        val nextDividendHistory = history.toMutableMap().apply {
            extras.forEach { extra ->
                extra.dividendHistoryOverrides.forEach { (code, rows) ->
                    put(code, mergeDividendHistoryOverrides(get(code).orEmpty(), rows.map { it.year }.toSet(), rows))
                }
            }
        }
        withContext(Dispatchers.IO) {
            if (watchlistBackup != null) localImportStore.saveWatchlist(nextWatchlist)
            backups.forEach { preview -> localImportStore.saveBackup(preview.kind, preview.payload) }
            localImportStore.saveShareholderBenefits(nextBenefits)
            localImportStore.saveStockClimateOverrides(nextClimates)
            localImportStore.saveYieldExcludedCodes(nextExcludedCodes)
            localImportStore.saveDividendHistoryOverrides(nextDividendHistory)
        }
        return ImportedPortfolio(
            next, nextWatchlist.takeIf { watchlistBackup != null }, nextBenefits,
            nextExcludedCodes, nextClimates, nextDividendHistory
        )
    }
}
