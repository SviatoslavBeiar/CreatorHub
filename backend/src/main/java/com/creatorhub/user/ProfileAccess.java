package com.creatorhub.user;

import java.util.UUID;

final class ProfileAccess {
    static final String ACTIVE_ACCOUNT =
            "(u.status = 'ACTIVE' or (u.status = 'SUSPENDED' and u.suspended_until <= :now))";
    static final String VISIBLE_PROFILE =
            "(p.visibility = 'PUBLIC' or (p.visibility = 'REGISTERED_USERS' and :registered))";

    private ProfileAccess() {}

    static String mediaUrl(UUID id) {
        return id == null ? null : "/api/v1/users/media/" + id;
    }
}
