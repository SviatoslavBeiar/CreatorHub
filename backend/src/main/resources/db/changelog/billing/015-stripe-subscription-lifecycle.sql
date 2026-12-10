--liquibase formatted sql

--changeset creatorhub:015-stripe-subscription-lifecycle
ALTER TABLE stripe_subscriptions
    ADD COLUMN stripe_subscription_item_id varchar(128) CHECK (stripe_subscription_item_id ~ '^si_[A-Za-z0-9_]+$'),
    ADD COLUMN billing_period_start timestamptz,
    ADD COLUMN billing_period_end timestamptz,
    ADD COLUMN cancel_at_period_end boolean NOT NULL DEFAULT false,
    ADD COLUMN provider_managed_schedule boolean NOT NULL DEFAULT false,
    ADD COLUMN cancel_at timestamptz,
    ADD COLUMN canceled_at timestamptz,
    ADD COLUMN started_at timestamptz,
    ADD COLUMN ended_at timestamptz,
    ADD COLUMN latest_invoice_id varchar(128) CHECK (latest_invoice_id ~ '^in_[A-Za-z0-9_]+$'),
    ADD COLUMN reconciliation_status varchar(24) NOT NULL DEFAULT 'PENDING'
        CHECK (reconciliation_status IN ('PENDING','SYNCED','MISMATCH','UNAVAILABLE')),
    ADD COLUMN lifecycle_synced_at timestamptz,
    ADD COLUMN lifecycle_attempted_at timestamptz,
    ADD COLUMN lifecycle_attempt_id uuid,
    ADD CONSTRAINT ck_stripe_billing_period
        CHECK ((billing_period_start IS NULL AND billing_period_end IS NULL)
            OR (billing_period_start IS NOT NULL AND billing_period_end IS NOT NULL AND billing_period_start < billing_period_end)),
    ADD CONSTRAINT uq_stripe_subscription_scope UNIQUE (id, environment, platform_account_id);

CREATE INDEX ix_stripe_lifecycle_sync ON stripe_subscriptions (platform_account_id, lifecycle_attempted_at NULLS FIRST, id);

ALTER TABLE checkout_sessions ADD COLUMN purchase_released_at timestamptz
    CHECK (purchase_released_at IS NULL OR (status = 'PAYMENT_CONFIRMED' AND purchase_released_at >= created_at));
DROP INDEX ux_checkout_active_subscriber_creator;
CREATE UNIQUE INDEX ux_checkout_active_subscriber_creator ON checkout_sessions
    (platform_account_id, environment, subscriber_user_id, creator_id)
    WHERE status NOT IN ('EXPIRED', 'FAILED') AND purchase_released_at IS NULL;

CREATE TABLE stripe_subscription_operations (
    id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL REFERENCES stripe_subscriptions(id) ON DELETE RESTRICT,
    desired_cancel boolean NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING','APPLIED','REJECTED')),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    lease_until timestamptz,
    claim_token uuid,
    CHECK ((lease_until IS NULL) = (claim_token IS NULL)),
    CHECK (status = 'PENDING' OR claim_token IS NULL)
);

CREATE UNIQUE INDEX ux_stripe_subscription_pending_operation ON stripe_subscription_operations(subscription_id)
    WHERE status = 'PENDING';
CREATE INDEX ix_stripe_subscription_operation_recovery ON stripe_subscription_operations(lease_until NULLS FIRST, updated_at)
    WHERE status = 'PENDING';

ALTER TABLE stripe_platform_webhook_events
    ADD COLUMN claim_id uuid,
    ADD COLUMN claim_until timestamptz,
    ADD CONSTRAINT ck_stripe_platform_webhook_claim CHECK ((claim_id IS NULL) = (claim_until IS NULL));

