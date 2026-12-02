--liquibase formatted sql

--changeset creatorhub:009-membership-tiers splitStatements:false
CREATE TABLE creator_membership_settings (
    creator_id uuid NOT NULL,
    currency varchar(3) NOT NULL,
    CONSTRAINT pk_creator_membership_settings PRIMARY KEY (creator_id),
    CONSTRAINT uq_creator_membership_settings_currency UNIQUE (creator_id, currency),
    CONSTRAINT fk_creator_membership_settings_creator FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE RESTRICT,
    CONSTRAINT ck_creator_membership_settings_currency CHECK (currency IN ('USD', 'EUR', 'PLN', 'GBP'))
);

CREATE TABLE membership_tiers (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    creator_id uuid NOT NULL,
    name varchar(80) NOT NULL,
    description varchar(300) NOT NULL DEFAULT '',
    status varchar(12) NOT NULL DEFAULT 'DRAFT',
    sort_order integer NOT NULL,
    first_published_at timestamptz,
    archived_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_membership_tiers PRIMARY KEY (id),
    CONSTRAINT uq_membership_tiers_creator UNIQUE (id, creator_id),
    CONSTRAINT fk_membership_tiers_creator FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE RESTRICT,
    CONSTRAINT ck_membership_tiers_name CHECK (btrim(name) <> ''),
    CONSTRAINT ck_membership_tiers_order CHECK (sort_order >= 0),
    CONSTRAINT ck_membership_tiers_lifecycle CHECK (
        (status = 'DRAFT' AND archived_at IS NULL)
        OR (status = 'PUBLISHED' AND first_published_at IS NOT NULL AND archived_at IS NULL AND btrim(description) <> '')
        OR (status = 'ARCHIVED' AND archived_at IS NOT NULL)
    ),
    CONSTRAINT ck_membership_tiers_dates CHECK (
        updated_at >= created_at AND first_published_at >= created_at
        AND archived_at >= created_at AND (first_published_at IS NULL OR archived_at >= first_published_at)
    )
);

CREATE UNIQUE INDEX ux_membership_tiers_active_name ON membership_tiers (creator_id, lower(name))
    WHERE status <> 'ARCHIVED';
CREATE INDEX ix_membership_tiers_owner_order ON membership_tiers (creator_id, sort_order, id);
CREATE INDEX ix_membership_tiers_public_order ON membership_tiers (creator_id, sort_order, id)
    WHERE status = 'PUBLISHED';

CREATE TABLE tier_prices (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    tier_id uuid NOT NULL,
    creator_id uuid NOT NULL,
    billing_interval varchar(7) NOT NULL,
    amount_minor bigint NOT NULL,
    currency varchar(3) NOT NULL,
    version_number integer NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    retired_at timestamptz,
    CONSTRAINT pk_tier_prices PRIMARY KEY (id),
    CONSTRAINT uq_tier_prices_tier UNIQUE (id, tier_id),
    CONSTRAINT uq_tier_prices_interval_version UNIQUE (tier_id, billing_interval, version_number),
    CONSTRAINT fk_tier_prices_tier FOREIGN KEY (tier_id, creator_id) REFERENCES membership_tiers (id, creator_id) ON DELETE RESTRICT,
    CONSTRAINT fk_tier_prices_currency FOREIGN KEY (creator_id, currency) REFERENCES creator_membership_settings (creator_id, currency) ON DELETE RESTRICT,
    CONSTRAINT ck_tier_prices_interval CHECK (billing_interval IN ('MONTHLY', 'YEARLY')),
    CONSTRAINT ck_tier_prices_amount CHECK (amount_minor BETWEEN 1 AND 1000000000),
    CONSTRAINT ck_tier_prices_version CHECK (version_number > 0),
    CONSTRAINT ck_tier_prices_dates CHECK (retired_at >= created_at)
);

CREATE UNIQUE INDEX ux_tier_prices_current_offer ON tier_prices (tier_id, billing_interval) WHERE retired_at IS NULL;

CREATE TABLE tier_benefits (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    tier_id uuid NOT NULL,
    description varchar(200) NOT NULL,
    sort_order integer NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_tier_benefits PRIMARY KEY (id),
    CONSTRAINT uq_tier_benefits_order UNIQUE (tier_id, sort_order),
    CONSTRAINT fk_tier_benefits_tier FOREIGN KEY (tier_id) REFERENCES membership_tiers (id) ON DELETE CASCADE,
    CONSTRAINT ck_tier_benefits_order CHECK (sort_order BETWEEN 0 AND 9),
    CONSTRAINT ck_tier_benefits_description CHECK (btrim(description) <> ''),
    CONSTRAINT ck_tier_benefits_dates CHECK (updated_at >= created_at)
);

CREATE FUNCTION protect_tier_price_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Tier price history cannot be deleted' USING ERRCODE = '23514';
    END IF;
    IF (NEW.id, NEW.tier_id, NEW.creator_id, NEW.billing_interval, NEW.amount_minor, NEW.currency,
        NEW.version_number, NEW.created_at) IS DISTINCT FROM
        (OLD.id, OLD.tier_id, OLD.creator_id, OLD.billing_interval, OLD.amount_minor, OLD.currency,
        OLD.version_number, OLD.created_at)
        OR (OLD.retired_at IS NOT NULL AND NEW.retired_at IS DISTINCT FROM OLD.retired_at) THEN
        RAISE EXCEPTION 'Tier price history is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER tier_price_history_is_immutable BEFORE UPDATE OR DELETE ON tier_prices
    FOR EACH ROW EXECUTE FUNCTION protect_tier_price_history();

CREATE FUNCTION require_published_tier_price() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    affected_tier uuid;
    tier_status varchar(12);
BEGIN
    IF TG_TABLE_NAME = 'membership_tiers' THEN
        affected_tier := NEW.id;
    ELSE
        affected_tier := NEW.tier_id;
    END IF;
    SELECT status INTO tier_status FROM membership_tiers WHERE id = affected_tier FOR NO KEY UPDATE;
    IF tier_status = 'PUBLISHED'
        AND NOT EXISTS (SELECT 1 FROM tier_prices WHERE tier_id = affected_tier AND retired_at IS NULL) THEN
        RAISE EXCEPTION 'A published tier requires a current offer' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER membership_tier_publication_requires_price
    AFTER INSERT OR UPDATE OF status ON membership_tiers DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION require_published_tier_price();

CREATE CONSTRAINT TRIGGER tier_price_retirement_requires_offer
    AFTER UPDATE OF retired_at ON tier_prices DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION require_published_tier_price();

--rollback DROP TABLE tier_benefits;
--rollback DROP TABLE tier_prices;
--rollback DROP TABLE membership_tiers;
--rollback DROP TABLE creator_membership_settings;
--rollback DROP FUNCTION require_published_tier_price();
--rollback DROP FUNCTION protect_tier_price_history();
