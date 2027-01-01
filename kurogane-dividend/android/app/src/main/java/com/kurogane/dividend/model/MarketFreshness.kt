package com.kurogane.dividend.model

import com.kurogane.dividend.data.CloudflareSecurity
import com.kurogane.dividend.data.FinancialData
import com.kurogane.dividend.data.isIdentityQuarantined
import com.kurogane.dividend.data.normalizeJapaneseSecurityCode
import com.kurogane.dividend.notifications.TseTradingCalendar
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime

/** Presentation-only: neither calculating nor displaying these labels starts data acquisition. */
internal data class FreshnessPosition(val code: String, val displayedPrice: Double)
internal enum class QuoteFreshness { LatestCompleted, Previous, Unknown }
internal data class FreshnessQuote(val date: LocalDate?, val status: QuoteFreshness)
internal data class MarketFreshnessSummary(val lines: List<String>)

internal object MarketFreshness {
    private fun reviewRequired(security: CloudflareSecurity?): Boolean =
        security?.listingStatus == "inactive" || isIdentityQuarantined(security?.identityStatus)
    fun quote(
        displayedPrice: Double,
        observed: PublishedJapaneseQuote?,
        security: CloudflareSecurity?,
        latestCompleted: LocalDate,
        isTradingSession: (LocalDate) -> Boolean = TseTradingCalendar::isTradingSession
    ): FreshnessQuote {
        // Do not attach a date to a different stored or manually entered value.
        val date = observed?.takeIf { it.close == displayedPrice && it.close > 0.0 }
            ?.date?.takeIf { !it.isAfter(latestCompleted) && isTradingSession(it) }
        if (date == null) return FreshnessQuote(null, QuoteFreshness.Unknown)
        val unavailable = security?.quoteStatus == "unavailable" || reviewRequired(security)
        return FreshnessQuote(date, if (!unavailable && date == latestCompleted) QuoteFreshness.LatestCompleted
            else QuoteFreshness.Previous)
    }

    private fun financialPeriod(financial: FinancialData?, today: LocalDate): YearMonth? =
        financial?.period?.takeIf { it.matches(Regex("\\d{4}[/\\-]\\d{2}")) }
            ?.replace('/', '-')?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
            ?.takeIf { it.year in 1900..2100 && it <= YearMonth.from(today) }

    private fun savedDate(raw: String?, today: LocalDate): LocalDate? =
        raw?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.takeIf { it.year in 1900..2100 && !it.isAfter(today) }

    private enum class DividendEvidence { CompanyForecast, IssuerActual, CalendarHistory, Unknown }

    private fun dividendEvidence(financial: FinancialData?, today: LocalDate): DividendEvidence {
        if (financial == null) return DividendEvidence.Unknown
        if (financial.forecastPeriodEnd?.isAfter(today) == true &&
            AnnualDividendResolver.issuerForecast(financial, today) != null) return DividendEvidence.CompanyForecast
        if (financial.issuerDividendHistoryStatus == "available" && financial.issuerDividends.any { it.comparableDps != null })
            return DividendEvidence.IssuerActual
        if (financial.dividendHistoryBasis == "calendar_year_observed_distributions" &&
            financial.dividendShareBasisStatus != "unverified_incomplete_corporate_action_history" && financial.dividends.isNotEmpty())
            return DividendEvidence.CalendarHistory
        return DividendEvidence.Unknown
    }

    private fun <T : Comparable<T>> range(values: List<T>): String? {
        val first = values.minOrNull() ?: return null
        val last = values.maxOrNull() ?: first
        return if (first == last) first.toString() else "$first〜$last"
    }

