\set ON_ERROR_STOP on
BEGIN;

DO $$
BEGIN
    IF current_database() <> 'creatorhub_perf' THEN
        RAISE EXCEPTION 'Performance fixtures require the isolated creatorhub_perf database';
    END IF;
    IF EXISTS (SELECT 1 FROM checkout_sessions)
        OR NOT EXISTS (SELECT 1 FROM creator_profiles WHERE slug = 'perf-creator-0001') THEN
        RAISE EXCEPTION 'Load the isolated social fixture first and use an empty billing dataset';
    END IF;
END
$$;

-- Insert deterministic database evidence. The application must keep Stripe, Checkout,
-- and reconciliation disabled. Only analytics' historical platform filter needs the ID.
CREATE TEMP TABLE perf_purchases ON COMMIT DROP AS
SELECT n, md5('perf-checkout-' || n)::uuid AS checkout_id, md5('perf-subscription-' || n)::uuid AS subscription_id,
    u.id AS user_id, c.id AS creator_id, c.slug AS creator_slug, c.display_name AS creator_name,
    t.id AS tier_id, t.name AS tier_name, p.id AS price_id, p.amount_minor, p.currency,
    CASE WHEN n % 4 = 0 THEN now() - interval '1 day' ELSE now() - interval '44 days' END AS initial_paid_at
FROM generate_series(1, 800) AS n
JOIN users u ON u.id = md5('perf-user-' || (600 + n))::uuid
JOIN creator_profiles c ON c.slug = CASE WHEN n <= 680 THEN 'perf-creator-0001' ELSE 'perf-creator-0002' END
JOIN membership_tiers t ON t.creator_id = c.id AND t.sort_order = n % 3
JOIN tier_prices p ON p.tier_id = t.id AND p.billing_interval = 'MONTHLY';

INSERT INTO stripe_products (id, tier_id, platform_account_id, environment, stripe_product_id, creation_name, created_at)
SELECT DISTINCT md5('perf-stripe-product-' || tier_id)::uuid, tier_id, 'acct_PerfSynthetic', 'sandbox',
    'prod_Perf' || replace(tier_id::text, '-', ''), tier_name, now() - interval '75 days'
FROM perf_purchases;

INSERT INTO stripe_prices (id, tier_id, tier_price_id, stripe_product_mapping_id, platform_account_id, environment,
    stripe_price_id, amount_minor, currency, billing_interval, created_at)
SELECT DISTINCT md5('perf-stripe-price-' || price_id)::uuid, tier_id, price_id, md5('perf-stripe-product-' || tier_id)::uuid,
    'acct_PerfSynthetic', 'sandbox', 'price_Perf' || replace(price_id::text, '-', ''), amount_minor, currency,
    'MONTHLY', now() - interval '75 days'
FROM perf_purchases;

INSERT INTO stripe_customers (id, user_id, platform_account_id, environment, stripe_customer_id, created_at)
SELECT md5('perf-stripe-customer-' || n)::uuid, user_id, 'acct_PerfSynthetic', 'sandbox', 'cus_Perf' || n,
    initial_paid_at - interval '5 minutes'
FROM perf_purchases;

INSERT INTO checkout_sessions (id, subscriber_user_id, creator_id, tier_id, tier_price_id, platform_account_id,
    environment, stripe_customer_id, stripe_price_id, destination_account_id, stripe_session_id, creator_slug,
    creator_name, tier_name, amount_minor, currency, billing_interval, fee_percent, status, success_url, cancel_url,
    created_at, updated_at, expires_at, paid_at, provider_create_started_at, subscription_status)
SELECT checkout_id, user_id, creator_id, tier_id, price_id, 'acct_PerfSynthetic', 'sandbox', 'cus_Perf' || n,
    'price_Perf' || replace(price_id::text, '-', ''), 'acct_PerfDestination' || right(creator_slug, 4), 'cs_test_Perf' || n,
    creator_slug, creator_name, tier_name, amount_minor, currency, 'MONTHLY', 10, 'PAYMENT_CONFIRMED',
    'http://127.0.0.1:3500/checkout/return', 'http://127.0.0.1:3500/checkout/cancel',
    initial_paid_at - interval '5 minutes', initial_paid_at, initial_paid_at + interval '30 minutes', initial_paid_at,
    initial_paid_at - interval '4 minutes', 'active'
FROM perf_purchases;

INSERT INTO stripe_subscriptions (id, checkout_id, environment, platform_account_id, stripe_subscription_id,
    provider_status, initial_payment_status, created_at, last_synced_at, stripe_subscription_item_id,
    billing_period_start, billing_period_end, started_at, latest_invoice_id, reconciliation_status, lifecycle_synced_at)
