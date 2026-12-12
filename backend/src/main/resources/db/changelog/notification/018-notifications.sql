--liquibase formatted sql

--changeset creatorhub:018-notifications
CREATE TABLE outbox_events (
    id uuid PRIMARY KEY,
    kind varchar(64) NOT NULL,
    schema_version smallint NOT NULL CHECK (schema_version > 0),
    resource_id uuid NOT NULL,
    actor_id uuid,
    related_id uuid,
    recipient_id uuid,
    dedup_key varchar(160) NOT NULL,
    occurred_at timestamptz NOT NULL CHECK (isfinite(occurred_at)),
    state varchar(12) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','PROCESSING','COMPLETED','FAILED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL,
    lease_id uuid,
    lease_until timestamptz,
    fanout_after uuid,
    completed_at timestamptz,
    failure_code varchar(64),
    CONSTRAINT uq_outbox_event_dedup UNIQUE (kind, dedup_key),
    CONSTRAINT ck_outbox_lease CHECK ((state = 'PROCESSING' AND lease_id IS NOT NULL AND lease_until IS NOT NULL)
        OR (state <> 'PROCESSING' AND lease_id IS NULL AND lease_until IS NULL)),
    CONSTRAINT ck_outbox_completed CHECK ((state IN ('COMPLETED','FAILED')) = (completed_at IS NOT NULL))
);

CREATE INDEX ix_outbox_pending ON outbox_events (next_attempt_at, occurred_at, id) WHERE state = 'PENDING';
CREATE INDEX ix_outbox_leases ON outbox_events (lease_until, id) WHERE state = 'PROCESSING';

CREATE TABLE notifications (
    id uuid PRIMARY KEY,
    recipient_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    event_id uuid NOT NULL REFERENCES outbox_events (id) ON DELETE RESTRICT,
    category varchar(12) NOT NULL CHECK (category IN ('COMMUNITY','CONTENT','MEMBERSHIP','BILLING','ACCOUNT')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    read_at timestamptz CHECK (read_at >= created_at),
    CONSTRAINT uq_notification_recipient_event UNIQUE (recipient_id, event_id)
);

CREATE INDEX ix_notification_timeline ON notifications (recipient_id, created_at DESC, id DESC);
CREATE INDEX ix_notification_category ON notifications (recipient_id, category, created_at DESC, id DESC);
CREATE INDEX ix_notification_unread ON notifications (recipient_id, created_at DESC, id DESC) WHERE read_at IS NULL;
CREATE INDEX ix_notification_retention ON notifications (created_at, id);
CREATE INDEX ix_notification_event ON notifications (event_id);

CREATE TABLE notification_preferences (
    recipient_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind varchar(64) NOT NULL,
    channel varchar(8) NOT NULL CHECK (channel IN ('IN_APP','EMAIL')),
    enabled boolean NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (recipient_id, kind, channel)
);

CREATE TABLE notification_deliveries (
    id uuid PRIMARY KEY,
    recipient_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    event_id uuid NOT NULL REFERENCES outbox_events (id) ON DELETE RESTRICT,
    channel varchar(8) NOT NULL CHECK (channel = 'EMAIL'),
    state varchar(12) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','PROCESSING','SENT','FAILED','SKIPPED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL,
    lease_id uuid,
    lease_until timestamptz,
    completed_at timestamptz,
    failure_code varchar(64),
    CONSTRAINT uq_notification_delivery UNIQUE (recipient_id, event_id, channel),
    CONSTRAINT ck_notification_delivery_lease CHECK ((state = 'PROCESSING' AND lease_id IS NOT NULL AND lease_until IS NOT NULL)
        OR (state <> 'PROCESSING' AND lease_id IS NULL AND lease_until IS NULL)),
    CONSTRAINT ck_notification_delivery_completed CHECK ((state IN ('SENT','FAILED','SKIPPED')) = (completed_at IS NOT NULL))
);

CREATE INDEX ix_notification_delivery_pending ON notification_deliveries (next_attempt_at, id) WHERE state = 'PENDING';
CREATE INDEX ix_notification_delivery_leases ON notification_deliveries (lease_until, id) WHERE state = 'PROCESSING';
CREATE INDEX ix_notification_delivery_event ON notification_deliveries (event_id);

--rollback DROP TABLE notification_deliveries;
--rollback DROP TABLE notification_preferences;
--rollback DROP TABLE notifications;
--rollback DROP TABLE outbox_events;
