package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.PortfolioMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class WatchlistEditor(
    private val stocks: MutableStateFlow<List<WatchlistStock>>,
    private val canEdit: () -> Boolean,
    private val usdJpy: () -> Double?,
    private val requestSave: () -> Unit,
    private val applyCachedDividendMonths: () -> Unit
) {
    fun updateTargetYield(code: String, delta: Double) {
        if (!canEdit()) return
        stocks.update { list ->
            list.map { stock ->
                if (stock.code == code) {
                    if (!delta.isFinite()) return@map stock
                    val newTarget = PortfolioMath.adjustedTarget(stock.targetYield, delta)
                    stock.copy(targetYield = newTarget, targetPrice = stock.dps / (newTarget / 100))
                } else stock
            }
        }
        requestSave()
    }

    fun toggleWatchlistStock(code: String) {
        if (!canEdit()) return
        stocks.update { list ->
            list.map { stock ->
                if (stock.code == code) {
                    stock.copy(alertEnabled = !stock.alertEnabled)
                } else stock
            }
        }
        requestSave()
    }

    fun removeWatchlistStock(code: String): WatchlistStock? {
        if (!canEdit()) return null
        val removed = stocks.value.firstOrNull { it.code.equals(code, true) } ?: return null
        stocks.update { list -> list.filterNot { it.code.equals(code, true) } }
        requestSave()
        return removed
    }

    fun restoreWatchlistStock(stock: WatchlistStock, originalIndex: Int? = null): Boolean {
        if (!canEdit()) return false
        if (stocks.value.any { it.code.equals(stock.code, true) || (it.category == "jp" && stock.category == "jp" &&
                PortfolioMath.normalizeCode(it.code).removeSuffix(".T") == PortfolioMath.normalizeCode(stock.code).removeSuffix(".T")) }) return false
        stocks.update { list -> list.toMutableList().apply { add(originalIndex?.coerceIn(0, size) ?: size, stock) } }
        requestSave()
        return true
    }

    fun toggleWatchlistMembership(holding: Holding) {
        if (!canEdit()) return
        stocks.update { list ->
            if (list.any { it.code.equals(holding.code, true) }) list.filterNot { it.code.equals(holding.code, true) }
            else list + WatchlistStock(holding.code, holding.name, holding.market, holding.sector,
                if (holding.category == Category.US) "us" else "jp", holding.price, holding.currency, holding.dps,
                holding.liveYield, holding.liveYield.coerceAtLeast(0.1), holding.price, holding.dailyChange, holding.isPositive,
                holding.dividendMonths, holding.nextPayoutTiming, "", false, usdJpyRate = usdJpy(),
                isNoDividendConfirmed = holding.isNoDividendConfirmed)
        }
        requestSave()
        applyCachedDividendMonths()
    }

    fun addHoldingToWatchlist(holding: Holding) {
        if (!canEdit()) return
        val stock = WatchlistStock(
            holding.code, holding.name, holding.market, holding.sector,
            if (holding.category == Category.US) "us" else "jp", holding.price, holding.currency, holding.dps,
            holding.liveYield, holding.liveYield.coerceAtLeast(0.1), holding.price, holding.dailyChange, holding.isPositive,
            holding.dividendMonths, holding.nextPayoutTiming, "", false, usdJpyRate = usdJpy(),
            isNoDividendConfirmed = holding.isNoDividendConfirmed,
            yfinanceYieldRate = holding.yfinanceYieldRate,
            irbankYieldRate = holding.irbankYieldRate,
            irbankYieldDps = holding.irbankYieldDps
        )
        stocks.update { list ->
            if (list.any { it.code.equals(holding.code, true) }) list else list + stock
        }
        requestSave()
        applyCachedDividendMonths()
    }
}
