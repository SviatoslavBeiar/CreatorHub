package com.creatorhub.admin;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.user.AccountAuthorityLock;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Testcontainers
class FirstAdministratorTest {

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private static final String ENCODED_FIXTURE = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    @Autowired private ApplicationContext context;
    @Autowired private UserAccounts accounts;
    @Autowired private AuthSessions sessions;
    @Autowired private AccountAuthorityLock lock;
    @Autowired private AdminAudit audit;
    @Autowired private Clock clock;
    @Autowired private JdbcClient jdbc;
    @Autowired private PlatformTransactionManager transactions;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate users cascade").update();
    }

    @Test
    void normalApplicationHasNoBootstrapRunner() {
        assertThat(context.getBeansOfType(FirstAdministrator.class)).isEmpty();
    }

    @Test
    void invalidMissingAndUnverifiedAccountsCreateNoAdministrator() {
        UUID pending = account("pending_user", false);
        assertThatThrownBy(() -> invoke("invalid")).hasMessageContaining("Specify a UUID");
        assertThatThrownBy(() -> invoke(UUID.randomUUID().toString())).hasMessageContaining("verified active account");
        assertThatThrownBy(() -> invoke(pending.toString())).hasMessageContaining("verified active account");
        assertThat(administrators()).isZero();
        assertThat(bootstrapEvents()).isZero();
    }

    @Test
    void promotionIsAuditedAndRemainsOneShotAfterExceptionalRoleRemoval() {
        UUID operator = account("operator", true);
        UUID other = account("other_user", true);

        invoke(operator.toString());

        assertThat(accounts.findById(operator).orElseThrow().roles())
                .containsExactlyInAnyOrder(GlobalRole.USER, GlobalRole.ADMIN);
        assertThat(jdbc.sql("""
                select target_id from audit_logs where action = 'ADMIN_BOOTSTRAPPED' and actor_user_id is null
                """).query(UUID.class).single()).isEqualTo(operator);
        assertThatThrownBy(() -> invoke(other.toString())).hasMessageContaining("already initialized");
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                accounts.replaceRoles(operator, Set.of(GlobalRole.USER)));
        assertThatThrownBy(() -> invoke(other.toString())).hasMessageContaining("already initialized");
        assertThat(bootstrapEvents()).isOne();
    }

    @Test
    void twoConcurrentBootstrapCommandsPromoteExactlyOneAccount() throws Exception {
        UUID first = account("first_candidate", true);
        UUID second = account("second_candidate", true);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(() -> tryBootstrap(first, start));
            var two = workers.submit(() -> tryBootstrap(second, start));
            start.countDown();
            assertThat(one.get(15, TimeUnit.SECONDS)).isNotEqualTo(two.get(15, TimeUnit.SECONDS));
        }
        assertThat(administrators()).isOne();
        assertThat(bootstrapEvents()).isOne();
    }

    private boolean tryBootstrap(UUID user, CountDownLatch start) throws InterruptedException {
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for the bootstrap race to start.");
        }
        try {
            invoke(user.toString());
            return true;
        } catch (IllegalStateException conflict) {
            assertThat(conflict).hasMessageContaining("already initialized");
            return false;
        }
    }

    private void invoke(String target) {
        var environment = new MockEnvironment().withProperty("creatorhub.bootstrap.user-id", target);
        var command = new FirstAdministrator(context, environment, lock, accounts, sessions, audit, clock);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                command.run(new DefaultApplicationArguments()));
    }

    private UUID account(String username, boolean verify) {
        return new TransactionTemplate(transactions).execute(status -> {
            var account = accounts.create(username + "@example.test", username, username, ENCODED_FIXTURE);
            if (verify) {
                accounts.activate(account.id());
            }
            return account.id();
        });
    }

    private long bootstrapEvents() {
        return jdbc.sql("select count(*) from audit_logs where action = 'ADMIN_BOOTSTRAPPED'")
                .query(Long.class).single();
    }

    private long administrators() {
        return new TransactionTemplate(transactions).execute(status -> accounts.usableAdminCount(clock.instant()));
    }
}
