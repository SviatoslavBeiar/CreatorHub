package com.creatorhub.medialibrary;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.creatorhub.medialibrary.LibraryAsset.Category;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class LibraryStore {
    private static final String COLUMNS = """
            select id, category, display_name, content_type, file_size, width, height, storage_key, thumbnail_key,
                   thumbnail_size, created_at, updated_at
            from media_assets
            """;
    private static final String READY = "purpose = 'POST_MEDIA' and status = 'READY'";
    private final JdbcClient jdbc;

    LibraryStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<LibraryAsset.Metadata> list(UUID creator, Category category, String query, int page, int size) {
        return filter(COLUMNS, creator, category, query,
                " order by created_at desc, id desc limit :size offset :offset")
                .param("size", size).param("offset", (long) page * size)
                .query((row, index) -> asset(row).metadata()).list();
    }

    long count(UUID creator, Category category, String query) {
        return filter("select count(*) from media_assets", creator, category, query, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filter(String columns, UUID creator, Category category, String query, String tail) {
        var sql = jdbc.sql(columns + " where creator_id = :creator and " + READY
                + (category == null ? "" : " and category = :category")
                + (query == null ? "" : " and strpos(lower(display_name), lower(:query)) > 0") + tail)
                .param("creator", creator);
        if (category != null) {
            sql.param("category", category.name());
        }
        return query == null ? sql : sql.param("query", query);
    }

    Optional<LibraryAsset> ready(UUID creator, UUID id) {
        return jdbc.sql(COLUMNS + " where creator_id = :creator and id = :id and " + READY)
                .param("creator", creator).param("id", id).query((row, index) -> asset(row)).optional();
    }

    Optional<LibraryAsset> readyForUser(UUID owner, UUID id) {
        return jdbc.sql(COLUMNS + " where owner_id = :owner and id = :id and " + READY)
                .param("owner", owner).param("id", id).query((row, index) -> asset(row)).optional();
    }

    Map<UUID, LibraryAsset> ready(UUID creator, List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql(COLUMNS + " where creator_id = :creator and id in (:ids) and " + READY)
                .param("creator", creator).param("ids", ids).query((row, index) -> asset(row)).list().stream()
                .collect(Collectors.toUnmodifiableMap(item -> item.metadata().id(), Function.identity()));
    }

    Usage usage(UUID creator) {
        return jdbc.sql("""
                select coalesce(sum(file_size + coalesce(thumbnail_size, 0))
                               filter (where status in ('READY','DELETING')), 0) as used,
                       coalesce(sum(file_size + coalesce(thumbnail_size, 0))
                               filter (where status in ('UPLOADING','FAILED')), 0) as reserved
                from media_assets where creator_id = :creator and purpose = 'POST_MEDIA' and status <> 'DELETED'
                """).param("creator", creator).query((row, index) -> new Usage(row.getLong("used"), row.getLong("reserved"))).single();
    }

    void insert(UUID id, UUID creator, UUID owner, Category category, String filename, LibraryUpload.Prepared upload,
                String key, String thumbnailKey, Instant time) {
        jdbc.sql("""
                insert into media_assets(id, creator_id, owner_id, status, purpose, category, display_name, storage_key,
                                         content_type, file_size, width, height, thumbnail_key, thumbnail_size, created_at, updated_at)
                values (:id, :creator, :owner, 'UPLOADING', 'POST_MEDIA', :category, :name, :key, :mime, :size,
                        :width, :height, :thumb, :thumbSize, :now, :now)
                """).param("id", id).param("creator", creator).param("owner", owner)
                .param("category", category.name()).param("name", filename).param("key", key)
                .param("mime", upload.contentType()).param("size", upload.size())
                .param("width", upload.width(), Types.INTEGER).param("height", upload.height(), Types.INTEGER)
                .param("thumb", thumbnailKey, Types.VARCHAR).param("thumbSize", upload.thumbnailSize(), Types.BIGINT)
                .param("now", utc(time)).update();
    }

    boolean lockPending(UUID id) {
        return jdbc.sql("select id from media_assets where id = :id and purpose = 'POST_MEDIA' and status = 'UPLOADING' for update")
                .param("id", id).query(UUID.class).optional().isPresent();
    }

    boolean transition(UUID id, String previous, String next, Instant time) {
        return jdbc.sql("""
                update media_assets set status = :next, updated_at = :now,
                    deleted_at = case when :next = 'DELETED' then :now else null end
                where id = :id and purpose = 'POST_MEDIA' and status = :previous
                """).param("id", id).param("previous", previous).param("next", next).param("now", utc(time)).update() == 1;
    }

    boolean rename(UUID creator, UUID id, String filename, Instant expected, Instant time) {
        return jdbc.sql("""
                update media_assets set display_name = :name, updated_at = greatest(updated_at + interval '1 microsecond', :now)
                where creator_id = :creator and id = :id and updated_at = :expected and
                """ + READY).param("creator", creator).param("id", id).param("name", filename)
                .param("expected", utc(expected)).param("now", utc(time)).update() == 1;
    }

    boolean deleting(UUID creator, UUID id) {
        return jdbc.sql("""
                select exists(select 1 from media_assets where id = :id and creator_id = :creator
                    and purpose = 'POST_MEDIA' and status = 'DELETING')
                """).param("id", id).param("creator", creator).query(Boolean.class).single();
    }

    boolean referenced(UUID id) {
        return jdbc.sql("select exists(select 1 from post_media where media_id = :id)")
                .param("id", id).query(Boolean.class).single();
    }

    List<UUID> cleanupCandidates(Instant expired, Instant retryBefore) {
        return jdbc.sql("""
                select id from media_assets where purpose = 'POST_MEDIA'
                    and ((status = 'UPLOADING' and updated_at <= :expired)
                        or (status in ('FAILED','DELETING') and updated_at <= :retry))
                order by updated_at, id limit 20
                """).param("expired", utc(expired)).param("retry", utc(retryBefore)).query(UUID.class).list();
    }

    Optional<Cleanup> lockCleanup(UUID id, Instant expired, Instant retryBefore) {
        return jdbc.sql("""
                select id, creator_id, status, storage_key, thumbnail_key from media_assets where id = :id and purpose = 'POST_MEDIA'
                    and ((status = 'UPLOADING' and updated_at <= :expired)
                        or (status in ('FAILED','DELETING') and updated_at <= :retry))
                    and not exists(select 1 from post_media where media_id = :id) for update skip locked
                """).param("id", id).param("expired", utc(expired)).param("retry", utc(retryBefore))
                .query((row, index) -> new Cleanup(row.getObject("id", UUID.class), row.getObject("creator_id", UUID.class),
                        row.getString("status"), row.getString("storage_key"), row.getString("thumbnail_key"))).optional();
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static LibraryAsset asset(ResultSet row) throws SQLException {
        String thumb = row.getString("thumbnail_key");
        var metadata = new LibraryAsset.Metadata(row.getObject("id", UUID.class),
                Category.valueOf(row.getString("category")), row.getString("display_name"), row.getString("content_type"),
                row.getLong("file_size"), row.getObject("width", Integer.class), row.getObject("height", Integer.class),
                thumb != null, row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("updated_at", OffsetDateTime.class).toInstant());
        return new LibraryAsset(metadata, row.getString("storage_key"), thumb, row.getObject("thumbnail_size", Long.class));
    }

    record Usage(long used, long reserved) {}
    record Cleanup(UUID id, UUID creator, String status, String key, String thumbnail) {}
}
