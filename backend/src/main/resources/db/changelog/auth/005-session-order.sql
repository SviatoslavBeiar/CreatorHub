--liquibase formatted sql

--changeset creatorhub:005-session-order
DROP INDEX ix_auth_sessions_active_user;
CREATE INDEX ix_auth_sessions_active_user ON auth_sessions (user_id, last_activity_at DESC, id)
    WHERE revoked_at IS NULL;

--rollback DROP INDEX ix_auth_sessions_active_user;
--rollback CREATE INDEX ix_auth_sessions_active_user ON auth_sessions (user_id, created_at DESC) WHERE revoked_at IS NULL;
