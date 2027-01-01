package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.DvmBackupPreview
import com.kurogane.dividend.data.DvmBackupKind
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.data.RestorePortfolioState
import com.kurogane.dividend.data.PortfolioImporter
import com.kurogane.dividend.data.AcquisitionJpyBasisConflictException
import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.PortfolioMath.refreshPayout

/** Date is the authenticated bundle creation date, or clearly labelled file metadata. */
data class RestoreSource(val label: String, val date: String? = null, val generationId: String? = null)
data class RestoreCounts(val added: Int = 0, val replaced: Int = 0, val unchanged: Int = 0, val retained: Int = 0)
class StaleRestorePreviewException : IllegalStateException("復元の確認後に端末のデータが変わりました。再確認してください。")

/** The plan carries the exact state seen at preview time. It cannot be constructed by UI callers. */
class PortfolioRestorePreview internal constructor(
    val source: RestoreSource,
    val holdings: RestoreCounts, val watchlist: RestoreCounts, val benefits: RestoreCounts,
    val climates: RestoreCounts, val history: RestoreCounts, val excluded: RestoreCounts,
    val fxConflicts: Int, val backupFiles: Int,
    internal val before: RestorePortfolioState, internal val next: RestorePortfolioState,
    internal val backups: List<DvmBackupPreview>, internal val token: Map<String, String?>,
    val fxReviewRequired: Int = 0
) {
    @Volatile private var discarded = false
    @Synchronized fun discardSensitivePayloads() {
        discarded = true
        backups.forEach { it.payload.fill(0) }
    }
    internal fun isActive(): Boolean = !discarded
    @Synchronized internal fun copyPayloadsForApply(): List<DvmBackupPreview> {
        if (discarded) throw StaleRestorePreviewException()
        return backups.map { it.copy(payload = it.payload.copyOf()) }
    }
}

internal class PortfolioImportCoordinator(private val localImportStore: LocalImportStore) {
    fun preview(backups: List<DvmBackupPreview>, source: RestoreSource, state: RestorePortfolioState,
                token: Map<String, String?>): PortfolioRestorePreview =
        planRestore(backups, source, state, token)

    fun prepare(preview: PortfolioRestorePreview, persistedNext: RestorePortfolioState): com.kurogane.dividend.data.PreparedPortfolioRestore {
        val backups = preview.copyPayloadsForApply()
        return try { localImportStore.preparePortfolioRestore(preview.token, preview.before, persistedNext, backups) }
        finally { backups.forEach { it.payload.fill(0) } }
    }
}

