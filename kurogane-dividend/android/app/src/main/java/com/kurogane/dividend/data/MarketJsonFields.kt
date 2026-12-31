package com.kurogane.dividend.data

import com.kurogane.dividend.model.PortfolioMath
import org.json.JSONObject

internal fun JSONObject.numberOrNull(key: String): Double? =
        if (isNull(key) || !has(key)) null else optDouble(key).takeIf { it.isFinite() }

internal fun isSecurityCode(code: String) = code.matches(Regex("[A-Z0-9.\\-]{1,16}"))

internal fun JSONObject.hasConfirmedNoDividend(): Boolean =
    optString("dividend_status").equals("no_dividend", ignoreCase = true) || optBoolean("is_no_dividend", false)

internal fun JSONObject.stringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf(String::isNotBlank)

internal fun JSONObject.hasUnknownDividendStatus(): Boolean =
    optString("dividend_status").equals("unknown", ignoreCase = true)

internal fun JSONObject.annualDividendPerShareOrNull(): Double? {
    if (hasConfirmedNoDividend()) return 0.0
    if (hasTrailingTwelveMonthPeriod()) return null
    if (hasUnknownDividendStatus() && !hasConfirmedNoDividend()) return null
    val amount = if (!has("annual_dividend_per_share") || isNull("annual_dividend_per_share")) null
        else optDouble("annual_dividend_per_share").takeIf(Double::isFinite)
    return amount
        ?.takeIf { it >= 0.0 && PortfolioMath.validMoney(it) }
}

internal fun JSONObject.hasTrailingTwelveMonthPeriod(): Boolean =
    optString("dividend_period") == "trailing_12_months"

internal fun JSONObject.hasDividendStatus(): Boolean = has("dividend_status") || has("is_no_dividend")
