--liquibase formatted sql

--changeset creatorhub:011-advanced-media splitStatements:false
ALTER TABLE creator_profiles ADD CONSTRAINT uq_creator_profiles_id_owner UNIQUE (id, user_id);

ALTER TABLE media_assets
    DROP CONSTRAINT ck_media_assets_content_type,
    DROP CONSTRAINT ck_media_assets_size,
    DROP CONSTRAINT ck_media_assets_dimensions,
    DROP CONSTRAINT ck_media_assets_status,
    DROP CONSTRAINT ck_media_assets_purpose,
    ALTER COLUMN width DROP NOT NULL,
    ALTER COLUMN height DROP NOT NULL,
    ADD COLUMN creator_id uuid,
    ADD COLUMN category varchar(12),
    ADD COLUMN display_name varchar(180),
    ADD COLUMN thumbnail_key varchar(160),
    ADD COLUMN thumbnail_size bigint,
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN deleted_at timestamptz,
    ADD CONSTRAINT uq_media_assets_creator_id UNIQUE (id, creator_id),
    ADD CONSTRAINT uq_media_assets_thumbnail_key UNIQUE (thumbnail_key),
    ADD CONSTRAINT fk_media_assets_creator_owner FOREIGN KEY (creator_id, owner_id)
        REFERENCES creator_profiles (id, user_id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_media_assets_scope CHECK (
        (purpose IN ('USER_AVATAR', 'USER_COVER', 'CREATOR_AVATAR', 'CREATOR_COVER')
            AND creator_id IS NULL AND category IS NULL AND display_name IS NULL
            AND content_type = 'image/jpeg' AND file_size BETWEEN 1 AND 10485760
            AND width IS NOT NULL AND width BETWEEN 1 AND 1920
            AND height IS NOT NULL AND height BETWEEN 1 AND 1080
            AND status = 'READY' AND deleted_at IS NULL
            AND thumbnail_key IS NULL AND thumbnail_size IS NULL)
        OR
        (purpose = 'POST_MEDIA' AND creator_id IS NOT NULL
            AND display_name IS NOT NULL AND btrim(display_name) <> ''
            AND category IS NOT NULL AND file_size BETWEEN 1 AND 262144000
            AND status IN ('UPLOADING', 'READY', 'FAILED', 'DELETING', 'DELETED')
            AND ((status = 'DELETED') = (deleted_at IS NOT NULL))
            AND (
                (category = 'IMAGE' AND content_type IN ('image/jpeg', 'image/png', 'image/webp')
                    AND width IS NOT NULL AND width > 0 AND height IS NOT NULL AND height > 0)
                OR (category = 'VIDEO' AND content_type IN ('video/mp4', 'video/webm') AND width IS NULL AND height IS NULL)
                OR (category = 'AUDIO' AND content_type IN ('audio/mpeg', 'audio/wav', 'audio/ogg') AND width IS NULL AND height IS NULL)
                OR (category = 'DOCUMENT' AND content_type IN ('application/pdf', 'text/plain') AND width IS NULL AND height IS NULL)
            )
            AND ((thumbnail_key IS NULL AND thumbnail_size IS NULL)
                OR (category = 'IMAGE' AND thumbnail_key IS NOT NULL AND thumbnail_size IS NOT NULL
                    AND thumbnail_key <> storage_key AND thumbnail_size BETWEEN 1 AND 2097152))
        )
    );

CREATE INDEX ix_media_assets_library ON media_assets (creator_id, created_at DESC, id DESC)
    WHERE purpose = 'POST_MEDIA' AND status = 'READY';
CREATE INDEX ix_media_assets_library_usage ON media_assets (creator_id, status)
    WHERE purpose = 'POST_MEDIA' AND status <> 'DELETED';
CREATE INDEX ix_media_assets_library_cleanup ON media_assets (updated_at, id)
    WHERE purpose = 'POST_MEDIA' AND status IN ('UPLOADING', 'FAILED', 'DELETING');

CREATE TABLE post_media (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    post_id uuid NOT NULL,
    media_id uuid NOT NULL,
    creator_id uuid NOT NULL,
    sort_order integer NOT NULL,
    caption varchar(500) NOT NULL DEFAULT '',
    alt_text varchar(250) NOT NULL DEFAULT '',
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_post_media PRIMARY KEY (id),
    CONSTRAINT uq_post_media_asset UNIQUE (media_id),
    CONSTRAINT uq_post_media_order UNIQUE (post_id, sort_order),
    CONSTRAINT fk_post_media_post FOREIGN KEY (post_id, creator_id) REFERENCES posts (id, creator_id) ON DELETE CASCADE,
    CONSTRAINT fk_post_media_asset FOREIGN KEY (media_id, creator_id) REFERENCES media_assets (id, creator_id) ON DELETE RESTRICT,
    CONSTRAINT ck_post_media_order CHECK (sort_order BETWEEN 0 AND 9)
);

CREATE FUNCTION assert_attachable_post_media() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    media_status varchar(16);
BEGIN
    SELECT status INTO media_status FROM media_assets
    WHERE id = NEW.media_id AND creator_id = NEW.creator_id AND purpose = 'POST_MEDIA'
    FOR SHARE;
    IF media_status IS DISTINCT FROM 'READY' THEN
        RAISE EXCEPTION 'Only ready creator media can be attached' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER require_ready_post_media BEFORE INSERT OR UPDATE OF media_id, creator_id ON post_media
    FOR EACH ROW EXECUTE FUNCTION assert_attachable_post_media();

CREATE FUNCTION preserve_attached_media() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status <> 'READY' AND EXISTS (SELECT 1 FROM post_media WHERE media_id = OLD.id) THEN
        RAISE EXCEPTION 'Attached media must remain ready' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER protect_attached_media BEFORE UPDATE OF status ON media_assets
    FOR EACH ROW WHEN (OLD.status = 'READY') EXECUTE FUNCTION preserve_attached_media();

--rollback ALTER TABLE media_assets ADD CONSTRAINT ck_library_rollback_empty CHECK (purpose <> 'POST_MEDIA');
--rollback DROP TRIGGER protect_attached_media ON media_assets;
--rollback DROP TABLE post_media;
--rollback DROP FUNCTION preserve_attached_media();
--rollback DROP FUNCTION assert_attachable_post_media();
--rollback DROP INDEX ix_media_assets_library_cleanup;
--rollback DROP INDEX ix_media_assets_library_usage;
--rollback DROP INDEX ix_media_assets_library;
--rollback ALTER TABLE media_assets DROP CONSTRAINT ck_library_rollback_empty, DROP CONSTRAINT ck_media_assets_scope, DROP CONSTRAINT fk_media_assets_creator_owner, DROP CONSTRAINT uq_media_assets_creator_id, DROP CONSTRAINT uq_media_assets_thumbnail_key, DROP COLUMN creator_id, DROP COLUMN category, DROP COLUMN display_name, DROP COLUMN thumbnail_key, DROP COLUMN thumbnail_size, DROP COLUMN updated_at, DROP COLUMN deleted_at, ALTER COLUMN width SET NOT NULL, ALTER COLUMN height SET NOT NULL;
--rollback ALTER TABLE media_assets ADD CONSTRAINT ck_media_assets_purpose CHECK (purpose IN ('USER_AVATAR','USER_COVER','CREATOR_AVATAR','CREATOR_COVER')), ADD CONSTRAINT ck_media_assets_content_type CHECK (content_type = 'image/jpeg'), ADD CONSTRAINT ck_media_assets_size CHECK (file_size BETWEEN 1 AND 10485760), ADD CONSTRAINT ck_media_assets_dimensions CHECK (width BETWEEN 1 AND 1920 AND height BETWEEN 1 AND 1080), ADD CONSTRAINT ck_media_assets_status CHECK (status = 'READY');
--rollback ALTER TABLE creator_profiles DROP CONSTRAINT uq_creator_profiles_id_owner;
