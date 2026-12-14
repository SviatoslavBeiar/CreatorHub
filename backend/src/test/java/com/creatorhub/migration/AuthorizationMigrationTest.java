package com.creatorhub.migration;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class AuthorizationMigrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";
    private static final String FIXTURE_DIGEST = "{test}fixture-digest-unused-for-authentication";
    private static final UUID ACTIVE_USER = UUID.randomUUID();
    private static final UUID LEGACY_SUSPENDED_USER = UUID.randomUUID();
    private static final UUID ACTIVE_SESSION = UUID.randomUUID();
    private static final UUID ACTIVE_REFRESH_TOKEN = UUID.randomUUID();
    private static final UUID PERSONAL_AVATAR = UUID.randomUUID();
    private static final UUID CREATOR_AVATAR = UUID.randomUUID();
    private static final UUID EXISTING_CREATOR = UUID.randomUUID();
    private static final UUID EXISTING_TIER = UUID.randomUUID();
    private static final UUID EXISTING_PRICE = UUID.randomUUID();
    private static final UUID EXISTING_POST = UUID.randomUUID();
    private static final UUID EXISTING_ATTACHMENT = UUID.randomUUID();
    private static final UUID EXISTING_CHECKOUT = UUID.randomUUID();
    private static final UUID EXISTING_SUBSCRIPTION = UUID.randomUUID();
    private static final UUID EXISTING_COMMENT = UUID.randomUUID();

    private static JdbcClient jdbc;

    @BeforeAll
    static void upgradePopulatedDatabaseThroughPhaseEleven() throws Exception {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = JdbcClient.create(source);

        try (var connection = source.getConnection();
             var resources = new ClassLoaderResourceAccessor();
             var liquibase = new Liquibase(CHANGELOG, resources, new JdbcConnection(connection))) {
            liquibase.update(6, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            JdbcClient phaseTwo = JdbcClient.create(new SingleConnectionDataSource(connection, true));

            assertThat(phaseTwo.sql("select id from databasechangelog order by orderexecuted").query(String.class).list())
                    .containsExactly("001-baseline", "002-user-tables", "002-global-roles", "003-auth-token-tables",
                            "004-auth-sessions", "005-session-order");
            assertThat(phaseTwo.sql("select to_regclass('account_restrictions') is null").query(Boolean.class).single())
                    .isTrue();

            insertAccount(phaseTwo, ACTIVE_USER, "migration_active", "ACTIVE");
            insertAccount(phaseTwo, LEGACY_SUSPENDED_USER, "migration_suspended", "SUSPENDED");
            phaseTwo.sql("""
                    insert into user_roles (user_id, role_id)
                    select ?, id from roles where name in ('USER', 'MODERATOR')
                    """).param(ACTIVE_USER).update();
            phaseTwo.sql("insert into user_profiles (user_id, display_name) values (?, 'Migration fixture')")
                    .param(ACTIVE_USER).update();
            phaseTwo.sql("""
                    insert into auth_sessions (id, user_id, family_id, created_at, expires_at, last_activity_at)
                    values (?, ?, ?, current_timestamp, current_timestamp + interval '1 day', current_timestamp)
                    """).params(ACTIVE_SESSION, ACTIVE_USER, ACTIVE_SESSION).update();
            phaseTwo.sql("""
                    insert into refresh_tokens (id, user_id, family_id, token_hash, expires_at)
                    values (?, ?, ?, repeat('a', 64), current_timestamp + interval '1 day')
                    """).params(ACTIVE_REFRESH_TOKEN, ACTIVE_USER, ACTIVE_SESSION).update();

            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            assertThat(phaseTwo.sql("select to_regclass('media_assets') is null").query(Boolean.class).single())
                    .isTrue();
            phaseTwo.sql("""
                    insert into user_roles (user_id, role_id)
                    select ?, id from roles where name = 'ADMIN'
                    """).param(ACTIVE_USER).update();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("""
                    insert into media_assets (id, owner_id, storage_key, purpose, content_type, file_size, width, height)
                    values (?, ?, 'profiles/migration-fixture.jpg', 'USER_AVATAR', 'image/jpeg', 200, 64, 64)
                    """).params(PERSONAL_AVATAR, ACTIVE_USER).update();
            phaseTwo.sql("update user_profiles set avatar_id = ? where user_id = ?")
                    .params(PERSONAL_AVATAR, ACTIVE_USER).update();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("""
                    insert into creator_profiles(id, user_id, slug, display_name, onboarding_rules_version, onboarding_accepted_at)
                    values (?, ?, 'existing-creator', 'Existing Creator Studio', 'creator-guidelines-v1', now())
                    """).params(EXISTING_CREATOR, ACTIVE_USER).update();
            assertThat(phaseTwo.sql("select to_regclass('membership_tiers') is null").query(Boolean.class).single())
                    .isTrue();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            assertThat(phaseTwo.sql("select count(*) from membership_tiers").query(Long.class).single()).isZero();
            assertThat(phaseTwo.sql("select count(*) from tier_prices").query(Long.class).single()).isZero();
            assertThat(phaseTwo.sql("select to_regclass('posts') is null").query(Boolean.class).single()).isTrue();
            phaseTwo.sql("insert into creator_membership_settings (creator_id, currency) values (?, 'USD')")
                    .param(EXISTING_CREATOR).update();
            phaseTwo.sql("""
                    insert into membership_tiers (id, creator_id, name, description, sort_order)
                    values (?, ?, 'Established tier', 'An existing offer', 0)
                    """).params(EXISTING_TIER, EXISTING_CREATOR).update();
            phaseTwo.sql("""
                    insert into tier_prices (id, tier_id, creator_id, currency, billing_interval, amount_minor, version_number)
                    values (?, ?, ?, 'USD', 'MONTHLY', 1200, 1)
                    """).params(EXISTING_PRICE, EXISTING_TIER, EXISTING_CREATOR).update();
            phaseTwo.sql("update membership_tiers set status = 'PUBLISHED', first_published_at = now() where id = ?")
                    .param(EXISTING_TIER).update();
            phaseTwo.sql("""
                    insert into tier_benefits (tier_id, description, sort_order) values (?, 'Subscriber notes', 0)
                    """).param(EXISTING_TIER).update();
            phaseTwo.sql("insert into creator_follows (follower_user_id, creator_id) values (?, ?)")
                    .params(LEGACY_SUSPENDED_USER, EXISTING_CREATOR).update();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("""
                    insert into media_assets (id, owner_id, storage_key, purpose, content_type, file_size, width, height)
                    values (?, ?, 'profiles/migration-creator-avatar.jpg', 'CREATOR_AVATAR', 'image/jpeg', 200, 64, 64)
                    """).params(CREATOR_AVATAR, ACTIVE_USER).update();
            phaseTwo.sql("update creator_profiles set avatar_media_id = ? where id = ?")
                    .params(CREATOR_AVATAR, EXISTING_CREATOR).update();
            phaseTwo.sql("""
                    insert into posts (id, creator_id, slug, title, teaser, content, status, audience,
                                       first_published_at, published_at, version)
                    values (?, ?, 'existing-post', 'Existing post', 'Public migration teaser',
                        '[{"type":"paragraph","spans":[{"text":"Synthetic migration fixture"}]}]'::jsonb,
                        'PUBLISHED', 'SELECTED_TIERS', now(), now(), 3)
                    """).params(EXISTING_POST, EXISTING_CREATOR).update();
            phaseTwo.sql("insert into post_tiers (post_id, tier_id, creator_id) values (?, ?, ?)")
                    .params(EXISTING_POST, EXISTING_TIER, EXISTING_CREATOR).update();
            phaseTwo.sql("insert into post_tags (post_id, tag, sort_order) values (?, 'fixture', 0)")
                    .param(EXISTING_POST).update();
            assertThat(phaseTwo.sql("select to_regclass('post_media') is null").query(Boolean.class).single()).isTrue();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            assertThat(phaseTwo.sql("select to_regclass('creator_stripe_accounts') is null")
                    .query(Boolean.class).single()).isTrue();
            phaseTwo.sql("""
                    insert into media_assets (id, owner_id, creator_id, storage_key, purpose, content_type,
                                              file_size, category, display_name)
                    values (?, ?, ?, 'library/migration-attachment.txt', 'POST_MEDIA', 'text/plain',
                            42, 'DOCUMENT', 'migration-attachment.txt')
                    """).params(EXISTING_ATTACHMENT, ACTIVE_USER, EXISTING_CREATOR).update();
            phaseTwo.sql("""
                    insert into post_media (post_id, media_id, creator_id, sort_order, caption)
                    values (?, ?, ?, 0, 'Existing attachment')
                    """).params(EXISTING_POST, EXISTING_ATTACHMENT, EXISTING_CREATOR).update();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("""
                    insert into creator_stripe_accounts
                      (id, creator_id, environment, platform_account_id, stripe_account_id, country, status, created_at, updated_at)
                    values (gen_random_uuid(), ?, 'sandbox', 'acct_MigrationPlatform', 'acct_MigrationCreator', 'PL',
                            'ONBOARDING_REQUIRED', now(), now())
                    """).param(EXISTING_CREATOR).update();
            phaseTwo.sql("""
                    insert into stripe_webhook_events
                      (id, environment, platform_account_id, stripe_event_id, event_type, stripe_account_id,
                       status, attempts, received_at, last_attempt_at, processed_at)
                    values (gen_random_uuid(), 'sandbox', 'acct_MigrationPlatform', 'evt_MigrationConnect',
                            'account.updated', 'acct_MigrationCreator', 'PROCESSED', 1, now(), now(), now())
                    """).update();
            liquibase.update(2, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("""
                    insert into stripe_products values
                    (gen_random_uuid(), ?, 'acct_MigrationPlatform', 'sandbox', 'prod_Migration', 'Established tier', now())
                    """).param(EXISTING_TIER).update();
            phaseTwo.sql("""
                    insert into stripe_prices
                    select gen_random_uuid(), tier_id, ?, id, platform_account_id, environment,
                        'price_Migration', 1200, 'USD', 'MONTHLY', now()
                    from stripe_products where stripe_product_id = 'prod_Migration'
                    """).param(EXISTING_PRICE).update();
            phaseTwo.sql("""
                    insert into stripe_customers values
                    (gen_random_uuid(), ?, 'acct_MigrationPlatform', 'sandbox', 'cus_Migration', now())
                    """).param(LEGACY_SUSPENDED_USER).update();
            phaseTwo.sql("""
                    insert into checkout_sessions (id, subscriber_user_id, creator_id, tier_id, tier_price_id,
                        platform_account_id, environment, stripe_customer_id, stripe_price_id, destination_account_id,
                        stripe_session_id, creator_slug, creator_name, tier_name, amount_minor, currency, billing_interval,
                        fee_percent, status, success_url, cancel_url, created_at, updated_at, expires_at, paid_at,
                        provider_create_started_at, subscription_status)
                    values (?, ?, ?, ?, ?, 'acct_MigrationPlatform', 'sandbox', 'cus_Migration', 'price_Migration',
                        'acct_MigrationCreator', 'cs_test_Migration', 'existing-creator', 'Existing Creator',
                        'Established tier', 1200, 'USD', 'MONTHLY', 10, 'PAYMENT_CONFIRMED',
                        'http://localhost/checkout/success', 'http://localhost/checkout/cancel',
                        now(), now(), now() + interval '1 hour', now(), now(), 'active')
                    """).params(EXISTING_CHECKOUT, LEGACY_SUSPENDED_USER, EXISTING_CREATOR, EXISTING_TIER, EXISTING_PRICE).update();
            phaseTwo.sql("""
                    insert into stripe_subscriptions values
                    (?, ?, 'sandbox', 'acct_MigrationPlatform', 'sub_Migration', 'active', 'CONFIRMED', now(), now())
                    """).params(EXISTING_SUBSCRIPTION, EXISTING_CHECKOUT).update();
            phaseTwo.sql("""
                    insert into stripe_initial_payments values (gen_random_uuid(), ?, 'sandbox', 'acct_MigrationPlatform',
                        'in_Migration', 'inpay_Migration', 'pi_Migration', 'ch_Migration', 'tr_Migration', 'fee_Migration',
                        1200, 'USD', 120, now(), now())
                    """).param(EXISTING_SUBSCRIPTION).update();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("""
                    with renewal as (
                        insert into stripe_invoices (id, subscription_id, environment, platform_account_id, stripe_invoice_id,
                            status, billing_reason, currency, amount_due_minor, amount_paid_minor, amount_remaining_minor,
                            payment_state, period_start, period_end, paid_at, last_synced_at)
                        values (gen_random_uuid(), ?, 'sandbox', 'acct_MigrationPlatform', 'in_MigrationRenewal',
                            'paid', 'subscription_cycle', 'USD', 1200, 1200, 0, 'PAID',
                            '2026-01-01T00:00:00Z', '2026-02-01T00:00:00Z', '2026-01-01T00:00:00Z', now())
                        returning id, subscription_id, period_start, period_end
                    ) insert into stripe_paid_periods (invoice_id, subscription_id, period_start, period_end, verified_at)
                    select id, subscription_id, period_start, period_end, now() from renewal
                    """).param(EXISTING_SUBSCRIPTION).update();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            assertThat(phaseTwo.sql("select id from databasechangelog order by orderexecuted desc limit 1")
                    .query(String.class).single()).isEqualTo("016-stripe-entitlement-evidence");
            assertThat(phaseTwo.sql("select to_regclass('comments') is null").query(Boolean.class).single()).isTrue();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("insert into comments(id,post_id,author_id,body,created_at) values(?,?,?,'An existing comment',now())")
                    .params(EXISTING_COMMENT, EXISTING_POST, ACTIVE_USER).update();
            phaseTwo.sql("insert into post_bookmarks(post_id,user_id,saved_at) values(?,?,now())")
                    .params(EXISTING_POST, ACTIVE_USER).update();
            assertThat(phaseTwo.sql("select to_regclass('outbox_events') is null").query(Boolean.class).single()).isTrue();
            liquibase.update(1, new Contexts(), new LabelExpression());
            connection.setAutoCommit(true);
            phaseTwo.sql("insert into post_likes(post_id,user_id) values (?,?)").params(EXISTING_POST, ACTIVE_USER).update();
            phaseTwo.sql("""
                    with event as (
                        insert into outbox_events(id,kind,schema_version,resource_id,recipient_id,dedup_key,occurred_at,next_attempt_at)
                        values(gen_random_uuid(),'COMMENT_CREATED',1,?,?,'migration-notification',now(),now()) returning id,recipient_id
                    ) insert into notifications(id,recipient_id,event_id,category)
                    select gen_random_uuid(),recipient_id,id,'COMMUNITY' from event
                    """).params(EXISTING_COMMENT, ACTIVE_USER).update();
            liquibase.update(new Contexts(), new LabelExpression());
        }
    }

    @Test
    void preservesAccountsRolesProfilesAndSessionsFromPhaseTwo() {
        assertThat(jdbc.sql("select id from databasechangelog order by orderexecuted desc limit 1")
                .query(String.class).single()).isEqualTo("021-platform-visibility");
        assertThat(jdbc.sql("""
                select p.platform_hidden_at is null and c.platform_hidden_at is null and m.platform_hidden_at is null
                from posts p join creator_profiles c on c.id = p.creator_id join comments m on m.post_id = p.id
                where p.id = :post and m.id = :comment
                """).param("post", EXISTING_POST).param("comment", EXISTING_COMMENT).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("select status from users where id = ? and suspended_until is null")
                .param(ACTIVE_USER).query(String.class).single()).isEqualTo("ACTIVE");
        assertThat(jdbc.sql("select status from users where id = ? and suspended_until is null")
                .param(LEGACY_SUSPENDED_USER).query(String.class).single()).isEqualTo("SUSPENDED");
        assertThat(jdbc.sql("""
                select r.name from roles r join user_roles ur on ur.role_id = r.id where ur.user_id = ?
                """).param(ACTIVE_USER).query(String.class).list()).containsExactlyInAnyOrder("USER", "MODERATOR", "ADMIN");
        assertThat(jdbc.sql("select display_name from user_profiles where user_id = ?")
                .param(ACTIVE_USER).query(String.class).single()).isEqualTo("Migration fixture");
        assertThat(jdbc.sql("select visibility from user_profiles where user_id = ?")
                .param(ACTIVE_USER).query(String.class).single()).isEqualTo("PRIVATE");
        assertThat(jdbc.sql("select display_name from user_profiles where user_id = ?")
                .param(LEGACY_SUSPENDED_USER).query(String.class).single()).isEqualTo("migration_suspended");
        assertThat(jdbc.sql("""
                select exists (
                    select 1 from auth_sessions s join refresh_tokens t using (user_id, family_id)
                    where s.id = ? and t.id = ? and s.revoked_at is null and t.revoked_at is null
                )
                """).params(ACTIVE_SESSION, ACTIVE_REFRESH_TOKEN).query(Boolean.class).single()).isTrue();
    }

    @Test
    void backfillsTheKnownInitialInvoiceWithoutInventingServicePeriods() {
        assertThat(jdbc.sql("""
                select concat(i.payment_state, ':', i.amount_paid_minor, ':', i.currency, ':', s.reconciliation_status)
                from stripe_invoices i join stripe_subscriptions s on s.id = i.subscription_id
                where s.id = ? and s.checkout_id = ? and stripe_invoice_id = 'in_Migration'
                  and i.paid_at is not null and i.created_at is null and i.period_start is null and i.period_end is null
                """).params(EXISTING_SUBSCRIPTION, EXISTING_CHECKOUT).query(String.class).single()).isEqualTo("PAID:1200:USD:PENDING");
        assertThat(jdbc.sql("""
                select count(*) from stripe_paid_periods p join stripe_invoices i on i.id = p.invoice_id
                where p.subscription_id = ? and i.stripe_invoice_id = 'in_Migration'
                """)
                .param(EXISTING_SUBSCRIPTION).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select amount_minor from stripe_initial_payments where subscription_id = ?")
                .param(EXISTING_SUBSCRIPTION).query(Long.class).single()).isEqualTo(1200L);
    }

    @Test
    void preservesPhaseElevenPaidPeriodsWithoutInventingFinancialValidity() {
        assertThat(jdbc.sql("""
                select financial_validity from stripe_invoices i join stripe_paid_periods p on p.invoice_id = i.id
                where i.subscription_id = ? and i.stripe_invoice_id = 'in_MigrationRenewal'
                    and p.period_start = '2026-01-01T00:00:00Z' and p.period_end = '2026-02-01T00:00:00Z'
                    and financial_verified_at is null and provider_test_clock is null
                """).param(EXISTING_SUBSCRIPTION).query(String.class).single()).isEqualTo("UNKNOWN");
    }

    @Test
    void preservesPopulatedNotificationsAndEngagementWithoutInventingOldLikeDates() {
        assertThat(jdbc.sql("""
                select (select count(*) from outbox_events) + (select count(*) from notifications)
                    + (select count(*) from notification_preferences) + (select count(*) from notification_deliveries)
                """).query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select body from comments where id = ?").param(EXISTING_COMMENT).query(String.class).single())
                .isEqualTo("An existing comment");
        assertThat(jdbc.sql("select count(*) from post_bookmarks where post_id = ? and user_id = ?")
                .params(EXISTING_POST, ACTIVE_USER).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from posts where id = ?").param(EXISTING_POST).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("select created_at is null from post_likes where post_id = ? and user_id = ?")
                .params(EXISTING_POST, ACTIVE_USER).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("insert into post_likes(post_id,user_id) values (?,?) returning created_at is not null")
                .params(EXISTING_POST, LEGACY_SUSPENDED_USER).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("select count(*) from stripe_subscriptions where id = ?")
                .param(EXISTING_SUBSCRIPTION).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void preservesPhaseFourMediaAndSeedsCreatorCategories() {
        assertThat(jdbc.sql("""
                select m.storage_key from media_assets m join user_profiles p on p.avatar_id = m.id
                where m.id = ? and p.user_id = ? and m.purpose = 'USER_AVATAR'
                """).params(PERSONAL_AVATAR, ACTIVE_USER).query(String.class).single())
                .isEqualTo("profiles/migration-fixture.jpg");
        assertThat(jdbc.sql("select count(*) from creator_categories where active").query(Long.class).single())
                .isEqualTo(14L);
        assertThat(jdbc.sql("select count(*) from creator_profiles").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void upgradesPopulatedPhaseEightWithoutChangingMembershipsPostsOrMedia() {
        assertThat(jdbc.sql("select slug from creator_profiles where id = ? and user_id = ?")
                .params(EXISTING_CREATOR, ACTIVE_USER).query(String.class).single()).isEqualTo("existing-creator");
        assertThat(jdbc.sql("""
                select p.amount_minor from tier_prices p join membership_tiers t on t.id = p.tier_id
                where p.id = ? and p.currency = 'USD' and p.retired_at is null and t.status = 'PUBLISHED'
                """).param(EXISTING_PRICE).query(Long.class).single()).isEqualTo(1200);
        assertThat(jdbc.sql("select description from tier_benefits where tier_id = ?")
                .param(EXISTING_TIER).query(String.class).single()).isEqualTo("Subscriber notes");
        assertThat(jdbc.sql("select follower_user_id from creator_follows where creator_id = ?")
                .param(EXISTING_CREATOR).query(UUID.class).single()).isEqualTo(LEGACY_SUSPENDED_USER);
        assertThat(jdbc.sql("""
                select content #>> '{0,spans,0,text}' from posts
                where id = ? and status = 'PUBLISHED' and audience = 'SELECTED_TIERS' and version = 3
                """).param(EXISTING_POST).query(String.class).single()).isEqualTo("Synthetic migration fixture");
        assertThat(jdbc.sql("select tier_id from post_tiers where post_id = ?")
                .param(EXISTING_POST).query(UUID.class).single()).isEqualTo(EXISTING_TIER);
        assertThat(jdbc.sql("select tag from post_tags where post_id = ?")
                .param(EXISTING_POST).query(String.class).single()).isEqualTo("fixture");
        assertThat(jdbc.sql("""
                select m.storage_key from media_assets m join creator_profiles c on c.avatar_media_id = m.id
                where m.id = ? and c.id = ? and m.purpose = 'CREATOR_AVATAR' and m.status = 'READY'
                """).params(CREATOR_AVATAR, EXISTING_CREATOR).query(String.class).single())
                .isEqualTo("profiles/migration-creator-avatar.jpg");
        assertThat(jdbc.sql("""
                select a.storage_key from post_media pm join media_assets a on a.id = pm.media_id
                where pm.post_id = ? and pm.media_id = ? and pm.caption = 'Existing attachment' and a.status = 'READY'
                """).params(EXISTING_POST, EXISTING_ATTACHMENT).query(String.class).single())
                .isEqualTo("library/migration-attachment.txt");
        assertThat(jdbc.sql("select stripe_account_id from creator_stripe_accounts where creator_id = ?")
                .param(EXISTING_CREATOR).query(String.class).single()).isEqualTo("acct_MigrationCreator");
        assertThat(jdbc.sql("select status from stripe_webhook_events where stripe_event_id = 'evt_MigrationConnect'")
                .query(String.class).single()).isEqualTo("PROCESSED");
    }

    @Test
    void preventsConcurrentCheckoutForTheSameSubscriberAndCreatorUntilExpiration() {
        UUID subscriber = UUID.randomUUID();
        insertAccount(jdbc, subscriber, "migration_buyer", "ACTIVE");
        UUID first = UUID.randomUUID();
        UUID competing = UUID.randomUUID();
        var reservationSql = """
                insert into checkout_sessions (
                    id, subscriber_user_id, creator_id, tier_id, tier_price_id, platform_account_id, environment,
                    destination_account_id, creator_slug, creator_name, tier_name, amount_minor, currency,
                    billing_interval, fee_percent, status, success_url, cancel_url, created_at, updated_at)
                values (?, ?, ?, ?, ?, 'acct_MigrationPlatform', 'sandbox', 'acct_MigrationCreator',
                    'existing-creator', 'Existing Creator', 'Existing Tier', 500, 'PLN', 'MONTHLY', 10,
                    'CREATING', 'http://localhost/checkout/success', 'http://localhost/checkout/cancel', now(), now())
                """;
        jdbc.sql(reservationSql).params(first, subscriber, EXISTING_CREATOR, EXISTING_TIER, EXISTING_PRICE).update();
        assertThatThrownBy(() -> jdbc.sql(reservationSql)
                .params(competing, subscriber, EXISTING_CREATOR, EXISTING_TIER, EXISTING_PRICE).update())
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.sql("update checkout_sessions set status = 'EXPIRED' where id = ?").param(first).update();
        assertThat(jdbc.sql(reservationSql)
                .params(competing, subscriber, EXISTING_CREATOR, EXISTING_TIER, EXISTING_PRICE).update()).isEqualTo(1);
    }

    @Test
    void requiresAConsistentRestrictionAndRetainsClosedHistory() {
        UUID actor = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        insertAccount(jdbc, actor, "migration_actor", "ACTIVE");
        insertAccount(jdbc, target, "migration_target", "ACTIVE");

        assertThatThrownBy(() -> jdbc.sql("update users set suspended_until = current_timestamp where id = ?")
                .param(target).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_users_suspended_until");
        assertThatThrownBy(() -> jdbc.sql("""
                insert into account_restrictions (user_id, created_by, restriction_type, reason)
                values (?, ?, 'SUSPENSION', 'Missing expiration')
                """).params(target, actor).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_account_restrictions_type_expiry");
        UUID restriction = jdbc.sql("""
                insert into account_restrictions (user_id, created_by, restriction_type, reason, expires_at)
                values (?, ?, 'SUSPENSION', 'Initial suspension', current_timestamp + interval '1 day') returning id
                """).params(target, actor).query(UUID.class).single();
        assertThatThrownBy(() -> insertBan(target, actor))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ux_account_restrictions_unclosed_user");
        assertThatThrownBy(() -> jdbc.sql("update account_restrictions set revoked_at = current_timestamp where id = ?")
                .param(restriction).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_account_restrictions_revocation");
        jdbc.sql("update account_restrictions set revoked_at = current_timestamp, revoked_by = ? where id = ?")
                .params(actor, restriction).update();
        insertBan(target, actor);

        assertThat(jdbc.sql("select restriction_type from account_restrictions where user_id = ?")
                .param(target).query(String.class).list()).containsExactlyInAnyOrder("SUSPENSION", "BAN");
        assertThatThrownBy(() -> jdbc.sql("delete from users where id = ?").param(target).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_account_restrictions_user");
    }

    @Test
    void guardsAuditActorAndMetadataAndPermitsOnlyOneBootstrap() {
        UUID target = UUID.randomUUID();
        insertAccount(jdbc, target, "migration_admin", "ACTIVE");

        assertThatThrownBy(() -> insertAudit("USER_BANNED", target, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_audit_logs_action_actor");
        assertThatThrownBy(() -> insertAudit("ADMIN_BOOTSTRAPPED", target, "[]"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_audit_logs_metadata");
        insertAudit("ADMIN_BOOTSTRAPPED", target, "{}");
        assertThatThrownBy(() -> insertAudit("ADMIN_BOOTSTRAPPED", target, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ux_audit_logs_bootstrap");
        assertThatThrownBy(() -> jdbc.sql("delete from users where id = ?").param(target).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_audit_logs_target");
    }

    private static void insertAccount(JdbcClient client, UUID id, String username, String status) {
        client.sql("insert into users (id, email, username, password_hash, status) values (?, ?, ?, ?, ?)")
                .params(id, username + "@example.test", username, FIXTURE_DIGEST, status).update();
    }

    private static void insertBan(UUID target, UUID actor) {
        jdbc.sql("""
                insert into account_restrictions (user_id, created_by, restriction_type, reason)
                values (?, ?, 'BAN', 'Subsequent ban')
                """).params(target, actor).update();
    }

    private static void insertAudit(String action, UUID target, String metadata) {
        jdbc.sql("""
                insert into audit_logs (action, target_type, target_id, metadata)
                values (?, 'USER', ?, cast(? as jsonb))
                """).params(action, target, metadata).update();
    }
}
