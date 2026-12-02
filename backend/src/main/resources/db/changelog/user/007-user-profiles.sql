--liquibase formatted sql

--changeset creatorhub:007-user-profiles
ALTER TABLE user_profiles
    ADD COLUMN location varchar(100),
    ADD COLUMN visibility varchar(20) NOT NULL DEFAULT 'PRIVATE',
    ADD CONSTRAINT ck_user_profiles_visibility CHECK (visibility IN ('PUBLIC', 'REGISTERED_USERS', 'PRIVATE'));

INSERT INTO user_profiles (user_id, display_name, created_at, updated_at)
SELECT id, username, created_at, updated_at FROM users
ON CONFLICT (user_id) DO NOTHING;

CREATE TABLE user_social_links (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    platform varchar(16) NOT NULL,
    url varchar(2048) NOT NULL,
    sort_order integer NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_user_social_links PRIMARY KEY (id),
    CONSTRAINT fk_user_social_links_profile FOREIGN KEY (user_id) REFERENCES user_profiles (user_id) ON DELETE CASCADE,
    CONSTRAINT uq_user_social_links_order UNIQUE (user_id, sort_order),
    CONSTRAINT uq_user_social_links_url UNIQUE (user_id, url),
    CONSTRAINT ck_user_social_links_order CHECK (sort_order BETWEEN 0 AND 7),
    CONSTRAINT ck_user_social_links_platform CHECK (
        platform IN ('WEBSITE', 'GITHUB', 'INSTAGRAM', 'YOUTUBE', 'TIKTOK', 'TWITCH', 'LINKEDIN', 'X', 'OTHER')
    ),
    CONSTRAINT ck_user_social_links_https CHECK (url LIKE 'https://%'),
    CONSTRAINT ck_user_social_links_audit_dates CHECK (updated_at >= created_at)
);

CREATE TABLE media_assets (
    id uuid NOT NULL,
    owner_id uuid NOT NULL,
    storage_key varchar(160) NOT NULL,
    purpose varchar(16) NOT NULL,
    content_type varchar(32) NOT NULL,
    file_size bigint NOT NULL,
    width integer NOT NULL,
    height integer NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'READY',
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_media_assets PRIMARY KEY (id),
    CONSTRAINT fk_media_assets_user FOREIGN KEY (owner_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT uq_media_assets_owner_id UNIQUE (owner_id, id),
    CONSTRAINT uq_media_assets_storage_key UNIQUE (storage_key),
    CONSTRAINT ck_media_assets_purpose CHECK (purpose IN ('USER_AVATAR', 'USER_COVER')),
    CONSTRAINT ck_media_assets_content_type CHECK (content_type = 'image/jpeg'),
    CONSTRAINT ck_media_assets_size CHECK (file_size BETWEEN 1 AND 10485760),
    CONSTRAINT ck_media_assets_dimensions CHECK (width BETWEEN 1 AND 1920 AND height BETWEEN 1 AND 1080),
    CONSTRAINT ck_media_assets_status CHECK (status = 'READY')
);

ALTER TABLE user_profiles
    ADD COLUMN avatar_id uuid,
    ADD COLUMN cover_id uuid,
    ADD CONSTRAINT fk_user_profiles_avatar FOREIGN KEY (user_id, avatar_id) REFERENCES media_assets (owner_id, id),
    ADD CONSTRAINT fk_user_profiles_cover FOREIGN KEY (user_id, cover_id) REFERENCES media_assets (owner_id, id),
    ADD CONSTRAINT ck_user_profiles_distinct_media CHECK (avatar_id IS NULL OR cover_id IS NULL OR avatar_id <> cover_id);

ALTER TABLE audit_logs DROP CONSTRAINT ck_audit_logs_action_actor;
ALTER TABLE audit_logs ADD CONSTRAINT ck_audit_logs_action_actor CHECK (
    (action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL)
    OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED',
        'ACCOUNT_RESTRICTION_REVOKED') AND actor_user_id IS NOT NULL)
    OR (action = 'USER_DEACTIVATED' AND actor_user_id IS NOT NULL AND actor_user_id = target_id)
);

--rollback ALTER TABLE audit_logs DROP CONSTRAINT ck_audit_logs_action_actor;
--rollback ALTER TABLE audit_logs ADD CONSTRAINT ck_audit_logs_action_actor CHECK ((action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL) OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED', 'ACCOUNT_RESTRICTION_REVOKED') AND actor_user_id IS NOT NULL));
--rollback ALTER TABLE user_profiles DROP COLUMN avatar_id, DROP COLUMN cover_id, DROP COLUMN location, DROP COLUMN visibility;
--rollback DROP TABLE media_assets;
--rollback DROP TABLE user_social_links;
