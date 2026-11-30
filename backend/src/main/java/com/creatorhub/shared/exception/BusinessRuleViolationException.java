package com.creatorhub.shared.exception;

public class BusinessRuleViolationException extends RuntimeException {

    /**
     * @param publicDetail client-safe explanation of the violated rule
     */
    public BusinessRuleViolationException(String publicDetail) {
        super(publicDetail);
    }
}
