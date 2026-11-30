package com.creatorhub.shared.exception;

public class ResourceNotFoundException extends RuntimeException {

    /**
     * @param publicDetail client-safe explanation of the missing resource
     */
    public ResourceNotFoundException(String publicDetail) {
        super(publicDetail);
    }
}
