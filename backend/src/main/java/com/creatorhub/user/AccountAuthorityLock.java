package com.creatorhub.user;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AccountAuthorityLock {

    // Keep this key stable so all application instances serialize administrative writes.
    private static final long LOCK_KEY = 0x43524541544F5248L;

    private final JdbcClient jdbc;

    AccountAuthorityLock(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void acquire() {
        jdbc.sql("select pg_advisory_xact_lock(?)").param(LOCK_KEY).query((row, count) -> true).single();
    }
}
