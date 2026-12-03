package com.creatorhub.medialibrary;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class LibraryProblems {
    private LibraryProblems() {}

    static ApiProblem missing() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "media_not_found", "This media is unavailable.");
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", message);
    }

    static ApiProblem unsupported() {
        return new ApiProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "media_type_unsupported",
                "The file must match its selected category and supported extension and format.");
    }

    static ApiProblem tooLarge() {
        return new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "media_too_large", "This file exceeds the selected category's limit.");
    }

    static ApiProblem conflict(String code, String message) {
        return new ApiProblem(HttpStatus.CONFLICT, code, message);
    }

    static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "media_unavailable", "Media storage is temporarily unavailable.");
    }
}
