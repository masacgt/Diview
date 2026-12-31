package com.kurogane.dividend.model

import com.kurogane.dividend.time.JapanMarketDate
import java.util.Locale
import kotlin.math.round

data class HoldingAllocation(val shares: Int, val acquisitionPrice: Double, val accountType: String)

/** Portfolio aggregates carry JPY explicitly after quote-currency and price-basis conversion. */
@JvmInline
value class JpyAmount(val value: Double)

/** Validation and arithmetic shared by imports, editing and multi-account registration. */
object PortfolioMath {
    fun portfolioYield(dividend: JpyAmount, valuation: JpyAmount, cost: JpyAmount, basis: String): Double =
        portfolioYield(dividend.value, valuation.value, cost.value, basis)

    fun portfolioYield(dividend: Double, valuation: Double, cost: Double, basis: String): Double {
        val denominator = if (basis == "cost") cost else valuation
        return if (denominator > 0) (dividend / denominator * 100).takeIf(Double::isFinite) ?: 0.0 else 0.0
    }

    fun portfolioYieldForHoldings(holdings: List<Holding>, excludedCodes: Set<String>, taxMode: String, basis: String): Double {
        val included = holdings.filterNot { normalizeCode(it.code) in excludedCodes }
        return portfolioYield(
            sumJpyAmounts(included.mapNotNull { it.getEffectiveAnnualDividendJpy(taxMode) }),
            sumJpyAmounts(included.mapNotNull { it.valuationJpy }),
            sumJpyAmounts(included.mapNotNull { it.costJpy }),
            basis
        )
    }

    /** Each position occurs once; positions strictly below the threshold form the final group when enabled. */
    fun compositionGroups(values: List<Double>, thresholdPercent: Int, aggregateOther: Boolean = true): List<List<Int>> {
        if (!aggregateOther) return values.indices.map(::listOf)
        val total = values.sum()
        if (total <= 0) return emptyList()
        val (small, large) = values.indices.partition { values[it] / total * 100 < thresholdPercent.coerceIn(1, 10) }
        return large.map { listOf(it) } + if (small.isEmpty()) emptyList() else listOf(small)
    }

    fun validMoney(value: Double): Boolean = value.isFinite() && value >= 0.0 && value <= 1.0e12

    fun hasValidMoneyBasis(category: Category, currency: String): Boolean = when (category) {
        Category.JAPAN, Category.FUND -> currency == "¥"
        Category.US -> currency == "$"
    }

    fun hasValidMoneyBasis(category: String, currency: String): Boolean = when (category) {
        "jp" -> currency == "¥"
        "us" -> currency == "$"
        else -> false
    }

    fun validHoldingQuoteAmount(value: Double, category: Category, currency: String): Boolean =
        validMoney(value) && hasValidMoneyBasis(category, currency)

    fun holdingJpyAmount(holding: Holding, amount: Double, quantity: Long = holding.shares.toLong()): JpyAmount? {
        if (!validHoldingQuoteAmount(amount, holding.category, holding.currency) || quantity < 0) return null
        val currencyFactor = when (holding.currency) {
            "¥" -> 1.0
            "$" -> holding.usdJpyRate?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            else -> return null
        }
        val priceBasis = if (holding.category == Category.FUND) 10_000.0 else 1.0
        val jpy = amount * quantity.toDouble() / priceBasis * currencyFactor
        return JpyAmount(jpy).takeIf { jpy.isFinite() }
    }

    fun sumJpyAmounts(amounts: Iterable<JpyAmount>): JpyAmount =
        JpyAmount(amounts.sumOf { it.value })

    fun wholeShares(value: Double?): Int? = value?.takeIf {
        it.isFinite() && it >= 0.0 && it <= Int.MAX_VALUE.toDouble() && it % 1.0 == 0.0
    }?.toInt()

    fun normalizeCode(code: String): String = code.trim().uppercase(Locale.ROOT)

    fun validCode(code: String): Boolean = code.isNotBlank() && code.length <= 256 &&
        code.none { it.isISOControl() || it == '/' || it == '?' || it == '#' }

    fun isTaxFree(account: String): Boolean = account.uppercase(Locale.ROOT).contains("NISA") ||
        account.contains("非課税") || account.equals("iDeCo", ignoreCase = true)

    fun yieldPercent(dividend: Double, price: Double): Double =
        if (validMoney(dividend) && validMoney(price) && price > 0.0) {
            (dividend / price * 100.0).takeIf(Double::isFinite) ?: 0.0
        } else 0.0

    fun adjustedTarget(current: Double, delta: Double): Double {
        require(current.isFinite() && delta.isFinite()) { "利回りは有限の数値を指定してください" }
        if (delta == 0.0) return current.coerceIn(0.1, 100.0)
        val currentHundredths = round(current.coerceIn(0.1, 100.0) * 100.0).toInt()
        val currentTick = currentHundredths / 5
        val nextTick = if (delta > 0.0) {
            currentTick + 1
        } else if (currentHundredths % 5 == 0) {
            currentTick - 1
        } else {
            currentTick
        }
        return (nextTick * 5 / 100.0).coerceIn(0.1, 100.0)
    }

    fun addShares(current: Int, delta: Int): Int =
        (current.toLong() + delta).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    fun mergeAllocations(holding: Holding, allocations: List<HoldingAllocation>): Holding {
        require(allocations.isNotEmpty()) { "口座を指定してください" }
        require(hasValidMoneyBasis(holding.category, holding.currency)) { "通貨と銘柄区分が一致しません" }
        require(allocations.all { it.shares >= 0 && validMoney(it.acquisitionPrice) && it.accountType.isNotBlank() }) {
            "数量・取得単価・口座を確認してください"
        }
        val total = holding.shares.toLong() + allocations.sumOf { it.shares.toLong() }
        require(total in 1..Int.MAX_VALUE.toLong()) { "保有数量が上限を超えています" }
        val oldFree = holding.effectiveTaxFreeShares
        val free = oldFree.toLong() + allocations.filter { isTaxFree(it.accountType) }.sumOf { it.shares.toLong() }
        val average = (holding.shares * holding.acqPrice + allocations.sumOf { it.shares * it.acquisitionPrice }) / total
        val accounts = (listOf(holding.accountType).filter { holding.shares > 0 } +
            allocations.filter { it.shares > 0 }.map { it.accountType }).distinct()
        return holding.copy(
            shares = total.toInt(), acqPrice = average, taxFreeShares = free.toInt(),
            accountType = accounts.singleOrNull() ?: "複数口座",
            yoc = yieldPercent(holding.dps, average)
        ).reconcileAcquisitionJpyBasis(forceReview = allocations.any { it.shares > 0 }).refreshPayout()
    }

    fun Holding.refreshPayout(): Holding {
        val months = dividendMonths.filter { it in 1..12 }.distinct()
        val payout = shares * dps / priceUnit / months.size.coerceAtLeast(1)
        val currentMonth = JapanMarketDate.today().monthValue
        val nextMonth = months.firstOrNull { it >= currentMonth } ?: months.firstOrNull()
        val amount = "$currency${java.text.NumberFormat.getNumberInstance(Locale.JAPAN).format(payout)}"
        return copy(
            yieldRate = liveYield, yoc = liveYoc, nextPayoutAmount = amount,
            nextPayoutTiming = if (isNoDividendConfirmed) "無配" else nextMonth?.let { "次回: ${it}月 ($amount)" } ?: "配当月未取得"
        )
    }
}
