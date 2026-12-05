--liquibase formatted sql

--changeset creatorhub:013-stripe-checkout
CREATE TABLE stripe_products (
    id uuid PRIMARY KEY,
    tier_id uuid NOT NULL REFERENCES membership_tiers(id) ON DELETE RESTRICT,
    platform_account_id varchar(64) NOT NULL,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    stripe_product_id varchar(128),
    creation_name varchar(80) NOT NULL,
    created_at timestamptz NOT NULL,
    UNIQUE (platform_account_id, environment, tier_id),
    UNIQUE (platform_account_id, environment, stripe_product_id),
    UNIQUE (id, platform_account_id, environment, tier_id),
    CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    CHECK (stripe_product_id IS NULL OR stripe_product_id ~ '^prod_[A-Za-z0-9]+$')
);

CREATE TABLE stripe_prices (
    id uuid PRIMARY KEY,
    tier_id uuid NOT NULL,
    tier_price_id uuid NOT NULL,
    stripe_product_mapping_id uuid NOT NULL,
    platform_account_id varchar(64) NOT NULL,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    stripe_price_id varchar(128),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency varchar(3) NOT NULL CHECK (currency IN ('PLN', 'EUR', 'GBP', 'USD')),
    billing_interval varchar(7) NOT NULL CHECK (billing_interval IN ('MONTHLY', 'YEARLY')),
    created_at timestamptz NOT NULL,
    FOREIGN KEY (tier_price_id, tier_id) REFERENCES tier_prices(id, tier_id) ON DELETE RESTRICT,
    FOREIGN KEY (stripe_product_mapping_id, platform_account_id, environment, tier_id)
        REFERENCES stripe_products(id, platform_account_id, environment, tier_id) ON DELETE RESTRICT,
    UNIQUE (platform_account_id, environment, tier_price_id),
    UNIQUE (platform_account_id, environment, stripe_price_id),
    UNIQUE (platform_account_id, environment, tier_price_id, stripe_price_id),
    CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    CHECK (stripe_price_id IS NULL OR stripe_price_id ~ '^price_[A-Za-z0-9]+$')
);

CREATE TABLE stripe_customers (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    platform_account_id varchar(64) NOT NULL,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    stripe_customer_id varchar(128),
    created_at timestamptz NOT NULL,
    UNIQUE (platform_account_id, environment, user_id),
    UNIQUE (platform_account_id, environment, stripe_customer_id),
    UNIQUE (platform_account_id, environment, user_id, stripe_customer_id),
    CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    CHECK (stripe_customer_id IS NULL OR stripe_customer_id ~ '^cus_[A-Za-z0-9]+$')
);

CREATE TABLE checkout_sessions (
    id uuid PRIMARY KEY,
    subscriber_user_id uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    creator_id uuid NOT NULL REFERENCES creator_profiles(id) ON DELETE RESTRICT,
    tier_id uuid NOT NULL,
    tier_price_id uuid NOT NULL,
    platform_account_id varchar(64) NOT NULL,
    environment varchar(16) NOT NULL CHECK (environment = 'sandbox'),
    stripe_customer_id varchar(128),
    stripe_price_id varchar(128),
    destination_account_id varchar(64) NOT NULL,
    stripe_session_id varchar(128),
    creator_slug varchar(50) NOT NULL,
    creator_name varchar(80) NOT NULL,
    tier_name varchar(80) NOT NULL,
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency varchar(3) NOT NULL CHECK (currency IN ('PLN', 'EUR', 'GBP', 'USD')),
    billing_interval varchar(7) NOT NULL CHECK (billing_interval IN ('MONTHLY', 'YEARLY')),
    fee_percent numeric(5,2) NOT NULL CHECK (fee_percent BETWEEN 0 AND 100),
    status varchar(32) NOT NULL CHECK (status IN ('CREATING', 'OPEN', 'PROCESSING', 'PAYMENT_CONFIRMED', 'EXPIRED', 'FAILED', 'REQUIRES_RECONCILIATION')),
    success_url text NOT NULL,
    cancel_url text NOT NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    expires_at timestamptz,
    paid_at timestamptz,
    last_refresh_at timestamptz,
    provider_create_started_at timestamptz,
    subscription_status varchar(32),
    FOREIGN KEY (tier_id, creator_id) REFERENCES membership_tiers(id, creator_id) ON DELETE RESTRICT,
    FOREIGN KEY (tier_price_id, tier_id) REFERENCES tier_prices(id, tier_id) ON DELETE RESTRICT,
    FOREIGN KEY (platform_account_id, environment, subscriber_user_id, stripe_customer_id)
        REFERENCES stripe_customers(platform_account_id, environment, user_id, stripe_customer_id) ON DELETE RESTRICT,
    FOREIGN KEY (platform_account_id, environment, tier_price_id, stripe_price_id)
        REFERENCES stripe_prices(platform_account_id, environment, tier_price_id, stripe_price_id) ON DELETE RESTRICT,
    UNIQUE (platform_account_id, environment, stripe_session_id),
    CHECK (platform_account_id ~ '^acct_[A-Za-z0-9]+$'),
    CHECK (destination_account_id ~ '^acct_[A-Za-z0-9]+$' AND destination_account_id <> platform_account_id),
    CHECK (stripe_session_id IS NULL OR stripe_session_id ~ '^cs_test_[A-Za-z0-9_]+$'),
    CHECK (stripe_session_id IS NULL OR provider_create_started_at IS NOT NULL),
    CHECK (provider_create_started_at IS NULL OR (stripe_customer_id IS NOT NULL AND stripe_price_id IS NOT NULL AND expires_at IS NOT NULL)),
    CHECK (status <> 'PAYMENT_CONFIRMED' OR (paid_at IS NOT NULL AND stripe_session_id IS NOT NULL AND subscription_status IS NOT NULL))
);

CREATE UNIQUE INDEX ux_checkout_active_subscriber_creator ON checkout_sessions
    (platform_account_id, environment, subscriber_user_id, creator_id)
    WHERE status NOT IN ('EXPIRED', 'FAILED');

CREATE INDEX ix_checkout_provider_customer ON checkout_sessions (platform_account_id, stripe_customer_id)
    WHERE stripe_customer_id IS NOT NULL;
