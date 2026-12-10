# ADR 015. Stripe subscription lifecycle and paid service evidence

Extend the platform-owned Phase 10 subscription in the Poland Sandbox. Recurring collections remain Stripe's responsibility. The verified Stripe subscription item supplies the current billing interval and period. The original CreatorHub checkout supplies the Customer, Price, currency, destination and fee terms against which future Stripe snapshots are checked. Store Stripe period boundaries as UTC instants.

An eligible invoice and its verified payment can establish a service period ordered by a half-open interval `[start, end)`. Retain each invoice's period separately. The latest paid-through date is a presentation summary and cannot establish coverage across a gap. Keep initialized or failed invoices, and record later successful payment under the original invoice identity. Phase 10 initial payments remain the original financial records. Upgrade seeds the verified paid invoice identity and amount while awaiting Stripe for service dates and the provider creation date.

Persist conflicting-operation exclusion and a stable idempotency key before asking Stripe to schedule or remove a period-end cancellation. Observe current provider state before replay. Do not retry blindly after the idempotency window expires. A scheduled cancellation does not terminate the subscription. Release checkout exclusivity only for verified terminal state with no unresolved collectible invoice.

Use the platform snapshot webhook inbox and preserve the separate Connect inbox. Workers use bounded claims and authoritative Stripe reads. Acknowledge only processed, deliberately ignored or durably recoverable events. Temporary failures remain eligible for retry. Keep provider metadata necessary for recovery and omit full payloads.

Use a dedicated Stripe Sandbox Billing Portal configuration restricted to invoice history and payment method management. CreatorHub owns period-end cancellation and resumption. A subscriber whose local account access has been restricted can request identity-verified billing assistance. Operators schedule the cancellation for the matching platform-owned Stripe subscription while preserving its historical evidence.

Creator visibility or catalog changes affect new purchases. Existing subscriptions retain their original terms. Refunds, disputes and net settlement require separate handling. Phase 12 must evaluate authoritative coverage at the requested instant and account for reversals. Existing premium content policies remain fail-closed in Phase 11.

[Stripe subscription object](https://docs.stripe.com/api/subscriptions/object) · [Subscription webhooks](https://docs.stripe.com/billing/subscriptions/webhooks) · [Cancellation](https://docs.stripe.com/billing/subscriptions/cancel) · [Billing Portal](https://docs.stripe.com/customer-management) · [Test clocks](https://docs.stripe.com/billing/testing/test-clocks)
