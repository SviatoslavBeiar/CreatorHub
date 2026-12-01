--liquibase formatted sql

--changeset creatorhub:004-auth-sessions
CREATE TABLE auth_sessions (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    family_id uuid NOT NULL,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    last_activity_at timestamptz NOT NULL,
    revoked_at timestamptz,
    device varchar(120),
    CONSTRAINT pk_auth_sessions PRIMARY KEY (id),
    CONSTRAINT uq_auth_sessions_user_family UNIQUE (user_id, family_id),
    CONSTRAINT fk_auth_sessions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT ck_auth_sessions_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_auth_sessions_activity CHECK (last_activity_at >= created_at AND last_activity_at < expires_at),
    CONSTRAINT ck_auth_sessions_revocation CHECK (revoked_at >= created_at)
);

-- Historical Phase 01 rows are preserved and do not become usable sessions.
INSERT INTO auth_sessions (user_id, family_id, created_at, expires_at, last_activity_at, revoked_at)
SELECT user_id, family_id, min(created_at), max(expires_at), max(created_at), greatest(now(), max(created_at))
FROM refresh_tokens
GROUP BY user_id, family_id;

UPDATE refresh_tokens SET revoked_at = greatest(now(), created_at) WHERE revoked_at IS NULL;

CREATE INDEX ix_auth_sessions_expires_at ON auth_sessions (expires_at);
CREATE INDEX ix_auth_sessions_active_user ON auth_sessions (user_id, created_at DESC)
    WHERE revoked_at IS NULL;

ALTER TABLE refresh_tokens
    ADD COLUMN consumed_at timestamptz,
    ADD COLUMN replaced_by uuid,
    ADD CONSTRAINT fk_refresh_tokens_family FOREIGN KEY (user_id, family_id)
        REFERENCES auth_sessions (user_id, family_id) ON DELETE CASCADE,
    ADD CONSTRAINT uq_refresh_tokens_id_family UNIQUE (id, user_id, family_id),
    ADD CONSTRAINT ck_refresh_tokens_consumption CHECK (
        (consumed_at IS NULL) = (replaced_by IS NULL)
        AND (consumed_at IS NULL OR (consumed_at >= created_at AND consumed_at < expires_at))
        AND (replaced_by IS NULL OR replaced_by <> id)
    ),
    ADD CONSTRAINT fk_refresh_tokens_replacement FOREIGN KEY (replaced_by, user_id, family_id)
        REFERENCES refresh_tokens (id, user_id, family_id) DEFERRABLE INITIALLY DEFERRED;

CREATE UNIQUE INDEX ux_refresh_tokens_live_family ON refresh_tokens (user_id, family_id)
    WHERE revoked_at IS NULL AND consumed_at IS NULL;
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (user_id, family_id);
CREATE INDEX ix_refresh_tokens_replacement ON refresh_tokens (replaced_by) WHERE replaced_by IS NOT NULL;

--rollback DROP INDEX ix_refresh_tokens_replacement;
--rollback DROP INDEX ix_refresh_tokens_family;
--rollback DROP INDEX ux_refresh_tokens_live_family;
--rollback ALTER TABLE refresh_tokens DROP CONSTRAINT fk_refresh_tokens_replacement, DROP CONSTRAINT ck_refresh_tokens_consumption, DROP CONSTRAINT uq_refresh_tokens_id_family, DROP CONSTRAINT fk_refresh_tokens_family, DROP COLUMN replaced_by, DROP COLUMN consumed_at;
--rollback DROP TABLE auth_sessions;
