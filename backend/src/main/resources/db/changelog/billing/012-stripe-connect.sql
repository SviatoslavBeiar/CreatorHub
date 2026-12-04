--liquibase formatted sql

--changeset creatorhub:012-stripe-connect
CREATE TABLE creator_stripe_accounts (
    id uuid PRIMARY KEY,
    creator_id uuid NOT NULL,
    environment varchar(16) NOT NULL,
    platform_account_id varchar(64) NOT NULL,
    stripe_account_id varchar(64),
    country varchar(2) NOT NULL,
    status varchar(32) NOT NULL,
    card_payments_active boolean NOT NULL DEFAULT false,
    transfers_active boolean NOT NULL DEFAULT false,
    charges_enabled boolean NOT NULL DEFAULT false,
    payouts_enabled boolean NOT NULL DEFAULT false,
    details_submitted boolean NOT NULL DEFAULT false,
    provider_restricted boolean NOT NULL DEFAULT false,
    currently_due integer NOT NULL DEFAULT 0,
    past_due integer NOT NULL DEFAULT 0,
    pending_verification integer NOT NULL DEFAULT 0,
    last_sync_attempt_at timestamptz,
    last_synced_at timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    CONSTRAINT fk_stripe_accounts_creator FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE RESTRICT,
    CONSTRAINT uq_stripe_accounts_creator UNIQUE (creator_id, environment, platform_account_id),
    CONSTRAINT uq_stripe_accounts_provider UNIQUE (environment, platform_account_id, stripe_account_id),
    CONSTRAINT ck_stripe_accounts_environment CHECK (environment = 'sandbox'),
    CONSTRAINT ck_stripe_accounts_platform CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    CONSTRAINT ck_stripe_accounts_provider CHECK (
        stripe_account_id IS NULL OR (stripe_account_id ~ '^acct_[A-Za-z0-9]+$' AND stripe_account_id <> platform_account_id)
    ),
    CONSTRAINT ck_stripe_accounts_country CHECK (country ~ '^[A-Z]{2}$'),
    CONSTRAINT ck_stripe_accounts_lifecycle CHECK (
        (status = 'CREATING' AND stripe_account_id IS NULL AND last_synced_at IS NULL)
        OR (status IN ('ONBOARDING_REQUIRED', 'VERIFICATION_PENDING', 'READY', 'RESTRICTED', 'DISCONNECTED', 'SYNC_ERROR')
            AND stripe_account_id IS NOT NULL)
    ),
    CONSTRAINT ck_stripe_accounts_requirements CHECK (currently_due >= 0 AND past_due >= 0 AND pending_verification >= 0),
    CONSTRAINT ck_stripe_accounts_dates CHECK (updated_at >= created_at AND version >= 0)
);

CREATE TABLE stripe_webhook_events (
    id uuid PRIMARY KEY,
    environment varchar(16) NOT NULL,
    platform_account_id varchar(64) NOT NULL,
    stripe_event_id varchar(128) NOT NULL,
    event_type varchar(64) NOT NULL,
    stripe_account_id varchar(64) NOT NULL,
    status varchar(16) NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    received_at timestamptz NOT NULL,
    last_attempt_at timestamptz,
    processed_at timestamptz,
    last_failure varchar(32),
    CONSTRAINT uq_stripe_webhook_event UNIQUE (environment, platform_account_id, stripe_event_id),
    CONSTRAINT ck_stripe_webhook_environment CHECK (environment = 'sandbox'),
    CONSTRAINT ck_stripe_webhook_identifiers CHECK (
        platform_account_id ~ '^acct_[A-Za-z0-9]+$' AND stripe_account_id ~ '^acct_[A-Za-z0-9]+$'
        AND stripe_account_id <> platform_account_id AND stripe_event_id ~ '^evt_[A-Za-z0-9_]+$'
    ),
    CONSTRAINT ck_stripe_webhook_type CHECK (event_type IN ('account.updated', 'capability.updated', 'account.application.deauthorized')),
    CONSTRAINT ck_stripe_webhook_processing CHECK (
        (status = 'RECEIVED' AND attempts = 0 AND last_attempt_at IS NULL AND processed_at IS NULL AND last_failure IS NULL)
        OR (status IN ('PROCESSED', 'IGNORED') AND attempts > 0 AND last_attempt_at IS NOT NULL
            AND processed_at IS NOT NULL AND last_failure IS NULL)
        OR (status = 'FAILED' AND attempts > 0 AND last_attempt_at IS NOT NULL AND processed_at IS NULL
            AND last_failure IS NOT NULL AND last_failure = 'reconciliation_failed')
    )
);
