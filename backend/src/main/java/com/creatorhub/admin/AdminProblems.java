package com.creatorhub.admin;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class AdminProblems {

    private AdminProblems() {}

    static ApiProblem unavailableUser() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "user_not_found", "The requested account was not found.");
    }

    static ApiProblem invalidSession() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
    }

    static ApiProblem conflict(String code, String message) {
        return new ApiProblem(HttpStatus.CONFLICT, code, message);
    }

    static ApiProblem invalid(String code, String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, code, message);
    }
}
