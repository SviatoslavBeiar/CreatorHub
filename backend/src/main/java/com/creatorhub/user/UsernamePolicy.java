package com.creatorhub.user;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class UsernamePolicy {
    private static final Pattern ASSIGNABLE = Pattern.compile("[a-z0-9_]{3,32}");
    private static final Set<String> RESERVED = Set.of(
            "admin", "administrator", "moderator", "support", "creatorhub", "system", "api", "login",
            "register", "settings", "dashboard", "null", "undefined", "me", "search", "media",
            "username-availability", "by-username");

    private UsernamePolicy() {}

    public static String normalize(String username) {
        if (username == null) {
            return null;
        }
        String stripped = username.strip();
        return stripped.chars().allMatch(character -> character < 128) ? stripped.toLowerCase(Locale.ROOT) : stripped;
    }

    public static boolean isAssignable(String normalized) {
        return normalized != null && ASSIGNABLE.matcher(normalized).matches() && !RESERVED.contains(normalized);
    }
}
