package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.PortfolioMathTest.Companion.holding
import com.kurogane.dividend.model.*
import org.junit.Assert.*
import org.junit.Test

class DeletionUndoQueueTest {
    private fun held(code: String = "7203", id: String = "id-$code", shares: Int = 100) =
        DeletedPortfolioItem.Held(holding().copy(code = code, id = id, shares = shares), 1)

    @Test fun exactRecordsAreQueuedInOrderAndConsumedOnlyOnce() {
        val queue = DeletionUndoQueue(nowMillis = { 10 })
        val first = held()
        val second = held("2914")
        val a = queue.offer(first)
        val b = queue.offer(second)
        assertEquals(listOf(a, b), queue.entries.value)
        assertEquals(first, queue.consume(a.token))
        assertNull(queue.consume(a.token))
        assertEquals(listOf(b), queue.entries.value)
        queue.dismiss(b.token)
        assertTrue(queue.entries.value.isEmpty())
    }

    @Test fun expiredAndResetTokensCannotRestoreEvenAfterANewOffer() {
        var now = 100L
        val queue = DeletionUndoQueue(nowMillis = { now }, ttlMillis = 30)
        val a = queue.offer(held())
        assertEquals(30L, queue.remainingMillis(a.token))
        now = 130L
        assertEquals(0L, queue.remainingMillis(a.token))
        queue.expire()
        assertTrue(queue.entries.value.isEmpty())
        assertNull(queue.nextExpiryMillis())
        assertNull(queue.consume(a.token))
        val b = queue.offer(held())
        queue.clear()
        val c = queue.offer(held())
        assertNull(queue.consume(b.token))
        assertEquals(c.item, queue.consume(c.token))
    }

    @Test fun boundedQueueAndReRegisteredCodeSupersedeOldSnapshot() {
        val queue = DeletionUndoQueue(nowMillis = { 0 }, capacity = 2)
        val old = queue.offer(held("7203", "old-id"))
        val second = queue.offer(held("2914"))
        val new = queue.offer(held("7203.T", "new-id", 300))
        assertEquals(listOf(second, new), queue.entries.value)
        assertNull(queue.consume(old.token))
        val third = queue.offer(held("9432"))
        assertEquals(listOf(new, third), queue.entries.value)
        assertNull(queue.consume(second.token))
        assertEquals(300, (queue.consume(new.token) as DeletedPortfolioItem.Held).holding.shares)
    }

    @Test fun confirmationIgnoresQuotesButRejectsChangedIdentityAllocationOrBasis() {
        val base = holding().copy(category = Category.US, code = "AAPL", currency = "$", taxFreeShares = 50)
        val recorded = base.copy(acquisitionJpyBasis = requireNotNull(AcquisitionJpyBasis.record(base, 100_000.0)))
        assertTrue(recorded.copy(price = 1200.0, dps = 25.0).matchesDeletionConfirmation(recorded))
        assertFalse(recorded.copy(shares = 99).matchesDeletionConfirmation(recorded))
        assertFalse(recorded.copy(taxFreeShares = 40).matchesDeletionConfirmation(recorded))
        assertFalse(recorded.copy(id = "other").matchesDeletionConfirmation(recorded))
        assertFalse(recorded.copy(acquisitionJpyBasis = null).matchesDeletionConfirmation(recorded))
        assertFalse(recorded.copy(usWithholdingEnabled = !recorded.usWithholdingEnabled).matchesDeletionConfirmation(recorded))
    }
}
