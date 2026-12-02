--liquibase formatted sql

--changeset creatorhub:008-creator-profiles
ALTER TABLE media_assets DROP CONSTRAINT ck_media_assets_purpose;
ALTER TABLE media_assets ADD CONSTRAINT ck_media_assets_purpose
    CHECK (purpose IN ('USER_AVATAR', 'USER_COVER', 'CREATOR_AVATAR', 'CREATOR_COVER'));

CREATE TABLE creator_profiles (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    slug varchar(50) COLLATE "C" NOT NULL,
    display_name varchar(80) NOT NULL,
    tagline varchar(160),
    about varchar(3000),
    avatar_media_id uuid,
    cover_media_id uuid,
    publication_status varchar(16) NOT NULL DEFAULT 'DRAFT',
    onboarding_rules_version varchar(100) NOT NULL,
    onboarding_accepted_at timestamptz NOT NULL,
    published_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_creator_profiles PRIMARY KEY (id),
    CONSTRAINT uq_creator_profiles_user_id UNIQUE (user_id),
    CONSTRAINT fk_creator_profiles_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_creator_profiles_avatar FOREIGN KEY (user_id, avatar_media_id) REFERENCES media_assets (owner_id, id),
    CONSTRAINT fk_creator_profiles_cover FOREIGN KEY (user_id, cover_media_id) REFERENCES media_assets (owner_id, id),
    CONSTRAINT ck_creator_profiles_distinct_media CHECK (avatar_media_id IS NULL OR cover_media_id IS NULL OR avatar_media_id <> cover_media_id),
    CONSTRAINT ck_creator_profiles_slug CHECK (char_length(slug) BETWEEN 3 AND 50 AND slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    CONSTRAINT ck_creator_profiles_display_name CHECK (display_name <> '' AND display_name !~ '^[[:space:]]|[[:space:]]$'),
    CONSTRAINT ck_creator_profiles_publication CHECK (
        (publication_status = 'DRAFT' AND published_at IS NULL)
        OR (publication_status IN ('PUBLISHED', 'UNPUBLISHED') AND published_at IS NOT NULL AND isfinite(published_at))
    ),
    CONSTRAINT ck_creator_profiles_publication_content CHECK (
        publication_status <> 'PUBLISHED'
        OR (tagline IS NOT NULL AND btrim(tagline) <> '' AND about IS NOT NULL AND btrim(about) <> '')
    ),
    CONSTRAINT ck_creator_profiles_onboarding CHECK (btrim(onboarding_rules_version) <> '' AND isfinite(onboarding_accepted_at)),
    CONSTRAINT ck_creator_profiles_audit_dates CHECK (updated_at >= created_at)
);

CREATE UNIQUE INDEX ux_creator_profiles_slug_lower ON creator_profiles (lower(slug));
CREATE INDEX ix_creator_profiles_recent ON creator_profiles (published_at DESC, slug, id) WHERE publication_status = 'PUBLISHED';

CREATE TABLE creator_categories (
    id uuid NOT NULL,
    slug varchar(50) COLLATE "C" NOT NULL,
    name varchar(80) NOT NULL,
    description varchar(300),
    sort_order integer NOT NULL,
    active boolean NOT NULL DEFAULT true,
    CONSTRAINT pk_creator_categories PRIMARY KEY (id),
    CONSTRAINT uq_creator_categories_slug UNIQUE (slug),
    CONSTRAINT uq_creator_categories_sort_order UNIQUE (sort_order),
    CONSTRAINT ck_creator_categories_slug CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    CONSTRAINT ck_creator_categories_name CHECK (btrim(name) <> ''),
    CONSTRAINT ck_creator_categories_sort_order CHECK (sort_order >= 0)
);

INSERT INTO creator_categories (id, slug, name, description, sort_order) VALUES
    ('00000000-0000-4000-8000-000000000101', 'technology', 'Technology', 'Software, hardware, and emerging tools.', 0),
    ('00000000-0000-4000-8000-000000000102', 'education', 'Education', 'Lessons, tutorials, and learning resources.', 1),
    ('00000000-0000-4000-8000-000000000103', 'art-and-illustration', 'Art and Illustration', 'Drawing, painting, illustration, and other visual art.', 2),
    ('00000000-0000-4000-8000-000000000104', 'music', 'Music', 'Composition, performance, recording, and listening.', 3),
    ('00000000-0000-4000-8000-000000000105', 'writing', 'Writing', 'Fiction, nonfiction, poetry, and the writing process.', 4),
    ('00000000-0000-4000-8000-000000000106', 'photography', 'Photography', 'Photographic work, techniques, and storytelling.', 5),
    ('00000000-0000-4000-8000-000000000107', 'video-and-film', 'Video and Film', 'Filmmaking, animation, editing, and video storytelling.', 6),
    ('00000000-0000-4000-8000-000000000108', 'gaming', 'Gaming', 'Video games, tabletop games, and game culture.', 7),
    ('00000000-0000-4000-8000-000000000109', 'podcasts', 'Podcasts', 'Audio shows, interviews, and episodic storytelling.', 8),
    ('00000000-0000-4000-8000-000000000110', 'design', 'Design', 'Graphic, product, and experience design.', 9),
    ('00000000-0000-4000-8000-000000000111', 'fitness-and-wellness', 'Fitness and Wellness', 'Movement, exercise, and personal well-being.', 10),
    ('00000000-0000-4000-8000-000000000112', 'lifestyle', 'Lifestyle', 'Everyday interests, hobbies, travel, and personal projects.', 11),
    ('00000000-0000-4000-8000-000000000113', 'science', 'Science', 'Scientific research, experimentation, and communication.', 12),
    ('00000000-0000-4000-8000-000000000114', 'other', 'Other', 'Work that spans categories or has a different focus.', 13);

CREATE TABLE creator_category_assignments (
    creator_id uuid NOT NULL,
    category_id uuid NOT NULL,
    CONSTRAINT pk_creator_category_assignments PRIMARY KEY (creator_id, category_id),
    CONSTRAINT fk_creator_category_assignments_profile FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE CASCADE,
    CONSTRAINT fk_creator_category_assignments_category FOREIGN KEY (category_id) REFERENCES creator_categories (id) ON DELETE RESTRICT
);

CREATE INDEX ix_creator_category_assignments_category ON creator_category_assignments (category_id, creator_id);

CREATE TABLE creator_social_links (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    creator_id uuid NOT NULL,
    platform varchar(16) NOT NULL,
    url varchar(2048) NOT NULL,
    sort_order integer NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_creator_social_links PRIMARY KEY (id),
    CONSTRAINT fk_creator_social_links_profile FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE CASCADE,
    CONSTRAINT uq_creator_social_links_order UNIQUE (creator_id, sort_order),
    CONSTRAINT uq_creator_social_links_url UNIQUE (creator_id, url),
    CONSTRAINT ck_creator_social_links_order CHECK (sort_order BETWEEN 0 AND 7),
    CONSTRAINT ck_creator_social_links_platform CHECK (
        platform IN ('WEBSITE', 'GITHUB', 'INSTAGRAM', 'YOUTUBE', 'TIKTOK', 'TWITCH', 'LINKEDIN', 'X', 'OTHER')
    ),
    CONSTRAINT ck_creator_social_links_https CHECK (url LIKE 'https://%'),
    CONSTRAINT ck_creator_social_links_audit_dates CHECK (updated_at >= created_at)
);

CREATE TABLE creator_follows (
    follower_user_id uuid NOT NULL,
    creator_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_creator_follows PRIMARY KEY (follower_user_id, creator_id),
    CONSTRAINT fk_creator_follows_user FOREIGN KEY (follower_user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_creator_follows_profile FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE CASCADE
);

CREATE INDEX ix_creator_follows_creator ON creator_follows (creator_id, follower_user_id);

ALTER TABLE audit_logs DROP CONSTRAINT ck_audit_logs_action_actor;
ALTER TABLE audit_logs ADD CONSTRAINT ck_audit_logs_action_actor CHECK (
    (action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL)
    OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED',
        'ACCOUNT_RESTRICTION_REVOKED') AND actor_user_id IS NOT NULL)
    OR (action IN ('USER_DEACTIVATED', 'CREATOR_ONBOARDED')
        AND actor_user_id IS NOT NULL AND actor_user_id = target_id)
);

--rollback ALTER TABLE audit_logs DROP CONSTRAINT ck_audit_logs_action_actor;
--rollback ALTER TABLE audit_logs ADD CONSTRAINT ck_audit_logs_action_actor CHECK ((action = 'ADMIN_BOOTSTRAPPED' AND actor_user_id IS NULL) OR (action IN ('USER_ROLES_UPDATED', 'USER_SUSPENDED', 'USER_BANNED', 'USER_RESTORED', 'ACCOUNT_RESTRICTION_REVOKED') AND actor_user_id IS NOT NULL) OR (action = 'USER_DEACTIVATED' AND actor_user_id IS NOT NULL AND actor_user_id = target_id));
--rollback DROP TABLE creator_follows;
--rollback DROP TABLE creator_social_links;
--rollback DROP TABLE creator_category_assignments;
--rollback DROP TABLE creator_categories;
--rollback DROP TABLE creator_profiles;
--rollback ALTER TABLE media_assets DROP CONSTRAINT ck_media_assets_purpose;
--rollback ALTER TABLE media_assets ADD CONSTRAINT ck_media_assets_purpose CHECK (purpose IN ('USER_AVATAR', 'USER_COVER'));
