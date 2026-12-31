# R2 budget preflight (proposal; not wired into production)

## Policy and scope

Diview's objective is at most **300,000 Class A operations/month**. The
shared account's reported free allowance (verify against dashboard each
billing period) is 1,000,000 Class A / 10,000,000 Class B operations.
The tool uses explicit allowance inputs, not inferred billing rules.
At 70% of either allowance, defer optional work. Protective thresholds
are 85% A / 80% B (850k A / 8M B at the reported allowances).
These are operational margins, NOT a Cloudflare hard spending cap.

- Required: latest trading-day closing prices and normal necessary recovery,
  IRBANK scheduled dividends and verified listing master; essential
  data integrity/identity corrections. Keep existing cadence, quality,
  market session and publication guards. Report projected goal excess;
  protective threshold/stale telemetry requests human review.
- Optional: forced all-security refreshes, initial advice regeneration,
  full legacy migrations, historical backfills, rerunning successful
  securities, benchmarks against production, experimental maintenance.
  Defer before the job gets production credentials when forecast exceeds
  the target or threshold or usable telemetry/estimate is unavailable.
  Do not identify operations as optional merely because they cost money.
- Worker public reads should cause zero Class A calls; verify separately
  via metrics and code paths. Do not use R2 as a budget-counter store,
  not even one increment per request.

No auto plan upgrade, R2 deletion, manual retry storms or deployment
is part of this proposal. No required workflow is automatically disabled.
If an operator explicitly authorizes pausing publications in an emergency,
leave prior committed R2 manifests and app cache intact; show actual data
date/staleness rather than falsely labeling it as current. Do not publish
partial catalogs or erase holdings. Re-evaluate using a fresh verified
snapshot and latest completed session; resume regular recovery once
remaining allocations fit the thresholds, not by blindly rerunning every
missed historical job. Required correctness constraints take precedence.

## Inputs and example invocation

Input counts must be verified upper estimates including retries, not guesses
or missing fields set to zero. Use the actual Cloudflare billing period
(including timezone); do not assume JST midnight or that the invoice cycle
has reset. Snapshot observation time is UTC-converted and must be no older
than six hours, and inside the current period. Each count is a non-negative
integer. No account secret, API token, bucket credential or per-user data.
These illustrative numbers are synthetic, not billing evidence.

snapshot.json:

    {
      "billing_period_start": "2027-01-01T00:00:00Z",
      "billing_period_end": "2027-02-01T00:00:00Z",
      "observed_at": "2027-01-15T12:00:00Z",
      "account_usage": {"class_a": 200000, "class_b": 2000000},
      "diview_usage": {"class_a": 180000, "class_b": 1800000},
      "account_allowance": {"class_a": 1000000, "class_b": 10000000}
    }

plan.json (illustrative only):

    {
      "job_kind": "optional",
      "job_upper_bound": {"class_a": 10000, "class_b": 50000},
      "pending_diview": {"class_a": 2000, "class_b": 3000},
      "pending_other": {"class_a": 5000, "class_b": 7000},
      "remaining_required_diview": {"class_a": 60000, "class_b": 200000},
      "remaining_other_reserve": {"class_a": 30000, "class_b": 500000}
    }

```sh
python scripts/r2_budget_preflight.py --snapshot snapshot.json --plan plan.json
python scripts/r2_budget_preflight.py --snapshot snapshot.json --plan plan.json --enforce-optional
```

Use `--enforce-optional` only on explicitly optional publishing steps.
It returns exit 3 for defer, 2 for rejected input. Advisory returns 0
with the decision JSON for valid input, even when required work needs review.
The sample is stale unless its observation timestamp and period are current.

## Proposed GitHub Actions integration, separate approval required

1. Use the existing yfinance structured metrics artifact (90 days) and
   operation counts by type. Count every PUT, COPY, POST/complete multipart,
   LIST and other account-billed Class A attempts; GET/HEAD and other billed
   Class B attempts separately, including failures/retries conservatively.
   Classify based on the current official Cloudflare metering rules.
   Extend coverage to IRBANK, rights-date jobs and Worker separately.
   Existing artifacts can miss truncated/cancelled executions, hidden SDK
   retries, and other account workloads; never treat them as billing totals.
2. Derive upper estimates *per run mode*: max recent comparable successful
   + interrupted job actual attempts, multiplicative retry allowance and
   documented worst-case partition count. Track all not-yet-metered
   pending attempts, the remaining essential typical/worst expected runs
   in the billing period, and a reserve for other workloads using the
   account. Unknown means no automated optional launch, not zero.
3. Use verified account/bucket observations, e.g. owner-confirmed Cloudflare
   dashboard export, then optionally an approved billing/analytics
   read-only integration. A local JSON artifact or trusted CI mechanism
   can hold the observation timestamp and estimate, not credentials.
   The planning tool never queries R2. A monitor on read-only billing
   evidence can run daily; escalate one actionable new threshold crossing
   or material recovery, not routine repeated warnings.
4. Before optional credentials are passed, evaluate snapshot+mode
   estimates and gate on allow_optional. Do not wire this script's
   exit status into required sync; preserve existing error/recovery logic.
   Plan to serialize all optional publishing workflows and coordinate
   with required writers; current separate yfinance/IRBANK concurrency
   groups do NOT form a shared reservation lock. Before enabling automatic
   optional gating, test missing/partial telemetry, month turnover,
   stale usage, API quotas, retries, concurrency, manual cancellation
   and failure of the telemetry source.
5. A genuinely atomic per-account reservation would require a separate
   trustworthy coordination service or serialized writer + cross-account
   policy. Do not introduce R2 per-operation counter writes or a new
   chargeable database simply to implement the budget. Avoid a tight
   polling cadence. At protective threshold, manual response and
   continued stale-data-safe behavior until release is authorized.

The current account is shared. Other workloads, metering delay, historical
data volume, existing inflight operations and unobservable SDK attempts
prevent any tooling here from guaranteeing zero charges. A budget
threshold neither prevents current bills nor retroactively resets usage.
