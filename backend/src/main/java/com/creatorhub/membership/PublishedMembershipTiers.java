package com.creatorhub.membership;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class PublishedMembershipTiers {
    private final JdbcClient jdbc;

    PublishedMembershipTiers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean containsAll(UUID creator, List<UUID> tierIds) {
        if (tierIds.isEmpty()) {
            return true;
        }
        return jdbc.sql("""
                select count(*)
                from membership_tiers
                where creator_id = :creator and status = 'PUBLISHED' and id in (:tiers)
                """).param("creator", creator).param("tiers", tierIds).query(Long.class).single() == tierIds.size();
    }
}
