# ADR 0016. Paid content entitlements from verified service periods

Billing exposes a batch query for qualifying tier IDs by creator at a requested instant. The post module applies that evidence to its existing audience decision. Post details, timelines, feeds, media grant issuance and every new media byte request use the same decision. The request path reads PostgreSQL and makes no Stripe calls.

| Condition | Paid access |
| --- | --- |
| Active or past due, with compatible current verified coverage | Allow the matching creator and original purchased tier. Past due adds no grace period. |
| Scheduled cancellation | Keep access inside existing verified coverage and strictly before the effective cancellation boundary. |
| Terminated, unpaid, incomplete, incomplete expired, trialing, paused, inconsistent or unknown | Deny. |
| Financial proof missing, stale, conflicted, fully refunded, reversed or disputed | Deny the affected interval. Partial refunds preserve coverage when the remaining charge and transfer are valid. |
| Test Clock evidence in the ordinary runtime | Deny. Keep simulated service times separate from production wall-clock authorization. |

A qualifying interval is half-open: `period_start <= at < period_end`. A later Stripe billing date, current subscription status, or a displayed paid-through summary cannot fill gaps. A recovered invoice can restore access once its verified period covers the requested instant. Disputes can restore access only after a fresh authoritative check finds a resolved, eligible payment.

The lifecycle snapshot and exact invoice financial validity must both be less than one hour old. A transient subscription observation failure can reuse a previously verified snapshot within that bound. Expiration, effective cancellation and known financial invalidation still apply. The Stripe scheduler rechecks outstanding evidence, and related signed adjustment events can deny the affected interval while their authoritative reconciliation is pending. This design trades a bounded delay during an outage for simpler checks in content requests.

A historical price or an archived tier keeps its original tier ID. Selected-tier audiences compare those IDs exactly. Only published qualifying tier names are public guidance, and higher prices confer no tier inheritance. Public posts, followed audiences, published creator eligibility and private owner previews retain their existing policies. Staff roles provide no paid-access bypass.

Post and media responses are viewer-specific and use private no-store semantics. A media cookie proves that an exact path and viewer session received a grant. New grants and new Range, HEAD and document requests also require a current post decision. Already delivered or in-flight bytes remain available to their recipient.
