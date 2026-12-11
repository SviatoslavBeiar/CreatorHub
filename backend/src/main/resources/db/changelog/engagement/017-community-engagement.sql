--liquibase formatted sql

--changeset creatorhub:017-community-engagement
CREATE TABLE comments (
    id uuid PRIMARY KEY,
    post_id uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    author_id uuid NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    parent_id uuid,
    is_root boolean GENERATED ALWAYS AS (parent_id IS NULL) STORED,
    parent_is_root boolean GENERATED ALWAYS AS (CASE WHEN parent_id IS NOT NULL THEN true END) STORED,
    body text,
    status varchar(8) NOT NULL DEFAULT 'VISIBLE',
    created_at timestamptz NOT NULL,
    edited_at timestamptz,
    hidden_at timestamptz,
    deleted_at timestamptz,
    version bigint NOT NULL DEFAULT 0,
    pinned boolean NOT NULL DEFAULT false,
    CONSTRAINT uq_comments_post_root UNIQUE (post_id, id, is_root),
    CONSTRAINT fk_comments_parent_root FOREIGN KEY (post_id, parent_id, parent_is_root)
        REFERENCES comments (post_id, id, is_root) ON DELETE CASCADE,
    CONSTRAINT ck_comments_status CHECK (
        (status = 'VISIBLE' AND hidden_at IS NULL AND deleted_at IS NULL AND body IS NOT NULL)
        OR (status = 'HIDDEN' AND hidden_at IS NOT NULL AND deleted_at IS NULL AND body IS NOT NULL)
        OR (status = 'DELETED' AND deleted_at IS NOT NULL AND body IS NULL)
    ),
    CONSTRAINT ck_comments_body CHECK (body IS NULL OR (char_length(body) BETWEEN 1 AND 2000 AND body ~ '[^[:space:]]')),
    CONSTRAINT ck_comments_dates CHECK (isfinite(created_at) AND edited_at >= created_at AND hidden_at >= created_at
        AND deleted_at >= created_at AND (edited_at IS NULL OR deleted_at IS NULL OR deleted_at >= edited_at)),
    CONSTRAINT ck_comments_pin CHECK (NOT pinned OR (status = 'VISIBLE' AND parent_id IS NULL)),
    CONSTRAINT ck_comments_version CHECK (version BETWEEN 0 AND 9007199254740991)
);

CREATE UNIQUE INDEX ux_comments_pinned ON comments (post_id) WHERE pinned;
CREATE INDEX ix_comments_thread ON comments (post_id, parent_id, created_at DESC, id DESC);
CREATE INDEX ix_comments_author ON comments (author_id);

CREATE TABLE post_likes (
    post_id uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (post_id, user_id)
);
CREATE INDEX ix_post_likes_user ON post_likes (user_id);

CREATE TABLE comment_likes (
    comment_id uuid NOT NULL REFERENCES comments (id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    PRIMARY KEY (comment_id, user_id)
);
CREATE INDEX ix_comment_likes_user ON comment_likes (user_id);

CREATE TABLE post_bookmarks (
    post_id uuid NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    saved_at timestamptz NOT NULL CHECK (isfinite(saved_at)),
    PRIMARY KEY (user_id, post_id)
);
CREATE INDEX ix_post_bookmarks_page ON post_bookmarks (user_id, saved_at DESC, post_id DESC);
CREATE INDEX ix_post_bookmarks_post ON post_bookmarks (post_id);

--rollback DROP TABLE post_bookmarks;
--rollback DROP TABLE comment_likes;
--rollback DROP TABLE post_likes;
--rollback DROP TABLE comments;
