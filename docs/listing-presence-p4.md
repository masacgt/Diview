# Listing presence and quote status (P4)

An immutable committed catalog now has an additive `listing_metadata_version: 1` and `listing_master`. The master contains active and previously observed absent securities independently of quote success. Source observation time is the weekly universe timestamp, not the current trading session. "Inactive" means absent from the validated source list; it is not legal confirmation of delisting. Yahoo failure alone never changes listing status. The original quote items and 95%/90% coverage checks are unchanged.

Security search uses active master records and their current available names once this capability exists, without reviving old v1-only codes. Detail retains old held-code lookup when the source master says inactive or a legacy record is otherwise unknown, but supplies no current price. A source-active issue with no quote remains searchable. Older catalog generations retain prior fallback behavior, labelled unknown rather than inferred active.

Android reads and caches additive listing status, source date and EDINET metadata; it avoids stale bulk-catalog price fallback after explicit quote unavailability, invalidates cached search identities on observed catalog generation changes or confirmed source absence, and displays listing/quote status and price date in stock detail. It does not delete holdings, watchlists, trades or saved price records. A previous saved amount is not a fresh quote. P6 must still guard code-reuse identity conflicts across all financial history endpoints before production release.

Offline tests: Python collector suites 202 passed; Worker tests 144 passed. No provider request, R2 write or deployment was made.
