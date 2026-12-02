package com.creatorhub.creator;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class CreatorProblems {

    private CreatorProblems() {}

    static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "creator_not_found", "This creator page is unavailable.");
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", message);
    }

    static ApiProblem conflict(String code, String message) {
        return new ApiProblem(HttpStatus.CONFLICT, code, message);
    }

    static ApiProblem invalidSession() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
    }
}
