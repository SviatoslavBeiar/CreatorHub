package com.creatorhub.admin;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.user.AccountAuthorityLock;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@Component
@Profile("admin-bootstrap")
class FirstAdministrator implements ApplicationRunner {

    private final ApplicationContext context;
    private final Environment environment;
    private final AccountAuthorityLock writeLock;
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final AdminAudit audit;
    private final Clock clock;

    FirstAdministrator(ApplicationContext context, Environment environment, AccountAuthorityLock writeLock,
                       UserAccounts accounts, AuthSessions sessions, AdminAudit audit, Clock clock) {
        this.context = context;
        this.environment = environment;
        this.writeLock = writeLock;
        this.accounts = accounts;
        this.sessions = sessions;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        if (context instanceof WebApplicationContext) {
            throw new IllegalStateException("Administrator bootstrap requires a non-web application.");
        }
        UUID userId = target();
        writeLock.acquire();
        if (accounts.hasAnyAdmin() || audit.wasBootstrapped()) {
            throw new IllegalStateException("An administrator was already initialized.");
        }
        var account = accounts.lock(userId)
                .filter(user -> user.status() == UserStatus.ACTIVE && user.roles().contains(GlobalRole.USER))
                .orElseThrow(() -> new IllegalStateException("Select an existing, verified active account."));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Set<GlobalRole> roles = EnumSet.copyOf(account.roles());
        roles.add(GlobalRole.ADMIN);
        accounts.replaceRoles(userId, roles);
        long revoked = sessions.revokeForAccount(userId, now);
        audit.append(null, AdminApi.AuditAction.ADMIN_BOOTSTRAPPED, userId, now,
                AdministrationCommands.roleChange(account.roles(), roles, revoked));
    }

    private UUID target() {
        String input = environment.getProperty("creatorhub.bootstrap.user-id");
        try {
            if (input != null && input.length() == 36) {
                return UUID.fromString(input);
            }
        } catch (IllegalArgumentException exception) {
            // Report the missing or invalid UUID without echoing the operator's input.
        }
        throw new IllegalStateException("Specify a UUID using creatorhub.bootstrap.user-id.");
    }
}
