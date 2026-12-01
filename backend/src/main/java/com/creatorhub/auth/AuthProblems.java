package com.creatorhub.auth;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class AuthProblems {

    private AuthProblems() {}

    static ApiProblem credentials() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_credentials", "The email or password is incorrect, or the account cannot sign in.");
    }

    static ApiProblem currentPassword() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_current_password", "The current password did not match.");
    }

    static ApiProblem session() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "This session is unavailable. Sign in again.");
    }

    static ApiProblem concurrentRefresh() {
        return new ApiProblem(HttpStatus.CONFLICT, "refresh_in_progress", "This session was just refreshed. Try again shortly.");
    }

    static ApiProblem username() {
        return new ApiProblem(HttpStatus.CONFLICT, "username_unavailable", "That username is unavailable.");
    }

    static ApiProblem token() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_token", "This link is invalid or has already been used.");
    }

    static ApiProblem expiredToken() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "expired_token", "This link has expired. Request a fresh link.");
    }

    static ApiProblem sessionNotFound() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "session_not_found", "That session was not found.");
    }

    static ApiProblem validation(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", message);
    }
}
