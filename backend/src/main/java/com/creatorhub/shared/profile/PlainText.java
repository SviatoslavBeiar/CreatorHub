package com.creatorhub.shared.profile;

public final class PlainText {
    private PlainText() {}

    public static String stripWhitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && whitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && whitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean whitespace(char value) {
        return Character.isSpaceChar(value) || value >= '\t' && value <= '\r' || value == 0x85;
    }
}
