package com.creatorhub.creator;

import java.util.UUID;

public final class CreatorVisibility {

    private CreatorVisibility() {}

    static String activeAccount(String alias) {
        return "(%1$s.status = 'ACTIVE' or (%1$s.status = 'SUSPENDED' and %1$s.suspended_until <= :now))".formatted(alias);
    }

    public static String published(String creatorAlias, String userAlias) {
        return creatorAlias + ".publication_status = 'PUBLISHED' and " + creatorAlias + ".platform_hidden_at is null and "
                + activeAccount(userAlias);
    }

    public static String mediaUrl(UUID id) {
        return id == null ? null : "/api/v1/creators/media/" + id;
    }
}
