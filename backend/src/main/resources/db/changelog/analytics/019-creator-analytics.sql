--liquibase formatted sql

--changeset creatorhub:019-creator-analytics
ALTER TABLE post_likes ADD COLUMN created_at timestamptz CHECK (isfinite(created_at));
ALTER TABLE post_likes ALTER COLUMN created_at SET DEFAULT statement_timestamp();

CREATE INDEX ix_checkout_creator_platform_paid ON checkout_sessions (creator_id, platform_account_id, environment, id)
    WHERE status = 'PAYMENT_CONFIRMED';

--rollback DROP INDEX ix_checkout_creator_platform_paid;
--rollback ALTER TABLE post_likes DROP COLUMN created_at;
