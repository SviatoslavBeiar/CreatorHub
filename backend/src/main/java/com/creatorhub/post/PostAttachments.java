package com.creatorhub.post;

import static com.creatorhub.post.PostModels.conflict;
import static com.creatorhub.post.PostModels.invalid;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.creatorhub.medialibrary.LibraryAsset;
import com.creatorhub.medialibrary.LibraryMedia;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;

@Repository
class PostAttachments {
    private final JdbcClient jdbc;
    private final LibraryMedia library;

    PostAttachments(JdbcClient jdbc, LibraryMedia library) {
        this.jdbc = jdbc;
        this.library = library;
    }

    List<Attachment> list(UUID creator, UUID post) {
        List<Stored> links = links(post);
        Map<UUID, LibraryAsset> media = library.listReady(creator, links.stream().map(Stored::asset).toList());
        return links.stream().filter(link -> media.containsKey(link.asset()))
                .map(link -> new Attachment(link.id(), media.get(link.asset()).metadata(), link.caption(), link.altText()))
                .toList();
    }

    LibraryAsset find(UUID creator, UUID post, UUID attachment) {
        return jdbc.sql("select media_id from post_media where id = :id and post_id = :post and creator_id = :creator")
                .param("id", attachment).param("post", post).param("creator", creator)
                .query(UUID.class).optional().flatMap(asset -> library.findReady(creator, asset))
                .orElseThrow(PostModels::missing);
    }

    void replace(UUID creator, UUID post, List<Selection> selections, Instant now) {
        List<UUID> mediaIds = selections.stream().map(Selection::mediaId).toList();
        if (library.listReady(creator, mediaIds).size() != selections.size()) {
            throw conflict("post_media_unavailable", "Select only ready assets from your Media Library.");
        }
        if (!mediaIds.isEmpty() && jdbc.sql("""
                select exists(select 1 from post_media where media_id in (:assets) and post_id <> :post)
                """).param("assets", mediaIds).param("post", post).query(Boolean.class).single()) {
            throw conflict("post_media_already_attached", "An asset is already attached to another post.");
        }
        Map<UUID, Stored> previous = links(post).stream().collect(Collectors.toMap(Stored::asset, Function.identity()));
        jdbc.sql("delete from post_media where post_id = :post").param("post", post).update();
        for (int position = 0; position < selections.size(); position++) {
            Selection item = selections.get(position);
            Stored existing = previous.get(item.mediaId());
            jdbc.sql("""
                    insert into post_media (id, post_id, media_id, creator_id, sort_order, caption, alt_text, created_at)
                    values (:id, :post, :asset, :creator, :position, :caption, :alt, :created)
                    """).param("id", existing == null ? UUID.randomUUID() : existing.id())
                    .param("post", post).param("asset", item.mediaId()).param("creator", creator)
                    .param("position", position).param("caption", item.caption()).param("alt", item.altText())
                    .param("created", existing == null ? now.atOffset(ZoneOffset.UTC) : existing.created()).update();
        }
    }

    static Update parse(JsonNode body) {
        PostInputs.fields(body, Set.of("version", "attachments"), "attachment");
        JsonNode version = body.path("version");
        if (!version.isIntegralNumber() || !version.canConvertToLong()) {
            throw invalid("Provide the last observed post version.");
        }
        JsonNode entries = body.path("attachments");
        if (!entries.isArray() || entries.size() > 10) {
            throw invalid("Provide at most ten ordered attachments.");
        }
        var ids = new HashSet<UUID>();
        var selections = new ArrayList<Selection>(entries.size());
        for (JsonNode entry : entries) {
            PostInputs.fields(entry, Set.of("mediaId", "caption", "altText"), "attachment");
            UUID id = mediaId(entry.path("mediaId"));
            if (!ids.add(id)) {
                throw invalid("Attach each asset only once.");
            }
            selections.add(new Selection(id,
                    entry.has("caption") ? PostInputs.plain(entry.path("caption"), "Caption", 500, true, true) : "",
                    entry.has("altText") ? PostInputs.plain(entry.path("altText"), "Alternative text", 250, true, false) : ""));
        }
        return new Update(PostInputs.version(version.longValue()), List.copyOf(selections));
    }

    private List<Stored> links(UUID post) {
        return jdbc.sql("""
                select id, media_id, caption, alt_text, created_at from post_media
                where post_id = :post order by sort_order
                """).param("post", post).query((row, index) -> new Stored(
                row.getObject("id", UUID.class), row.getObject("media_id", UUID.class), row.getString("caption"),
                row.getString("alt_text"), row.getObject("created_at", OffsetDateTime.class))).list();
    }

    private static UUID mediaId(JsonNode node) {
        String raw = PostInputs.plain(node, "Media ID", 36, false, false);
        try {
            UUID id = UUID.fromString(raw);
            if (id.toString().equalsIgnoreCase(raw)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Report the same validation message for invalid UUIDs.
        }
        throw invalid("Provide a valid media UUID.");
    }

    record Attachment(UUID id, LibraryAsset.Metadata media, String caption, String altText) {}
    record AttachmentState(long version, List<Attachment> attachments) {}
    record Selection(UUID mediaId, String caption, String altText) {}
    record Update(long version, List<Selection> selections) {}
    private record Stored(UUID id, UUID asset, String caption, String altText, OffsetDateTime created) {}
}
