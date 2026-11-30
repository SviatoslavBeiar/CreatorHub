package com.creatorhub.shared.exception;

public class ConflictException extends RuntimeException {

    /**
     * @param publicDetail client-safe explanation of the conflict
     */
    public ConflictException(String publicDetail) {
        super(publicDetail);
    }
}
