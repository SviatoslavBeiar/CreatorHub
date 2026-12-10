--liquibase formatted sql

--changeset creatorhub:016-stripe-entitlement-evidence
ALTER TABLE stripe_invoices
    ADD COLUMN financial_validity varchar(24) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (financial_validity IN ('UNKNOWN','VALID','PARTIALLY_REFUNDED','REFUNDED','REVERSED','DISPUTED','CONFLICT')),
    ADD COLUMN financial_verified_at timestamptz,
    ADD COLUMN provider_test_clock boolean,
    ADD CONSTRAINT ck_stripe_invoice_financial_observation
        CHECK (financial_validity = 'UNKNOWN' OR
            (financial_verified_at IS NOT NULL AND isfinite(financial_verified_at)
             AND (financial_validity = 'CONFLICT' OR provider_test_clock IS NOT NULL)));

ALTER TABLE stripe_platform_webhook_events DROP CONSTRAINT stripe_platform_webhook_events_stripe_object_id_check;
ALTER TABLE stripe_platform_webhook_events ADD CONSTRAINT ck_stripe_platform_webhook_object
    CHECK (stripe_object_id ~ '^(cs_test|in|sub|ch|tr)_[A-Za-z0-9_]+$');

CREATE INDEX ix_stripe_platform_pending_adjustment
    ON stripe_platform_webhook_events(platform_account_id, environment, stripe_object_id)
    WHERE status IN ('RECEIVED','FAILED','DEFERRED') AND event_type IN
        ('charge.refunded','charge.dispute.created','charge.dispute.updated','charge.dispute.closed','transfer.reversed');
CREATE INDEX ix_stripe_initial_transfer ON stripe_initial_payments(platform_account_id, environment, stripe_transfer_id)
    WHERE stripe_transfer_id IS NOT NULL;
CREATE INDEX ix_stripe_recurring_transfer ON stripe_recurring_payments(platform_account_id, environment, stripe_transfer_id)
    WHERE stripe_transfer_id IS NOT NULL;
