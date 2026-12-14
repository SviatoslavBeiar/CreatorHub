package com.creatorhub;

import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserStatus;
import com.creatorhub.user.entity.Role;
import com.creatorhub.user.entity.UserAccount;
import com.creatorhub.user.entity.UserProfile;
import com.creatorhub.user.repository.RoleRepository;
import com.creatorhub.user.repository.UserProfileRepository;
import com.creatorhub.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@Transactional
class CreatorHubApplicationTest {

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private static final String PASSWORD_HASH = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final JdbcClient jdbc;
    private final UserRepository users;
    private final RoleRepository roles;
    private final UserProfileRepository profiles;
    private final EntityManager entityManager;

    @Autowired
    CreatorHubApplicationTest(JdbcClient jdbc, UserRepository users, RoleRepository roles,
                              UserProfileRepository profiles, EntityManager entityManager) {
        this.jdbc = jdbc;
        this.users = users;
        this.roles = roles;
        this.profiles = profiles;
        this.entityManager = entityManager;
    }

    @Test
    void appliesAuthenticationMigrationsAndSeedsRolesOnPostgres() {
        String baselineTag = jdbc.sql("select tag from databasechangelog where id = :id")
                .param("id", "001-baseline")
                .query(String.class)
                .single();

        assertThat(baselineTag).isEqualTo("foundation");
        assertThat(jdbc.sql("select id from databasechangelog order by orderexecuted").query(String.class).list())
                .containsExactly("001-baseline", "002-user-tables", "002-global-roles", "003-auth-token-tables",
                        "004-auth-sessions", "005-session-order", "006-authorization", "007-user-profiles",
                        "008-creator-profiles", "009-membership-tiers", "010-posts", "011-advanced-media",
                        "012-stripe-connect", "013-stripe-checkout", "014-stripe-initial-payment",
                        "015-stripe-subscription-lifecycle", "016-stripe-entitlement-evidence", "017-community-engagement",
                        "018-notifications", "019-creator-analytics", "020-moderation", "021-platform-visibility");
        assertThat(jdbc.sql("""
                select table_name from information_schema.tables
                where table_schema = 'public' and table_type = 'BASE TABLE'
                """).query(String.class).list()).containsExactlyInAnyOrder(
                "databasechangelog", "databasechangeloglock", "users", "roles", "user_roles", "user_profiles",
                "auth_sessions", "refresh_tokens", "email_verification_tokens", "password_reset_tokens",
                "account_restrictions", "audit_logs", "user_social_links", "media_assets",
                "creator_profiles", "creator_categories", "creator_category_assignments", "creator_social_links",
                "creator_follows", "creator_membership_settings", "membership_tiers", "tier_prices", "tier_benefits",
                "posts", "post_tiers", "post_tags", "post_media", "creator_stripe_accounts", "stripe_webhook_events",
                "stripe_products", "stripe_prices", "stripe_customers", "checkout_sessions", "stripe_subscriptions",
                "stripe_initial_payments", "stripe_platform_webhook_events", "stripe_subscription_operations",
                "stripe_invoices", "stripe_recurring_payments", "stripe_paid_periods",
                "comments", "post_likes", "comment_likes", "post_bookmarks", "outbox_events", "notifications",
                "notification_preferences", "notification_deliveries", "moderation_cases", "content_reports", "moderation_actions");
        assertThat(jdbc.sql("select name from roles").query(String.class).list())
                .containsExactlyInAnyOrder("USER", "CREATOR", "MODERATOR", "ADMIN");
        assertThat(jdbc.sql("select count(*) from users").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from creator_stripe_accounts").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from stripe_webhook_events").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from checkout_sessions").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from stripe_platform_webhook_events").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("show timezone").query(String.class).single()).isEqualTo("UTC");
        assertThat(jdbc.sql("""
                select collation_name from information_schema.columns
                where table_schema = 'public' and table_name = 'users' and column_name in ('email', 'username')
                """).query(String.class).list()).containsExactlyInAnyOrder("pg_unicode_fast", "C");
    }

    @Test
    void persistsProfilesAndExplicitRolesAndFindsAccountsWithoutCaseSensitivity() {
        UserAccount account = register("Alice@example.test", "Alice_Writes");
        assertThat(account.getRoles()).containsExactly(GlobalRole.USER);
        assertThat(account.getStatus()).isEqualTo(UserStatus.PENDING_VERIFICATION);

        Role admin = requiredRole(GlobalRole.ADMIN);
        account.grantRole(admin);
        account.grantRole(admin);
        users.saveAndFlush(account);
        profiles.saveAndFlush(new UserProfile(account, "Alice", null));
        entityManager.clear();

        UserAccount reloaded = users.findByEmail("aLiCe@EXAMPLE.TEST").orElseThrow();
        assertThat(reloaded.getId()).isEqualTo(account.getId());
        assertThat(users.findByUsername("alice_WRITES").orElseThrow().getId()).isEqualTo(account.getId());
        assertThat(reloaded.getRoles()).containsExactlyInAnyOrder(GlobalRole.USER, GlobalRole.ADMIN);
        assertThat(reloaded.getCreatedAt()).isNotNull();
        assertThat(reloaded.getUpdatedAt()).isAfterOrEqualTo(reloaded.getCreatedAt());
        assertThat(profiles.findByUserId(account.getId()).orElseThrow().getDisplayName()).isEqualTo("Alice");
    }

    @Test
    void accountCreationRejectsPrivilegedRolesAndPlaintext() {
        assertThatThrownBy(() -> UserAccount.register("one@example.test", "sample_one", PASSWORD_HASH,
                requiredRole(GlobalRole.ADMIN))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UserAccount.register("one@example.test", "sample_one", "not-an-encoded-hash",
                requiredRole(GlobalRole.USER))).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "identity@EXAMPLE.TEST, different_user, ux_users_email_lower",
            "different@example.test, identity_USER, ux_users_username_lower"
    })
    void databaseRejectsCaseOnlyDuplicateIdentity(String email, String username, String index) {
        register("Identity@example.test", "Identity_User");

        assertThatThrownBy(() -> register(email, username))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining(index);
    }

    @Test
    void databaseRejectsDuplicateRoleAssignment() {
        UserAccount account = register("roles@example.test", "role_test");
        UUID userRole = userRoleId();

        assertThatThrownBy(() -> jdbc.sql("insert into user_roles (user_id, role_id) values (?, ?)")
                .params(account.getId(), userRole).update()).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_user_roles_user_role");
    }

    @Test
    void databaseRejectsOrphanedRoleAssignment() {
        UUID userRole = userRoleId();

        assertThatThrownBy(() -> jdbc.sql("insert into user_roles (user_id, role_id) values (?, ?)")
                .params(UUID.randomUUID(), userRole).update()).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_user_roles_user");
    }

    @Test
    void databaseRestrictsDeletingAnAssignedRole() {
        register("restrict@example.test", "restrict_test");

        assertThatThrownBy(() -> jdbc.sql("delete from roles where name = 'USER'").update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_user_roles_role");
    }

    @Test
    void databaseCascadesWhenDeletingAnAccount() {
        UUID id = register("cascade@example.test", "cascade_test").getId();
        UUID familyId = UUID.randomUUID();
        jdbc.sql("insert into user_profiles (user_id, display_name) values (?, ?)").params(id, "Delete me").update();
        jdbc.sql("""
                insert into auth_sessions (id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (:family, :user, :family, current_timestamp, current_timestamp + interval '1 day', current_timestamp)
                """).param("family", familyId).param("user", id).update();
        jdbc.sql("""
                insert into refresh_tokens (user_id, family_id, token_hash, expires_at)
                values (?, ?, repeat('a', 64), current_timestamp + interval '1 day')
                """).params(id, familyId).update();
        jdbc.sql("""
                insert into email_verification_tokens (user_id, token_hash, expires_at)
                values (?, repeat('b', 64), current_timestamp + interval '1 day')
                """).param(id).update();
        jdbc.sql("""
                insert into password_reset_tokens (user_id, token_hash, expires_at)
                values (?, repeat('c', 64), current_timestamp + interval '1 day')
                """).param(id).update();

        assertThat(jdbc.sql("delete from users where id = ?").param(id).update()).isOne();
        assertThat(jdbc.sql("""
                select exists (select 1 from user_roles where user_id = :id)
                    or exists (select 1 from user_profiles where user_id = :id)
                    or exists (select 1 from auth_sessions where user_id = :id)
                    or exists (select 1 from refresh_tokens where user_id = :id)
                    or exists (select 1 from email_verification_tokens where user_id = :id)
                    or exists (select 1 from password_reset_tokens where user_id = :id)
                """).param("id", id).query(Boolean.class).single()).isFalse();
    }

    @Test
    void databaseRejectsMalformedTokenDigests() {
        UUID id = register("digest@example.test", "digest_test").getId();

        assertThatThrownBy(() -> jdbc.sql("""
                insert into password_reset_tokens (user_id, token_hash, expires_at)
                values (?, 'raw-token-value', current_timestamp + interval '5 minutes')
                """).param(id).update()).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_password_reset_tokens_hash");
    }

    @Test
    void databaseRejectsPlaintextInThePasswordHashColumn() {
        assertThatThrownBy(() -> jdbc.sql("""
                insert into users (email, username, password_hash) values (?, ?, ?)
                """).params("password@example.test", "password_test", "not-an-encoded-hash").update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_password_hash");
    }

    private UserAccount register(String email, String username) {
        return users.saveAndFlush(UserAccount.register(email, username, PASSWORD_HASH, requiredRole(GlobalRole.USER)));
    }

    private Role requiredRole(GlobalRole role) {
        return roles.findByName(role).orElseThrow();
    }

    private UUID userRoleId() {
        return jdbc.sql("select id from roles where name = 'USER'").query(UUID.class).single();
    }
}
