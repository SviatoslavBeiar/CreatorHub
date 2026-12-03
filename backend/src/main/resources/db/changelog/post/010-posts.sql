--liquibase formatted sql

--changeset creatorhub:010-posts
CREATE TABLE posts (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    creator_id uuid NOT NULL,
    slug varchar(80) COLLATE "C" NOT NULL,
    title varchar(150) NOT NULL,
    teaser varchar(500) NOT NULL DEFAULT '',
    content jsonb NOT NULL DEFAULT '[]'::jsonb,
    status varchar(12) NOT NULL DEFAULT 'DRAFT',
    audience varchar(16) NOT NULL DEFAULT 'PUBLIC',
    first_published_at timestamptz,
    published_at timestamptz,
    archived_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version bigint NOT NULL DEFAULT 0,
    CONSTRAINT pk_posts PRIMARY KEY (id),
    CONSTRAINT uq_posts_creator_slug UNIQUE (creator_id, slug),
    CONSTRAINT uq_posts_creator UNIQUE (id, creator_id),
    CONSTRAINT fk_posts_creator FOREIGN KEY (creator_id) REFERENCES creator_profiles (id) ON DELETE RESTRICT,
    CONSTRAINT ck_posts_slug CHECK (char_length(slug) BETWEEN 3 AND 80 AND slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    CONSTRAINT ck_posts_title CHECK (btrim(title) <> ''),
    CONSTRAINT ck_posts_content_array CHECK (
        CASE WHEN jsonb_typeof(content) = 'array' THEN jsonb_array_length(content) <= 100 ELSE false END
    ),
    CONSTRAINT ck_posts_audience CHECK (audience IN ('PUBLIC', 'FOLLOWERS_ONLY', 'MEMBERS_ONLY', 'SELECTED_TIERS')),
    CONSTRAINT ck_posts_lifecycle CHECK (
        (status = 'DRAFT' AND first_published_at IS NULL AND published_at IS NULL AND archived_at IS NULL)
        OR (status IN ('PUBLISHED', 'UNPUBLISHED') AND first_published_at IS NOT NULL AND published_at IS NOT NULL AND archived_at IS NULL)
        OR (status = 'ARCHIVED' AND first_published_at IS NOT NULL AND published_at IS NOT NULL AND archived_at IS NOT NULL)
    ),
    CONSTRAINT ck_posts_readiness CHECK (
        status <> 'PUBLISHED' OR (content <> '[]'::jsonb AND (audience = 'PUBLIC' OR btrim(teaser) <> ''))
    ),
    CONSTRAINT ck_posts_dates CHECK (
        updated_at >= created_at AND first_published_at >= created_at
        AND published_at >= first_published_at AND archived_at >= published_at
    ),
    CONSTRAINT ck_posts_version CHECK (version BETWEEN 0 AND 9007199254740991)
);

CREATE INDEX ix_posts_owner_updated ON posts (creator_id, updated_at DESC, id DESC);
CREATE INDEX ix_posts_owner_status_updated ON posts (creator_id, status, updated_at DESC, id DESC);
CREATE INDEX ix_posts_timeline ON posts (creator_id, published_at DESC, id DESC) WHERE status = 'PUBLISHED';

CREATE TABLE post_tiers (
    post_id uuid NOT NULL,
    tier_id uuid NOT NULL,
    creator_id uuid NOT NULL,
    CONSTRAINT pk_post_tiers PRIMARY KEY (post_id, tier_id),
    CONSTRAINT fk_post_tiers_post FOREIGN KEY (post_id, creator_id) REFERENCES posts (id, creator_id) ON DELETE CASCADE,
    CONSTRAINT fk_post_tiers_tier FOREIGN KEY (tier_id, creator_id) REFERENCES membership_tiers (id, creator_id) ON DELETE RESTRICT
);
CREATE INDEX ix_post_tiers_tier ON post_tiers (tier_id, creator_id);

CREATE TABLE post_tags (
    post_id uuid NOT NULL,
    tag varchar(40) COLLATE "C" NOT NULL,
    sort_order integer NOT NULL,
    CONSTRAINT pk_post_tags PRIMARY KEY (post_id, tag),
    CONSTRAINT uq_post_tags_order UNIQUE (post_id, sort_order),
    CONSTRAINT fk_post_tags_post FOREIGN KEY (post_id) REFERENCES posts (id) ON DELETE CASCADE,
    CONSTRAINT ck_post_tags_value CHECK (tag = lower(tag COLLATE pg_catalog.pg_unicode_fast) AND tag = btrim(tag) AND tag <> ''),
    CONSTRAINT ck_post_tags_order CHECK (sort_order BETWEEN 0 AND 9)
);
CREATE INDEX ix_post_tags_filter ON post_tags (tag, post_id);

--rollback DROP TABLE post_tags;
--rollback DROP TABLE post_tiers;
--rollback DROP TABLE posts;
