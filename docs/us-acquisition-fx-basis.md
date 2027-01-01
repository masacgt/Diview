# US holding acquisition JPY basis

## Current reference display (stage 1a)

Before stage 1b, the historical acquisition FX rate or yen amount was not part of the stored
holding. The existing conversion multiplies USD quote and USD acquisition
price by the same **current** exchange rate. This is quote-price movement
expressed in JPY, not the gain including historical exchange-rate movement.
The UI labels the affected cost/gain/yield values as reference values.
Existing holdings, acquisition data, allocation arithmetic, imports, and
backups are unchanged. Neither a missing historical rate nor a missing
current quote/rate is an observed zero.

`HoldingFxGain.summarize` implements the distinct calculation for an explicitly
supplied acquisition JPY total (persisted and editable in stage 1b):

- Current valuation = current USD quote x shares x current JPY/USD rate.
- Reference acquisition = stored USD unit acquisition x shares x current rate.
- Gain including FX = valuation minus explicitly supplied total JPY acquisition
  for the currently held position.
- FX component = reference acquisition minus explicit original JPY acquisition.
  This convention attributes the currency movement on the USD acquisition
  basis separately; when the original total is unavailable the FX component
  is unknown, not zero. The USD price movement component is calculated at the
  current exchange rate.
- A known zero acquisition amount has an undefined percentage, not an
  artificially infinite yield. Domestic stock and ¥ fund calculations are
  unchanged. Invalid inputs and unavailable valuation return no calculation.

## Stage 1b implementation after mixed-account allocation support

Prefer optional **total acquisition amount in yen for shares currently held**,
entered from a broker's records, rather than requiring transaction history or
guessing a historical rate. A user with separately known acquisition rate(s)
can calculate a quantity-weighted total for the currently retained lots, or
enter a known aggregate. Clearly identify the amount as manually recorded,
not a verified tax calculation. Keep the USD acquisition unit price for
ordinary quantity, dividend, allocation and USD price computations.

Persist the additive optional basis alongside the current position and bind it
to shares, USD unit acquisition, currency and account allocation state. Old
holdings/backups without it remain unknown; do not synthesize it from current
FX. A quote/FX refresh or name change must preserve a valid historical basis.
For acquisition edits, additions, sales and imports, keep only a basis known
to apply to the resulting position: a correctly weighted total is acceptable
when all contributing lots are known; otherwise invalidate the exact
calculation until the user confirms the new total. In particular do not
silently apply the old total after a partial sale, and do not revive a
previous basis solely because a newly imported share count and average USD
price happen to match. Clear on incompatible mutation, not merely on read.

The next implementation must cover every holding mutation path (including
multi-account allocator after its integration, inline/modal edit, CSV and
DVM import, delete/undo/restore, local reset), LocalImportStore persistence
and automatic snapshots, and optional versioned portable-backup data. New
backup fields should be additive and validated; old backup formats continue
to read with the historical basis unknown. Keep the legacy USD acquisition
fields and existing data intact. Avoid a compulsory database migration.

The UI should offer a small optional edit control and a clear/remove value
action for US positions only. Show whether the displayed gain includes the
recorded FX basis or is a reference; portfolio aggregates must not mix known
and unknown values and claim exact gain. If any constituent basis is missing,
show the confirmed subset separately with coverage, or label the all-holdings
view reference. Consider the affected cost and yield-on-cost displays and
sorting across the same scope. Do not change historical charts into supposed
transaction-return records.

Verify synthetic mixed-account additions/sales, all-known/partially-known
positions, same-price FX-only movement, USD price plus FX movement, missing
and invalid FX/cost, quote refresh preservation, old/new backup round-trip,
and an import/edit that changes position basis. No historical FX service,
Worker/R2 schema change or live network call is needed.

## Stage 1b candidate

The asset-management US holding card now opens an optional yen-acquisition
total dialog. The user's saved value is associated with the code, current
shares, aggregate USD acquisition unit price and effective tax-free share
count. This is a manually entered whole-position total, not per-lot history.
The UI identifies recorded-basis gain and separately displays the FX
component. Aggregate cost and gain use stored original yen cost when valid;
missing records use current-rate reference values and are identified as such.

If position identity, quantity or acquisition costs change, the old explicit
amount is retained with a review-required flag; it is excluded from exact
gain. The dialog permits deliberate reconfirmation/new entry or removal.
Additions, uncertain allocation replacement, acquisition CSV imports and
legacy DVM imports require review; current-price-only imports and ordinary
quote refresh preserve a matching record. A same-basis non-mutating manual
edit does not clear the record. A changed position cannot resurrect the old
amount by editing back to the same numbers.

Local encrypted holdings and their automatic snapshot carry one optional
object. DVM stock exports carry an additive object with the amount and
position fingerprint; a legacy backup missing that field reads without
inventing any basis. New DVM restores compare against the imported position;
ambiguous duplicate records are not combined into an exact cost. CSV broker
export/import retains its existing contract and does not carry this
Diview-specific yen basis; use DVM or the device snapshot for portability.
No original transaction ledger exists and none is reconstructed. The
remaining monetary totals are USD acquisition cost and explicitly entered
yen amount, not an automatic historical exchange-rate source.

A DVM whose explicit yen value disagrees with an existing entry is refused before changing the portfolio. The user can review/remove the existing entry and intentionally retry. A legacy file still preserves the historical amount for review, never treats missing fields as zero.
