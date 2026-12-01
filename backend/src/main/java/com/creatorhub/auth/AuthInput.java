package com.creatorhub.auth;

import java.text.Normalizer;
import java.util.Locale;

final class AuthInput {

    private AuthInput() {}

    static String email(String value) {
        return value == null ? null : Normalizer.normalize(value.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    static String username(String value) {
        return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
    }

    static void validateNewPassword(String password, String confirmation) {
        int length = password.codePointCount(0, password.length());
        if (length < 12 || length > 128 || password.codePoints().anyMatch(AuthInput::unpairedSurrogate)) {
            throw AuthProblems.validation("Use a password with 12 to 128 characters.");
        }
        if (!password.equals(confirmation)) {
            throw AuthProblems.validation("The password and confirmation must match.");
        }
    }

    private static boolean unpairedSurrogate(int codePoint) {
        return codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
    }
}
