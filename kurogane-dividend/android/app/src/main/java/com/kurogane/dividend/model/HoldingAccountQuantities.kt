package com.kurogane.dividend.model

/** Existing storage records a tax split, not individual account lots. */
internal data class HoldingAccountPrefill(
    val growth: Int, val accumulation: Int, val designated: Int, val general: Int,
    val requiresConfirmation: Boolean, val requiresExplicitQuantity: Boolean = false
)

internal fun Holding.accountQuantityPrefill(): HoldingAccountPrefill {
    val total = shares.coerceAtLeast(0)
    val free = effectiveTaxFreeShares
    val taxable = total - free
    val multiple = accountType.contains("複数")
    val knownTaxFree = PortfolioMath.isTaxFree(accountType) || accountType.contains("つみたて") || accountType.contains("積立")
    val explicitMismatch = !multiple && if (knownTaxFree) taxable > 0 else free > 0
    val unknownSplit = (multiple && taxFreeShares == null) || (taxFreeShares != null && taxFreeShares !in 0..total)
    val ambiguous = multiple || explicitMismatch || (free > 0 && taxable > 0) || unknownSplit
    return HoldingAccountPrefill(
        growth = if (accountType.contains("つみたて") || accountType.contains("積立")) 0 else free,
        accumulation = if (accountType.contains("つみたて") || accountType.contains("積立")) free else 0,
        designated = if (accountType.contains("一般")) 0 else taxable,
        general = if (accountType.contains("一般")) taxable else 0,
        requiresConfirmation = ambiguous,
        requiresExplicitQuantity = unknownSplit
    )
}

/** Never infer a mixed allocation from the ratio of the earlier holding. */
internal fun Holding.taxFreeSharesAfterQuantityEdit(newTotal: Int, explicitFree: Int?): Int? {
    if (newTotal < 0) return null
    val oldFree = effectiveTaxFreeShares
    val oldTaxable = shares - oldFree
    val prefill = accountQuantityPrefill()
    // Legacy multiple-account holdings may have no persisted tax split.  Only
    // a user-supplied absolute allocation can establish it; don't save a guess.
    if (prefill.requiresExplicitQuantity) return explicitFree?.takeIf { it in 0..newTotal }
    if (explicitFree == null) {
        if (newTotal == shares) return oldFree
        // A mixed or inconsistent legacy label must be reviewed explicitly.
        if (prefill.requiresConfirmation) return null
        return if (oldFree == shares && (shares > 0 || PortfolioMath.isTaxFree(accountType))) newTotal else 0
    }
    if (explicitFree !in 0..newTotal) return null
    val newTaxable = newTotal - explicitFree
    // A quantity-only purchase/sale cannot transfer shares between tax accounts.
    return when {
        newTotal > shares && explicitFree >= oldFree && newTaxable >= oldTaxable -> explicitFree
        newTotal < shares && explicitFree <= oldFree && newTaxable <= oldTaxable -> explicitFree
        newTotal == shares && explicitFree == oldFree -> explicitFree
        else -> null
    }
}
