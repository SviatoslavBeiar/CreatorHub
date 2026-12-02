# Payments design for a later phase

Billing will integrate Stripe Checkout for hosted payment collection, Stripe Billing for recurring charges, and Stripe Connect for creator onboarding and payouts. Subscriptions will own membership status and entitlement decisions. Billing will publish confirmed outcomes with the internal membership UUID and the relevant amounts, currency and reference IDs.

The membership catalog stores a stable tier UUID and immutable price version UUIDs. A tier maps conceptually to a Stripe Product and each price version to a Stripe Price. A future subscription must reference the exact accepted version. Creator currency is fixed after first pricing. A future multi-currency catalog can add explicit currency-specific offers while preserving existing versions. Product and Price account ownership depends on the eventual Connect charge model. Validate processor currency and amount rules at that stage.

Publication currently shows an informational offering. Checkout requires separate monetization and billing readiness. Before billing is enabled, define how withdrawing or archiving a tier affects renewals, grandfathered versions and existing subscriber access. Today these operations preserve records and remove public availability.

## Checkout, renewals and payout reconciliation

1. Verify that the authenticated member can purchase the specified tier and that the creator's connected account is eligible. Resolve the active price, currency, creator and commission policy on the server. Record an internal checkout attempt and reuse its idempotency key on retries.
2. Create a hosted Checkout Session in subscription mode. Use the return page to display pending or confirmed state from the API. Reconcile the session, invoice and subscription using authenticated provider data before changing access.
3. Translate renewals, collection failures, cancellations and refunds into explicit subscription transitions. Define the grace period and access end time with the product team before launch.
4. Choose the Connect charge model in an ADR after deciding who owes refunds, disputes, taxes and provider fees. Evaluate direct and destination charges against the countries the platform supports. Apply the platform commission using the mechanism supported by the chosen model and snapshot the rate for reconciliation. Keep charge, transfer and payout records distinct so that the platform can trace amounts to connected accounts and bank payouts. [Connect subscriptions](https://docs.stripe.com/connect/subscriptions) · [Connect payouts](https://docs.stripe.com/connect/manage-connected-account-payouts)

## Webhook controls

- Receive events over HTTPS and verify `Stripe-Signature` against the raw request body with the endpoint's signing secret and a timestamp tolerance. Accept only expected account contexts, environments and event types. Bound payload sizes.
- Before acknowledging a verified event, insert it into a durable inbox with a unique key for provider, account, mode and event ID. Acknowledge duplicates once delivery is recorded. Process records with retries and ensure repeated processing cannot repeat an entitlement or accounting effect.
- Handle out-of-order events by reconciling current Stripe state when ordering affects the decision. Use transaction boundaries and unique business keys for effects such as a renewal or commission. Store stable idempotency keys for outbound mutations and reuse them for the same action.
- Track delivery lag, failed processing and discrepancies between platform records and Stripe. Support audited replay and periodic reconciliation. Limit stored provider payloads and their retention to what operations needs. [Webhook delivery and verification](https://docs.stripe.com/webhooks) · [Idempotent requests](https://docs.stripe.com/api/idempotent_requests)