CREATE TABLE stripe_invoices (
    id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    platform_account_id varchar(64) NOT NULL,
    stripe_invoice_id varchar(128) NOT NULL CHECK (stripe_invoice_id ~ '^in_[A-Za-z0-9_]+$'),
    status varchar(24) NOT NULL CHECK (status IN ('draft','open','paid','uncollectible','void','unknown')),
    payment_state varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (payment_state IN ('PENDING','FAILED','PAID','UNVERIFIED')),
    billing_reason varchar(48),
    currency varchar(3) NOT NULL CHECK (currency IN ('PLN','EUR','USD','GBP')),
    amount_due_minor bigint NOT NULL CHECK (amount_due_minor >= 0),
    amount_paid_minor bigint NOT NULL CHECK (amount_paid_minor >= 0),
    amount_remaining_minor bigint NOT NULL CHECK (amount_remaining_minor >= 0),
    period_start timestamptz,
    period_end timestamptz,
    created_at timestamptz,
    paid_at timestamptz,
    next_payment_attempt timestamptz,
    last_synced_at timestamptz NOT NULL,
    FOREIGN KEY (subscription_id, environment, platform_account_id)
        REFERENCES stripe_subscriptions(id, environment, platform_account_id) ON DELETE RESTRICT,
    UNIQUE (environment, platform_account_id, stripe_invoice_id),
    UNIQUE (id, subscription_id),
    UNIQUE (id, environment, platform_account_id),
    CHECK ((period_start IS NULL AND period_end IS NULL)
        OR (period_start IS NOT NULL AND period_end IS NOT NULL AND period_start < period_end))
);

CREATE INDEX ix_stripe_invoice_subscription ON stripe_invoices(subscription_id, created_at DESC NULLS LAST, id);

INSERT INTO stripe_invoices (id, subscription_id, environment, platform_account_id, stripe_invoice_id,
    status, payment_state, billing_reason, currency, amount_due_minor, amount_paid_minor, amount_remaining_minor,
    paid_at, last_synced_at)
SELECT gen_random_uuid(), subscription_id, environment, platform_account_id, stripe_invoice_id,
    'paid', 'PAID', 'subscription_create', currency, amount_minor, amount_minor, 0, paid_at, created_at
FROM stripe_initial_payments;

CREATE TABLE stripe_recurring_payments (
    id uuid PRIMARY KEY,
    invoice_id uuid NOT NULL,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    platform_account_id varchar(64) NOT NULL,
    stripe_invoice_payment_id varchar(128) NOT NULL CHECK (stripe_invoice_payment_id ~ '^inpay_[A-Za-z0-9_]+$'),
    stripe_payment_intent_id varchar(128) NOT NULL CHECK (stripe_payment_intent_id ~ '^pi_[A-Za-z0-9_]+$'),
    stripe_charge_id varchar(128) NOT NULL CHECK (stripe_charge_id ~ '^ch_[A-Za-z0-9_]+$'),
    stripe_transfer_id varchar(128) CHECK (stripe_transfer_id ~ '^tr_[A-Za-z0-9_]+$'),
    stripe_application_fee_id varchar(128) CHECK (stripe_application_fee_id ~ '^fee_[A-Za-z0-9_]+$'),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency varchar(3) NOT NULL CHECK (currency IN ('PLN','EUR','USD','GBP')),
    application_fee_minor bigint CHECK (application_fee_minor BETWEEN 0 AND amount_minor),
    paid_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    FOREIGN KEY (invoice_id, environment, platform_account_id)
        REFERENCES stripe_invoices(id, environment, platform_account_id) ON DELETE RESTRICT,
    UNIQUE (environment, platform_account_id, stripe_invoice_payment_id),
    UNIQUE (environment, platform_account_id, stripe_payment_intent_id),
    UNIQUE (environment, platform_account_id, stripe_charge_id)
);

CREATE INDEX ix_stripe_recurring_payments_invoice ON stripe_recurring_payments(invoice_id, paid_at DESC);

CREATE TABLE stripe_paid_periods (
    invoice_id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL,
    period_start timestamptz NOT NULL,
    period_end timestamptz NOT NULL,
    verified_at timestamptz NOT NULL,
    FOREIGN KEY (invoice_id, subscription_id) REFERENCES stripe_invoices(id, subscription_id) ON DELETE RESTRICT,
    CHECK (period_start < period_end)
);

CREATE INDEX ix_stripe_paid_coverage ON stripe_paid_periods(subscription_id, period_start, period_end);
