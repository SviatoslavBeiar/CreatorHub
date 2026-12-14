--liquibase formatted sql
--changeset creatorhub:020-moderation

CREATE TABLE moderation_cases (
    id uuid PRIMARY KEY,
    target_type varchar(16) NOT NULL CHECK (target_type IN ('USER', 'CREATOR', 'POST', 'COMMENT')),
    target_id uuid NOT NULL,
    owner_user_id uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    status varchar(16) NOT NULL CHECK (status IN ('OPEN', 'IN_REVIEW', 'RESOLVED', 'DISMISSED')),
    assignee_user_id uuid REFERENCES users(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL CHECK (isfinite(created_at)),
    resolved_at timestamptz,
    resolution_reason varchar(500),
    platform_restricted boolean NOT NULL DEFAULT false,
    CONSTRAINT ck_moderation_cases_state CHECK (
        (status = 'OPEN' AND assignee_user_id IS NULL AND resolved_at IS NULL AND resolution_reason IS NULL)
        OR (status = 'IN_REVIEW' AND assignee_user_id IS NOT NULL AND resolved_at IS NULL AND resolution_reason IS NULL)
        OR (status IN ('RESOLVED', 'DISMISSED') AND assignee_user_id IS NOT NULL
            AND resolved_at IS NOT NULL AND isfinite(resolved_at) AND resolved_at >= created_at
            AND resolution_reason IS NOT NULL AND char_length(resolution_reason) BETWEEN 10 AND 500)
    ),
    CONSTRAINT ck_moderation_cases_restricted CHECK (
        NOT platform_restricted OR (status = 'RESOLVED' AND target_type <> 'USER')
    )
);

CREATE UNIQUE INDEX ux_moderation_cases_active_target ON moderation_cases (target_type, target_id)
    WHERE status IN ('OPEN', 'IN_REVIEW');
CREATE UNIQUE INDEX ux_moderation_cases_restricted_target ON moderation_cases (target_type, target_id)
    WHERE platform_restricted;
CREATE INDEX ix_moderation_cases_recent ON moderation_cases (created_at DESC, id DESC);
CREATE INDEX ix_moderation_cases_status_recent ON moderation_cases (status, created_at DESC, id DESC);
CREATE INDEX ix_moderation_cases_target_history ON moderation_cases (target_type, target_id);
CREATE INDEX ix_moderation_cases_owner ON moderation_cases (owner_user_id);
CREATE INDEX ix_moderation_cases_resolved ON moderation_cases (resolved_at) WHERE status = 'RESOLVED';

CREATE TABLE content_reports (
    id uuid PRIMARY KEY,
    case_id uuid NOT NULL REFERENCES moderation_cases(id) ON DELETE RESTRICT,
    reporter_user_id uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    category varchar(32) NOT NULL CHECK (category IN (
        'SPAM', 'HARASSMENT', 'INAPPROPRIATE_CONTENT', 'FRAUD', 'IMPERSONATION', 'COPYRIGHT', 'OTHER'
    )),
    explanation varchar(1000),
    submitted_at timestamptz NOT NULL CHECK (isfinite(submitted_at)),
    CONSTRAINT ux_content_reports_case_reporter UNIQUE (case_id, reporter_user_id)
);

CREATE INDEX ix_content_reports_history ON content_reports (reporter_user_id, submitted_at DESC, id DESC);
CREATE INDEX ix_content_reports_case_recent ON content_reports (case_id, submitted_at DESC, id DESC);
CREATE INDEX ix_content_reports_case_category ON content_reports (case_id, category);

CREATE TABLE moderation_actions (
    id uuid PRIMARY KEY,
    case_id uuid NOT NULL REFERENCES moderation_cases(id) ON DELETE RESTRICT,
    actor_user_id uuid NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    kind varchar(16) NOT NULL CHECK (kind IN ('ASSIGNED', 'REVIEWED', 'RESOLVED', 'DISMISSED', 'HIDDEN', 'RESTORED')),
    reason varchar(500),
    previous_assignee_user_id uuid REFERENCES users(id) ON DELETE RESTRICT,
    assignee_user_id uuid REFERENCES users(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL CHECK (isfinite(created_at)),
    CONSTRAINT ck_moderation_actions_assignment CHECK (
        (kind = 'ASSIGNED' AND assignee_user_id IS NOT NULL)
        OR (kind <> 'ASSIGNED' AND assignee_user_id IS NULL AND previous_assignee_user_id IS NULL)
    ),
    CONSTRAINT ck_moderation_actions_reason CHECK (
        (kind IN ('ASSIGNED', 'REVIEWED') AND reason IS NULL)
        OR (kind IN ('RESOLVED', 'DISMISSED', 'HIDDEN', 'RESTORED') AND reason IS NOT NULL
            AND char_length(reason) BETWEEN 10 AND 500)
    )
);

CREATE INDEX ix_moderation_actions_history ON moderation_actions (case_id, created_at DESC, id DESC);
CREATE UNIQUE INDEX ux_moderation_actions_once ON moderation_actions (case_id, kind) WHERE kind <> 'ASSIGNED';

ALTER TABLE audit_logs DROP CONSTRAINT ck_audit_logs_action_actor;
ALTER TABLE audit_logs ADD CONSTRAINT ck_audit_logs_action_actor CHECK (
    (action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL)
    OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED',
        'ACCOUNT_RESTRICTION_REVOKED',
        'MODERATION_CASE_ASSIGNED', 'MODERATION_CASE_REVIEWED', 'MODERATION_CASE_RESOLVED',
        'MODERATION_CASE_DISMISSED', 'PLATFORM_CONTENT_HIDDEN', 'PLATFORM_CONTENT_RESTORED')
        AND actor_user_id IS NOT NULL)
    OR (action IN ('USER_DEACTIVATED', 'CREATOR_ONBOARDED')
        AND actor_user_id IS NOT NULL AND actor_user_id = target_id)
);

--rollback ALTER TABLE audit_logs DROP CONSTRAINT ck_audit_logs_action_actor;
--rollback ALTER TABLE audit_logs ADD CONSTRAINT ck_audit_logs_action_actor CHECK ((action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL) OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED', 'ACCOUNT_RESTRICTION_REVOKED') AND actor_user_id IS NOT NULL) OR (action IN ('USER_DEACTIVATED', 'CREATOR_ONBOARDED') AND actor_user_id IS NOT NULL AND actor_user_id = target_id));
--rollback DROP TABLE moderation_actions;
--rollback DROP TABLE content_reports;
--rollback DROP TABLE moderation_cases;
