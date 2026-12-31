package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.PortfolioMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-memory only. The exact removed record, never a reconstructed or proportional allocation. */
sealed interface DeletedPortfolioItem {
    val code: String
    val name: String
    data class Held(val holding: Holding, val originalIndex: Int) : DeletedPortfolioItem {
        override val code: String get() = holding.code
        override val name: String get() = holding.name
    }
    data class Watched(val stock: WatchlistStock, val originalIndex: Int, val visibleNextCode: String? = null) : DeletedPortfolioItem {
        override val code: String get() = stock.code
        override val name: String get() = stock.name
    }
}

data class DeletionUndoEntry internal constructor(val token: Long, val item: DeletedPortfolioItem, val expiresAtMillis: Long)

/** A bounded, monotonic-time queue independent of any Compose navigation destination. */
internal class DeletionUndoQueue(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMillis: Long = 30_000L,
    private val capacity: Int = 8
) {
    private val mutableEntries = MutableStateFlow<List<DeletionUndoEntry>>(emptyList())
    val entries = mutableEntries.asStateFlow()
    private var nextToken = 0L
    init { require(ttlMillis > 0 && capacity > 0) }

    private fun key(item: DeletedPortfolioItem): Pair<Boolean, String> {
        val normalized = PortfolioMath.normalizeCode(item.code)
        val japanese = when (item) {
            is DeletedPortfolioItem.Held -> item.holding.category == com.kurogane.dividend.model.Category.JAPAN
            is DeletedPortfolioItem.Watched -> item.stock.category == "jp"
        }
        return (item is DeletedPortfolioItem.Held) to if (japanese) normalized.removeSuffix(".T") else normalized
    }

    @Synchronized fun offer(item: DeletedPortfolioItem): DeletionUndoEntry {
        val now = nowMillis()
        val entry = DeletionUndoEntry(++nextToken, item, now + ttlMillis)
        // A second deletion of a re-registered code supersedes its older snapshot.
        mutableEntries.value = (mutableEntries.value.filter { it.expiresAtMillis > now && key(it.item) != key(item) } + entry).takeLast(capacity)
        return entry
    }

    @Synchronized fun expire() {
        val now = nowMillis()
        mutableEntries.value = mutableEntries.value.filter { it.expiresAtMillis > now }
    }

    @Synchronized fun remainingMillis(token: Long): Long =
        mutableEntries.value.firstOrNull { it.token == token }?.let { (it.expiresAtMillis - nowMillis()).coerceAtLeast(0) } ?: 0

    @Synchronized fun nextExpiryMillis(): Long? = mutableEntries.value.minOfOrNull { it.expiresAtMillis }?.let { (it - nowMillis()).coerceAtLeast(0) }

    @Synchronized fun dismiss(token: Long) { mutableEntries.value = mutableEntries.value.filterNot { it.token == token } }

    @Synchronized fun consume(token: Long): DeletedPortfolioItem? {
        val entry = mutableEntries.value.firstOrNull { it.token == token }
        dismiss(token)
        return entry?.takeIf { it.expiresAtMillis > nowMillis() }?.item
    }

    @Synchronized fun clear() { mutableEntries.value = emptyList() }
}

/** Reject a stale confirmation if acquisition identity/amounts changed; transient quotes do not invalidate it. */
internal fun Holding.matchesDeletionConfirmation(expected: Holding): Boolean =
    id == expected.id && code.equals(expected.code, true) && category == expected.category && currency == expected.currency &&
        shares == expected.shares && acqPrice == expected.acqPrice && accountType == expected.accountType &&
        taxFreeShares == expected.taxFreeShares && acquisitionJpyBasis == expected.acquisitionJpyBasis &&
        (category != com.kurogane.dividend.model.Category.US || usWithholdingEnabled == expected.usWithholdingEnabled)