    /** Aggregate distinct Japanese securities; foreign/fund values lack the same exchange/session evidence. */
    fun portfolio(
        positions: List<FreshnessPosition>,
        otherCount: Int,
        quotes: Map<String, PublishedJapaneseQuote>,
        securities: Map<String, CloudflareSecurity>,
        financials: Map<String, FinancialData>,
        now: ZonedDateTime,
        catalogResponseAtMillis: Long? = null
    ): MarketFreshnessSummary {
        val today = now.withZoneSameInstant(com.kurogane.dividend.time.JapanMarketDate.zone).toLocalDate()
        val latest = TseTradingCalendar.latestCompletedSessionDate(now)
        val byCode = positions.groupBy { normalizeJapaneseSecurityCode(it.code) }
        if (byCode.isEmpty()) return MarketFreshnessSummary(if (otherCount > 0)
            listOf("国内株以外の価格基準日：未確認") else emptyList())
        val sessionChecks = mutableMapOf<LocalDate, Boolean>()
        val observations = byCode.map { (code, entries) ->
            val prices = entries.map { it.displayedPrice }.distinct()
            if (prices.size != 1) FreshnessQuote(null, QuoteFreshness.Unknown)
            else quote(prices.single(), quotes[code], securities[code], latest) { date ->
                sessionChecks.getOrPut(date) { TseTradingCalendar.isTradingSession(date) }
            }
        }
        val dated = observations.mapNotNull { it.date }
        val previous = observations.count { it.status == QuoteFreshness.Previous }
        val unknown = observations.count { it.status == QuoteFreshness.Unknown }
        val latestCount = observations.count { it.status == QuoteFreshness.LatestCompleted }
        val lines = mutableListOf("国内株 終値基準日：${range(dated) ?: "未確認"}（${dated.size}/${byCode.size}銘柄）")
        if (latestCount == byCode.size) lines += "取引所の直近確定終値の日付に一致"
        else lines += "前回の値 ${previous}・基準日未確認 ${unknown} 銘柄"
        if (otherCount > 0) lines += "国内株以外の価格基準日：未確認"
        val receipt = catalogResponseAtMillis?.takeIf { it in 1L..now.toInstant().toEpochMilli() }
            ?.let { java.time.Instant.ofEpochMilli(it).atZone(com.kurogane.dividend.time.JapanMarketDate.zone) }
            ?.takeIf { it.year in 1900..2100 }
            ?.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        // A response may be partial. It is not the quote's observation date,
        // nor an assertion that every symbol received new data.
        if (receipt != null) lines += "価格一覧の前回応答：$receipt（日本時間）"
        // A cached period for a quarantined/reused code cannot identify the
        // currently listed issuer. Keep prior values visible elsewhere but do
        // not count those records as verified source evidence here.
        val reviewCount = byCode.keys.count { reviewRequired(securities[it]) }
        if (reviewCount > 0) lines += "銘柄識別・掲載状況 要確認 $reviewCount 銘柄"
        val financialRows = byCode.keys.map { code -> financials[code]?.takeUnless { reviewRequired(securities[code]) } }
        val periods = financialRows.mapNotNull { financialPeriod(it, today) }
        lines += "保存済み財務資料 決算期：${range(periods) ?: "未確認"}（${periods.size}/${byCode.size}銘柄）"
        val evidence = financialRows.map { dividendEvidence(it, today) }
        val forecasts = evidence.count { it == DividendEvidence.CompanyForecast }
        val actuals = evidence.count { it == DividendEvidence.IssuerActual }
        val histories = evidence.count { it == DividendEvidence.CalendarHistory }
        val missing = evidence.count { it == DividendEvidence.Unknown }
        lines += "配当資料：IRBANK会社予想 $forecasts・実績 $actuals・暦年記録 $histories・未確認 $missing"
        return MarketFreshnessSummary(lines)
    }

    fun detail(
        japanese: Boolean,
        displayedPrice: Double,
        published: PublishedJapaneseQuote?,
        security: CloudflareSecurity?,
        financial: FinancialData?,
        financialSavedDate: String?,
        financialLoading: Boolean,
        financialError: Boolean,
        now: ZonedDateTime
    ): MarketFreshnessSummary {
        val today = now.withZoneSameInstant(com.kurogane.dividend.time.JapanMarketDate.zone).toLocalDate()
        if (!japanese) return MarketFreshnessSummary(listOf("価格基準日：未確認"))
        // Same precedence as StockDetail's displayed holding: published observation, then detail quote.
        val detailQuote = security?.let { PublishedJapaneseQuote.from(it.code, it.marketPriceDate, it.marketPrice,
            it.marketPreviousClose, it.marketPriceCurrency) }
        val observation = quote(displayedPrice, published ?: detailQuote, security, TseTradingCalendar.latestCompletedSessionDate(now))
        val priceState = when (observation.status) {
            QuoteFreshness.LatestCompleted -> "直近の確定終値の日付に一致"
            QuoteFreshness.Previous -> "前回の値・最新終値未反映"
            QuoteFreshness.Unknown -> "基準日未確認"
        }
        val lines = mutableListOf(if (observation.date != null) "終値基準日：${observation.date}（$priceState）" else "終値基準日：未確認")
        val period = financialPeriod(financial, today)
        val state = when {
            reviewRequired(security) && financial != null -> "銘柄識別・掲載状況要確認・保存済み資料"
            reviewRequired(security) -> "銘柄識別・掲載状況要確認"
            financialLoading && financial != null -> "取得中・保存済み資料"
            financialLoading -> "取得中"
            financialError && financial != null -> "取得失敗・保存済み資料"
            financialError -> "取得失敗"
            financial != null -> "保存済み資料"
            else -> "未確認"
        }
        lines += "財務決算期：${period ?: "未確認"}（$state）"
        // The existing cache records only a JST success date, not an exact receipt timestamp.
        val receipt = financial?.let { savedDate(financialSavedDate, today) }
        lines += "財務資料の端末保存日：${receipt ?: "未確認"}"
        val dividend = if (reviewRequired(security)) "要確認（現在の銘柄への紐付け未確認）" else when (dividendEvidence(financial, today)) {
            DividendEvidence.CompanyForecast -> "IRBANK会社予想（${financial?.forecastPeriodEnd}まで）"
            DividendEvidence.IssuerActual -> "IRBANK実績資料"
            DividendEvidence.CalendarHistory -> {
                val historySource = security?.dataRetrieval?.dividendHistory?.source
                if (historySource in setOf("yfinance_history", "yfinance_history_chart", "Yahoo Finance via yfinance"))
                    "暦年配当記録（Yahoo Finance）" else "暦年配当記録（取得元は未確認）"
            }
            DividendEvidence.Unknown -> "未確認"
        }
        lines += "配当資料：$dividend"
        return MarketFreshnessSummary(lines)
    }
}
