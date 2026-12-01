--liquibase formatted sql

--changeset creatorhub:006-authorization
ALTER TABLE users ADD COLUMN suspended_until timestamptz;
ALTER TABLE users ADD CONSTRAINT ck_users_suspended_until CHECK (
    suspended_until IS NULL OR (status = 'SUSPENDED' AND isfinite(suspended_until))
);

CREATE INDEX ix_users_admin_list ON users (created_at DESC, id DESC);
CREATE INDEX ix_users_status_admin_list ON users (status, created_at DESC, id DESC);

CREATE TABLE account_restrictions (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    restriction_type varchar(16) NOT NULL,
    reason varchar(500) NOT NULL,
    created_by uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at timestamptz,
    revoked_at timestamptz,
    revoked_by uuid,
    CONSTRAINT pk_account_restrictions PRIMARY KEY (id),
    CONSTRAINT fk_account_restrictions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_account_restrictions_created_by FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_account_restrictions_revoked_by FOREIGN KEY (revoked_by) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT ck_account_restrictions_type_expiry CHECK (
        (restriction_type = 'SUSPENSION' AND expires_at IS NOT NULL AND isfinite(expires_at)
            AND expires_at > created_at)
        OR (restriction_type = 'BAN' AND expires_at IS NULL)
    ),
    CONSTRAINT ck_account_restrictions_reason CHECK (
        char_length(btrim(reason)) BETWEEN 10 AND 500 AND reason !~ '[[:cntrl:]]'
    ),
    CONSTRAINT ck_account_restrictions_created_at CHECK (isfinite(created_at)),
    CONSTRAINT ck_account_restrictions_revocation CHECK (
        (revoked_at IS NULL AND revoked_by IS NULL)
        OR (revoked_at IS NOT NULL AND revoked_by IS NOT NULL AND isfinite(revoked_at)
            AND revoked_at >= created_at)
    )
);

CREATE UNIQUE INDEX ux_account_restrictions_unclosed_user ON account_restrictions (user_id) WHERE revoked_at IS NULL;
CREATE INDEX ix_account_restrictions_history ON account_restrictions (user_id, created_at DESC, id DESC);

CREATE TABLE audit_logs (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    actor_user_id uuid,
    action varchar(32) NOT NULL,
    target_type varchar(16) NOT NULL,
    target_id uuid NOT NULL,
    metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_audit_logs PRIMARY KEY (id),
    CONSTRAINT fk_audit_logs_actor FOREIGN KEY (actor_user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_audit_logs_target FOREIGN KEY (target_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT ck_audit_logs_action_actor CHECK (
        (action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL)
        OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED',
            'ACCOUNT_RESTRICTION_REVOKED') AND actor_user_id IS NOT NULL)
    ),
    CONSTRAINT ck_audit_logs_target CHECK (target_type = 'USER'),
    CONSTRAINT ck_audit_logs_metadata CHECK (jsonb_typeof(metadata) = 'object' AND octet_length(metadata::text) <= 8192),
    CONSTRAINT ck_audit_logs_created_at CHECK (isfinite(created_at))
);

CREATE UNIQUE INDEX ux_audit_logs_bootstrap ON audit_logs (action) WHERE action = 'ADMIN_BOOTSTRAPPED';
CREATE INDEX ix_audit_logs_recent ON audit_logs (created_at DESC, id DESC);
CREATE INDEX ix_audit_logs_action ON audit_logs (action, created_at DESC, id DESC);
CREATE INDEX ix_audit_logs_actor ON audit_logs (actor_user_id, created_at DESC, id DESC)
    WHERE actor_user_id IS NOT NULL;
CREATE INDEX ix_audit_logs_target ON audit_logs (target_id, created_at DESC, id DESC);

--rollback DROP TABLE audit_logs;
--rollback DROP TABLE account_restrictions;
--rollback DROP INDEX ix_users_status_admin_list;
--rollback DROP INDEX ix_users_admin_list;
--rollback ALTER TABLE users DROP COLUMN suspended_until;
