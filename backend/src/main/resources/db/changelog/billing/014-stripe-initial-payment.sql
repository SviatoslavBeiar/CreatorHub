--liquibase formatted sql

--changeset creatorhub:014-stripe-initial-payment
CREATE TABLE stripe_subscriptions (
    id uuid PRIMARY KEY,
    checkout_id uuid NOT NULL UNIQUE REFERENCES checkout_sessions (id) ON DELETE RESTRICT,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    platform_account_id varchar(64) NOT NULL CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    stripe_subscription_id varchar(128) NOT NULL CHECK (stripe_subscription_id ~ '^sub_[A-Za-z0-9_]+$'),
    provider_status varchar(32) NOT NULL CHECK (provider_status IN ('active', 'incomplete', 'incomplete_expired', 'trialing', 'past_due', 'unpaid', 'canceled', 'paused')),
    initial_payment_status varchar(16) NOT NULL CHECK (initial_payment_status IN ('PENDING', 'CONFIRMED', 'FAILED')),
    created_at timestamptz NOT NULL,
    last_synced_at timestamptz NOT NULL,
    UNIQUE (environment, platform_account_id, stripe_subscription_id)
);

CREATE TABLE stripe_initial_payments (
    id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL UNIQUE REFERENCES stripe_subscriptions (id) ON DELETE RESTRICT,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    platform_account_id varchar(64) NOT NULL CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    stripe_invoice_id varchar(128) NOT NULL CHECK (stripe_invoice_id ~ '^in_[A-Za-z0-9_]+$'),
    stripe_invoice_payment_id varchar(128) NOT NULL CHECK (stripe_invoice_payment_id ~ '^inpay_[A-Za-z0-9_]+$'),
    stripe_payment_intent_id varchar(128) NOT NULL CHECK (stripe_payment_intent_id ~ '^pi_[A-Za-z0-9_]+$'),
    stripe_charge_id varchar(128) NOT NULL CHECK (stripe_charge_id ~ '^ch_[A-Za-z0-9_]+$'),
    stripe_transfer_id varchar(128) CHECK (stripe_transfer_id ~ '^tr_[A-Za-z0-9_]+$'),
    stripe_application_fee_id varchar(128) CHECK (stripe_application_fee_id ~ '^fee_[A-Za-z0-9_]+$'),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency varchar(3) NOT NULL CHECK (currency IN ('PLN', 'EUR', 'USD', 'GBP')),
    application_fee_minor bigint CHECK (application_fee_minor BETWEEN 0 AND amount_minor),
    paid_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    UNIQUE (environment, platform_account_id, stripe_invoice_id),
    UNIQUE (environment, platform_account_id, stripe_invoice_payment_id),
    UNIQUE (environment, platform_account_id, stripe_payment_intent_id),
    UNIQUE (environment, platform_account_id, stripe_charge_id)
);

CREATE TABLE stripe_platform_webhook_events (
    id uuid PRIMARY KEY,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    platform_account_id varchar(64) NOT NULL CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    stripe_event_id varchar(128) NOT NULL CHECK (stripe_event_id ~ '^evt_[A-Za-z0-9_]+$'),
    event_type varchar(64) NOT NULL,
    stripe_object_id varchar(128) NOT NULL CHECK (stripe_object_id ~ '^(cs_test|in|sub)_[A-Za-z0-9_]+$'),
    checkout_hint uuid,
    subscription_hint varchar(128) CHECK (subscription_hint ~ '^sub_[A-Za-z0-9_]+$'),
    initial_invoice boolean NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('RECEIVED', 'PROCESSED', 'FAILED', 'IGNORED', 'DEFERRED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    received_at timestamptz NOT NULL,
    last_attempt_at timestamptz,
    processed_at timestamptz,
    last_failure varchar(64),
    UNIQUE (environment, platform_account_id, stripe_event_id),
    CHECK ((status = 'RECEIVED' AND attempts = 0 AND last_attempt_at IS NULL AND processed_at IS NULL AND last_failure IS NULL)
        OR (status = 'FAILED' AND attempts > 0 AND last_attempt_at IS NOT NULL AND processed_at IS NULL AND last_failure IS NOT NULL)
        OR (status IN ('PROCESSED', 'IGNORED', 'DEFERRED') AND attempts > 0 AND last_attempt_at IS NOT NULL AND processed_at IS NOT NULL AND last_failure IS NULL))
);

CREATE INDEX ix_stripe_platform_webhook_recovery ON stripe_platform_webhook_events (platform_account_id, received_at)
    WHERE status IN ('RECEIVED', 'FAILED');