SELECT subscription_id, checkout_id, 'sandbox', 'acct_PerfSynthetic', 'sub_Perf' || n, 'active', 'CONFIRMED',
    initial_paid_at, now(), 'si_Perf' || n, initial_paid_at + CASE WHEN n % 4 = 0 THEN interval '0 days' ELSE interval '30 days' END,
    initial_paid_at + CASE WHEN n % 4 = 0 THEN interval '30 days' ELSE interval '60 days' END,
    initial_paid_at, 'in_Perf' || CASE WHEN n % 4 = 0 THEN 'Initial' ELSE 'Recurring' END || n, 'SYNCED', now()
FROM perf_purchases;

CREATE TEMP TABLE perf_receipts ON COMMIT DROP AS
SELECT p.*, cycle.n = 0 AS initial,
    md5('perf-invoice-' || p.n || '-' || cycle.n)::uuid AS invoice_id,
    'Perf' || CASE WHEN cycle.n = 0 THEN 'Initial' ELSE 'Recurring' END || p.n AS provider_suffix,
    initial_paid_at + interval '30 days' * cycle.n AS paid_at
FROM perf_purchases p CROSS JOIN LATERAL generate_series(0, CASE WHEN p.n % 4 = 0 THEN 0 ELSE 1 END) AS cycle(n);

INSERT INTO stripe_invoices (id, subscription_id, environment, platform_account_id, stripe_invoice_id, status,
    payment_state, billing_reason, currency, amount_due_minor, amount_paid_minor, amount_remaining_minor,
    period_start, period_end, created_at, paid_at, last_synced_at, financial_validity, financial_verified_at, provider_test_clock)
SELECT invoice_id, subscription_id, 'sandbox', 'acct_PerfSynthetic', 'in_' || provider_suffix, 'paid', 'PAID',
    CASE WHEN initial THEN 'subscription_create' ELSE 'subscription_cycle' END, currency, amount_minor, amount_minor, 0,
    paid_at, paid_at + interval '30 days', paid_at, paid_at, now(), 'VALID', now(), false
FROM perf_receipts;

INSERT INTO stripe_initial_payments (id, subscription_id, environment, platform_account_id, stripe_invoice_id,
    stripe_invoice_payment_id, stripe_payment_intent_id, stripe_charge_id, stripe_transfer_id, stripe_application_fee_id,
    amount_minor, currency, application_fee_minor, paid_at, created_at)
SELECT md5('perf-payment-' || provider_suffix)::uuid, subscription_id, 'sandbox', 'acct_PerfSynthetic', 'in_' || provider_suffix,
    'inpay_' || provider_suffix, 'pi_' || provider_suffix, 'ch_' || provider_suffix, 'tr_' || provider_suffix,
    'fee_' || provider_suffix, amount_minor, currency, amount_minor / 10, paid_at, paid_at
FROM perf_receipts WHERE initial;

INSERT INTO stripe_recurring_payments (id, invoice_id, environment, platform_account_id, stripe_invoice_payment_id,
    stripe_payment_intent_id, stripe_charge_id, stripe_transfer_id, stripe_application_fee_id, amount_minor, currency,
    application_fee_minor, paid_at, created_at)
SELECT md5('perf-payment-' || provider_suffix)::uuid, invoice_id, 'sandbox', 'acct_PerfSynthetic', 'inpay_' || provider_suffix,
    'pi_' || provider_suffix, 'ch_' || provider_suffix, 'tr_' || provider_suffix, 'fee_' || provider_suffix,
    amount_minor, currency, amount_minor / 10, paid_at, paid_at
FROM perf_receipts WHERE NOT initial;

INSERT INTO stripe_paid_periods (invoice_id, subscription_id, period_start, period_end, verified_at)
SELECT invoice_id, subscription_id, paid_at, paid_at + interval '30 days', now() FROM perf_receipts;

ANALYZE checkout_sessions, stripe_subscriptions, stripe_invoices, stripe_initial_payments, stripe_recurring_payments,
    stripe_paid_periods, stripe_customers, stripe_prices;

-- Independent totals of the exact fixture rows expected in a 30-day report, by creator and currency.
SELECT creator_slug, currency, count(*) AS payments, count(*) FILTER (WHERE NOT initial) AS renewals,
    count(*) FILTER (WHERE initial) AS new_members, sum(amount_minor) AS gross_minor,
    sum(amount_minor / 10) AS fees_minor, sum(amount_minor - amount_minor / 10) AS after_fees_minor
FROM perf_receipts WHERE paid_at > now() - interval '29 days' GROUP BY creator_slug, currency ORDER BY creator_slug;

COMMIT;