/** Pure matching/merge, no persistence. Conflicting FX basis blocks the entire application. */
internal fun planRestore(backups: List<DvmBackupPreview>, source: RestoreSource, state: RestorePortfolioState,
                         token: Map<String, String?> = emptyMap()): PortfolioRestorePreview {
    require(backups.isNotEmpty()) { "復元するファイルを選択してください" }
    require(backups.map { it.kind }.distinct().size == backups.size) { "同じ種類のバックアップは1つだけ選択してください" }
    require(backups.sumOf { it.payload.size.toLong() } <= 50L * 1024 * 1024) { "まとめて復元するデータが大きすぎます" }
    val copiedBackups = backups.map { it.copy(payload = it.payload.copyOf()) }
    val codeKey: (String) -> String = PortfolioMath::normalizeCode
    val stockGroups = copiedBackups.filter { it.kind == DvmBackupKind.STOCKS }.flatMap { it.stocks }.groupBy { codeKey(it.code) }
    val priorByCode = state.holdings.associateBy { codeKey(it.code) }
    require(priorByCode.size == state.holdings.size) { "端末に同じ銘柄の複数の保有データがあります。確認してください" }
    val replacement = linkedMapOf<String, Holding>()
    var fxConflicts = 0
    stockGroups.forEach { (code, rows) ->
        try {
            val old = priorByCode[code]
            val imported = PortfolioImporter.importStocks(listOfNotNull(old), rows).single()
            replacement[code] = if (old != null && old.sameRestoreFields(imported)) old else imported.copy(dividendMonths = emptyList()).refreshPayout()
        } catch (_: AcquisitionJpyBasisConflictException) {
            fxConflicts++
        }
    }
    val nextHoldings = state.holdings.map { replacement[codeKey(it.code)] ?: it } +
        replacement.filterKeys { it !in priorByCode }.values
    val extras = copiedBackups.map { it.extras }
    val incomingWatchlist = extras.mapNotNull { it.watchlist }.lastOrNull().orEmpty().associateBy { codeKey(it.code) }
    val priorWatchlist = state.watchlist.associateBy { codeKey(it.code) }
    require(priorWatchlist.size == state.watchlist.size) { "端末に同じ監視銘柄が複数あります。確認してください" }
    val nextWatchlist = state.watchlist.map { incomingWatchlist[codeKey(it.code)] ?: it } +
        incomingWatchlist.filterKeys { it !in priorWatchlist }.values
    val incomingBenefits = linkedMapOf<String, List<ShareholderBenefit>>().apply { extras.forEach { putAll(it.shareholderBenefits) } }
    val incomingClimates = linkedMapOf<String, StockClimate>().apply { extras.forEach { putAll(it.stockClimateOverrides) } }
    val incomingHistory = linkedMapOf<Pair<String, Int>, DividendHistoryOverride>().apply {
        extras.forEach { extra -> extra.dividendHistoryOverrides.forEach { (code, rows) -> rows.forEach { put(code to it.year, it) } } }
    }
    val priorHistory = state.history.flatMap { (code, rows) -> rows.map { (code to it.year) to it } }.toMap()
    // Only fields explicitly present in the backup overwrite. The ordinary manual editor's reset semantics remain unchanged.
    val mergedIncomingHistory = incomingHistory.mapValues { (key, incoming) ->
        val old = priorHistory[key]
        if (old == null) incoming else incoming.copy(
            stockPrice = if (incoming.hasStockPriceOverride) incoming.stockPrice else old.stockPrice,
            annualDividend = if (incoming.hasAnnualDividendOverride) incoming.annualDividend else old.annualDividend,
            hasStockPriceOverride = incoming.hasStockPriceOverride || old.hasStockPriceOverride,
            hasAnnualDividendOverride = incoming.hasAnnualDividendOverride || old.hasAnnualDividendOverride
        )
    }
    val nextHistory = state.history.toMutableMap().apply {
        mergedIncomingHistory.entries.groupBy { it.key.first }.forEach { (code, rows) ->
            val incoming = rows.map { it.value }
            put(code, mergeDividendHistoryOverrides(get(code).orEmpty(), incoming.map { it.year }.toSet(), incoming))
        }
    }
    val incomingExcluded = extras.flatMap { it.yieldExcludedCodes }.toSet()
    val next = RestorePortfolioState(nextHoldings, nextWatchlist, state.benefits + incomingBenefits,
        state.excludedCodes + incomingExcluded, state.climates + incomingClimates, nextHistory)
    return PortfolioRestorePreview(source, countRestore(priorByCode, replacement), countRestore(priorWatchlist, incomingWatchlist),
        countRestore(state.benefits, incomingBenefits), countRestore(state.climates, incomingClimates),
        countRestore(priorHistory, mergedIncomingHistory), countRestore(state.excludedCodes.associateWith { true }, incomingExcluded.associateWith { true }),
        fxConflicts, copiedBackups.size, state, next, copiedBackups, token,
        replacement.values.count { it.acquisitionJpyBasis?.requiresReview == true })
}

private fun <K,V> countRestore(previous: Map<K,V>, incoming: Map<K,V>) = RestoreCounts(
    added = incoming.keys.count { it !in previous },
    replaced = incoming.count { (key, value) -> key in previous && previous[key] != value },
    unchanged = incoming.count { (key, value) -> key in previous && previous[key] == value },
    retained = previous.keys.count { it !in incoming }
)

private fun Holding.sameRestoreFields(other: Holding): Boolean =
    id == other.id && code.equals(other.code, true) && name == other.name && shares == other.shares &&
        acqPrice == other.acqPrice && price == other.price && accountType == other.accountType &&
        effectiveTaxFreeShares == other.effectiveTaxFreeShares &&
        !(accountType.contains("複数") && taxFreeShares == null && other.taxFreeShares != null) &&
        category == other.category && currency == other.currency && acquisitionJpyBasis == other.acquisitionJpyBasis
