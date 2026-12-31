package com.kurogane.dividend.model

import com.kurogane.dividend.data.normalizeJapaneseSecurityCode
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/** One observed close. Never combine its amount with independently sourced change fields. */
internal data class PublishedJapaneseQuote private constructor(
    val code: String,
    val date: LocalDate,
    val close: Double,
    val previousClose: Double?
) {
    val isPositive: Boolean get() = previousClose?.let { close >= it } ?: true

    fun movement(): String? {
        val previous = previousClose ?: return null
        val change = close - previous
        val percent = (change / previous) * 100.0
        if (!change.isFinite() || !percent.isFinite()) return null
        val sign = if (change < 0.0) "−" else "+"
        val amount = formatFinancialAmountDisplay(abs(change), Locale.JAPAN)
        return "$sign$amount (${String.format(Locale.JAPAN, "%+.2f%%", percent)})"
    }

    companion object {
        fun from(
            code: String, date: String?, close: Double?, previousClose: Double?, currency: String?
        ): PublishedJapaneseQuote? {
            val normalized = normalizeJapaneseSecurityCode(code)
            if (!normalized.matches(Regex("[0-9][A-Z0-9]{3,4}"))) return null
            val session = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
            val explicitCurrency = currency?.trim()?.uppercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
            if (explicitCurrency != null && explicitCurrency != "JPY") return null
            val price = close?.takeIf { PortfolioMath.validMoney(it) && it > 0.0 } ?: return null
            val previous = previousClose?.takeIf { explicitCurrency == "JPY" && PortfolioMath.validMoney(it) && it > 0.0 }
            return PublishedJapaneseQuote(normalized, session, price, previous)
        }
    }
}
