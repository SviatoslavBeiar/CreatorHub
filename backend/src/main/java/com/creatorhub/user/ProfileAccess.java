package com.creatorhub.user;

import java.util.UUID;

public final class ProfileAccess {
    public static final String ACTIVE_ACCOUNT =
            "(u.status = 'ACTIVE' or (u.status = 'SUSPENDED' and u.suspended_until <= :now))";
    public static final String VISIBLE_PROFILE =
            "(p.visibility = 'PUBLIC' or (p.visibility = 'REGISTERED_USERS' and :registered))";

    private ProfileAccess() {}

    public static String mediaUrl(UUID id) {
        return id == null ? null : "/api/v1/users/media/" + id;
    }
}
