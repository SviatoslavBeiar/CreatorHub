package com.creatorhub.membership;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.user.GlobalRole;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class MembershipIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");
    private static final String CREATORS = "/api/v1/creators";
    private static final String TIERS = CREATORS + "/me/tiers";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens access;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate users cascade").update();
    }

    @Test
    void createsAndPatchesDraftAndKeepsOrderedBenefitsAtomic() throws Exception {
        Account owner = creator("draft-owner");
        authenticated(get(TIERS), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").isEmpty())
                .andExpect(jsonPath("$.maxAmountMinor").value(100_000_000))
                .andExpect(jsonPath("$.tiers").isEmpty());
        UUID tier = tier(owner, "Supporter");
        write(patch(tierPath(tier)), owner, json.writeValueAsString(Map.of("name", "Backstage",
                "benefits", List.of("Second update", "<b>A plain-text benefit</b>"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(tier.toString()))
                .andExpect(jsonPath("$.description").value("A monthly community offer"))
                .andExpect(jsonPath("$.benefits[0]").value("Second update"))
                .andExpect(jsonPath("$.benefits[1]").value("<b>A plain-text benefit</b>"));
        write(patch(tierPath(tier)), owner, "{\"benefits\":[\"new benefit\",\" \"],\"name\":\"Discarded\"}")
                .andExpect(status().isBadRequest());
        authenticated(get(tierPath(tier)), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Backstage"))
                .andExpect(jsonPath("$.benefits.length()").value(2));
        write(patch(tierPath(tier)), owner, "{\"ownerId\":\"other\",\"status\":\"PUBLISHED\"}")
                .andExpect(status().isBadRequest());
        write(patch(tierPath(tier)), owner, "{\"description\":null}").andExpect(status().isBadRequest());
        write(patch(tierPath(tier)), owner, json.writeValueAsString(Map.of("benefits",
                java.util.Collections.nCopies(11, "Too many benefits")))).andExpect(status().isBadRequest());
        create(owner, "backstage").andExpect(status().isConflict());
        write(delete(tierPath(tier)), owner, null).andExpect(status().isNoContent());
        authenticated(get(tierPath(tier)), owner).andExpect(status().isNotFound());
    }

    @Test
    void deniesUnauthenticatedNonCreatorAndCrossCreatorAccess() throws Exception {
        Account owner = creator("original-owner");
        Account other = creator("another-owner");
        Account staff = account("operator", "ADMIN", "MODERATOR");
        UUID tier = tier(owner, "Members");
        mvc.perform(get(TIERS)).andExpect(status().isUnauthorized());
        authenticated(get(TIERS), staff).andExpect(status().isForbidden());
        authenticated(post(TIERS).contentType(APPLICATION_JSON).content("{\"name\":\"No CSRF\"}"), owner)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        authenticated(get(tierPath(tier)), other).andExpect(status().isNotFound());
        write(patch(tierPath(tier)), other, "{\"benefits\":[\"foreign\"]}").andExpect(status().isNotFound());
        price(other, tier, "monthly", 1500, "USD", null).andExpect(status().isNotFound());
        authenticated(get(tierPath(tier) + "/prices"), other).andExpect(status().isNotFound());
        transition(other, tier, "publish").andExpect(status().isNotFound());
        write(delete(tierPath(tier)), other, null).andExpect(status().isNotFound());
    }

    @Test
    void publishesOnlyEligibleOffersAndKeepsHistoryWhenArchived() throws Exception {
        Account owner = creator("public-owner");
        UUID tier = tier(owner, "Founding members");
        String storefront = CREATORS + "/" + owner.slug() + "/tiers";
        transition(owner, tier, "publish").andExpect(status().isConflict());
        UUID year = priceId(price(owner, tier, "yearly", 9900, "USD", null).andExpect(status().isOk()));
        transition(owner, tier, "publish").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.firstPublishedAt").isNotEmpty())
                .andExpect(jsonPath("$.readiness").isEmpty());
        mvc.perform(get(storefront)).andExpect(status().isNotFound());
        write(post(CREATORS + "/me/publish"), owner, null).andExpect(status().isOk());
        mvc.perform(get(storefront)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tiers.length()").value(1))
                .andExpect(jsonPath("$.tiers[0].yearlyPrice.amountMinor").value(9900))
                .andExpect(jsonPath("$.tiers[0].yearlyPrice.currency").value("USD"))
                .andExpect(jsonPath("$.tiers[0].yearlyPrice.id").doesNotExist())
                .andExpect(jsonPath("$.tiers[0].yearlyPrice.versionNumber").doesNotExist())
                .andExpect(jsonPath("$.tiers[0].readiness").doesNotExist());
        retire(owner, tier, "yearly", year).andExpect(status().isConflict());
        write(post(CREATORS + "/me/unpublish"), owner, null).andExpect(status().isOk());
        mvc.perform(get(storefront)).andExpect(status().isNotFound());
        authenticated(get(tierPath(tier)), owner).andExpect(jsonPath("$.status").value("PUBLISHED"));
        write(post(CREATORS + "/me/publish"), owner, null).andExpect(status().isOk());
        transition(owner, tier, "unpublish").andExpect(status().isOk())
                .andExpect(jsonPath("$.firstPublishedAt").isNotEmpty());
        mvc.perform(get(storefront)).andExpect(jsonPath("$.tiers").isEmpty());
        write(delete(tierPath(tier)), owner, null).andExpect(status().isConflict());
        transition(owner, tier, "publish").andExpect(status().isOk());
        transition(owner, tier, "archive").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ARCHIVED"));
        transition(owner, tier, "publish").andExpect(status().isConflict());
        authenticated(get(tierPath(tier) + "/prices"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.prices[0].id").value(year.toString()))
                .andExpect(jsonPath("$.prices[0].retiredAt").isNotEmpty());
        mvc.perform(get(storefront)).andExpect(jsonPath("$.tiers").isEmpty());
    }

    @Test
    void locksCurrencyVersionsPricesAndComputesGenuineSavings() throws Exception {
        Account owner = creator("pricing-owner");
        UUID tier = tier(owner, "Studio support");
        UUID second = tier(owner, "Studio library");
        UUID first = priceId(price(owner, tier, "monthly", 1000, "PLN", null).andExpect(status().isOk()));
        assertThat(priceId(price(owner, tier, "monthly", 1000, "PLN", first).andExpect(status().isOk())))
                .isEqualTo(first);
        price(owner, second, "monthly", 1000, "EUR", null).andExpect(status().isConflict());
        price(owner, tier, "yearly", 11000, "PLN", null).andExpect(status().isOk());
        authenticated(get(tierPath(tier)), owner).andExpect(jsonPath("$.annualSavingsPercent").value(8));
        UUID replacement = priceId(price(owner, tier, "monthly", 1500, "PLN", first).andExpect(status().isOk())
                .andExpect(jsonPath("$.prices[0].versionNumber").value(2))
                .andExpect(jsonPath("$.prices[1].amountMinor").value(1000))
                .andExpect(jsonPath("$.prices[1].retiredAt").isNotEmpty()));
        assertThat(replacement).isNotEqualTo(first);
        price(owner, tier, "monthly", 1600, "PLN", first).andExpect(status().isConflict());
        retire(owner, tier, "monthly", replacement).andExpect(status().isOk());
        authenticated(get(tierPath(tier)), owner).andExpect(jsonPath("$.monthlyPrice").isEmpty())
                .andExpect(jsonPath("$.annualSavingsPercent").isEmpty());
        write(delete(tierPath(tier)), owner, null).andExpect(status().isConflict());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "10.5", "10.0", "100000001", "9223372036854775808", "\"1000\""})
    void rejectsInvalidMoneyWithoutLockingCurrency(String input) throws Exception {
        Account owner = creator("validation-owner");
        UUID tier = tier(owner, "Validated money");
        write(put(tierPath(tier) + "/prices/monthly"), owner,
                "{\"amountMinor\":" + input + ",\"currency\":\"USD\",\"expectedCurrentPriceId\":null}")
                .andExpect(status().isBadRequest());
        price(owner, tier, "monthly", 1000, "JPY", null).andExpect(status().isBadRequest());
        authenticated(get(TIERS), owner).andExpect(jsonPath("$.currency").isEmpty());
        authenticated(get(tierPath(tier) + "/prices"), owner).andExpect(jsonPath("$.prices").isEmpty());
    }

    @Test
    void reordersAllOwnedTiersWithValidationAndUsesTheOrderOnTheStorefront() throws Exception {
        Account owner = creator("ordering-owner");
        UUID first = tier(owner, "First offer");
        UUID second = tier(owner, "Second offer");
        write(put(TIERS + "/order"), owner, json.writeValueAsString(Map.of("tierIds", List.of(first, first))))
                .andExpect(status().isBadRequest());
        write(put(TIERS + "/order"), owner, json.writeValueAsString(Map.of("tierIds", List.of(UUID.randomUUID(), first))))
                .andExpect(status().isConflict());
        authenticated(get(TIERS), owner).andExpect(jsonPath("$.tiers[0].id").value(first.toString()));
        for (UUID tier : List.of(first, second)) {
            price(owner, tier, "monthly", 300, "EUR", null).andExpect(status().isOk());
            transition(owner, tier, "publish").andExpect(status().isOk());
        }
        write(put(TIERS + "/order"), owner, json.writeValueAsString(Map.of("tierIds", List.of(second, first))))
                .andExpect(status().isNoContent());
        write(post(CREATORS + "/me/publish"), owner, null).andExpect(status().isOk());
        mvc.perform(get(CREATORS + "/" + owner.slug() + "/tiers"))
                .andExpect(jsonPath("$.tiers[0].id").value(second.toString()))
                .andExpect(jsonPath("$.tiers[1].id").value(first.toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "BANNED", "DEACTIVATED"})
    void concealsMembershipAndRejectsLiveSessionWhenCreatorIsRestricted(String restriction) throws Exception {
        Account owner = creator("restricted-owner");
        UUID tier = tier(owner, "Support");
        price(owner, tier, "monthly", 500, "GBP", null).andExpect(status().isOk());
        transition(owner, tier, "publish").andExpect(status().isOk());
        write(post(CREATORS + "/me/publish"), owner, null).andExpect(status().isOk());
        jdbc.sql("update users set status = ?, suspended_until = case when ? = 'SUSPENDED' "
                        + "then now() + interval '1 day' else null end where id = ?")
                .params(restriction, restriction, owner.id()).update();
        authenticated(get(TIERS), owner).andExpect(status().isUnauthorized());
        write(patch(tierPath(tier)), owner, "{\"name\":\"Blocked update\"}").andExpect(status().isUnauthorized());
        mvc.perform(get(CREATORS + "/" + owner.slug() + "/tiers")).andExpect(status().isNotFound());
    }

    @Test
    void serializesTierLimitAndCompetingCurrencyInitialization() throws Exception {
        Account owner = creator("concurrent-owner");
        UUID first = tier(owner, "First tier");
        UUID second = tier(owner, "Second tier");
        for (int i = 3; i <= 9; i++) {
            create(owner, "Tier " + i).andExpect(status().isCreated());
        }
        assertThat(race(() -> create(owner, "Race one"), () -> create(owner, "Race two")))
                .containsExactlyInAnyOrder(201, 409);
        assertThat(jdbc.sql("select count(*) from membership_tiers").query(Long.class).single()).isEqualTo(10);
        assertThat(race(() -> price(owner, first, "monthly", 500, "USD", null),
                () -> price(owner, second, "monthly", 600, "GBP", null))).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.sql("select count(*) from creator_membership_settings").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from tier_prices").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void serializesPriceReplacementAndPublishAgainstRetirement() throws Exception {
        Account owner = creator("concurrent-prices");
        UUID tier = tier(owner, "Contested offer");
        UUID current = priceId(price(owner, tier, "monthly", 500, "USD", null).andExpect(status().isOk()));
        assertThat(race(() -> price(owner, tier, "monthly", 600, "USD", current),
                () -> price(owner, tier, "monthly", 700, "USD", current))).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.sql("select version_number from tier_prices order by version_number").query(Integer.class).list())
                .containsExactly(1, 2);
        UUID latest = jdbc.sql("select id from tier_prices where retired_at is null").query(UUID.class).single();
        assertThat(race(() -> transition(owner, tier, "publish"), () -> retire(owner, tier, "monthly", latest)))
                .containsExactlyInAnyOrder(200, 409);
        boolean invalid = jdbc.sql("""
                select exists(select 1 from membership_tiers t where t.status = 'PUBLISHED'
                    and not exists(select 1 from tier_prices p where p.tier_id = t.id and p.retired_at is null))
                """).query(Boolean.class).single();
        assertThat(invalid).isFalse();
    }

    @Test
    void preservesHistoricalOfferWhenPublishAndArchiveContend() throws Exception {
        Account owner = creator("concurrent-archive");
        UUID tier = tier(owner, "Contested archive");
        UUID current = priceId(price(owner, tier, "monthly", 500, "USD", null).andExpect(status().isOk()));
        List<Integer> outcomes = race(() -> transition(owner, tier, "publish"), () -> transition(owner, tier, "archive"));
        assertThat(outcomes.get(0)).isIn(200, 409);
        assertThat(outcomes.get(1)).isEqualTo(200);
        authenticated(get(tierPath(tier)), owner).andExpect(jsonPath("$.status").value("ARCHIVED"));
        authenticated(get(tierPath(tier) + "/prices"), owner)
                .andExpect(jsonPath("$.prices.length()").value(1))
                .andExpect(jsonPath("$.prices[0].id").value(current.toString()))
                .andExpect(jsonPath("$.prices[0].retiredAt").isNotEmpty());
    }

    @Test
    void postgresProtectsPriceIdentitySingleCurrentOfferAndCurrency() throws Exception {
        Account owner = creator("database-owner");
        UUID tier = tier(owner, "Database guarded");
        UUID price = priceId(price(owner, tier, "monthly", 500, "USD", null).andExpect(status().isOk()));
        UUID creator = jdbc.sql("select creator_id from membership_tiers where id = ?")
                .param(tier).query(UUID.class).single();
        String add = "insert into tier_prices(tier_id, creator_id, billing_interval, amount_minor, currency, version_number) "
                + "values (?, ?, ?, ?, ?, ?)";
        assertThatThrownBy(() -> jdbc.sql(add).params(tier, creator, "MONTHLY", 600, "USD", 2).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql(add).params(tier, creator, "YEARLY", 600, "GBP", 1).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql(add).params(tier, UUID.randomUUID(), "YEARLY", 600, "USD", 1).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql(add).params(tier, creator, "YEARLY", 0, "USD", 1).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("update tier_prices set amount_minor = 601 where id = ?").param(price).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("delete from tier_prices where id = ?").param(price).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        transition(owner, tier, "publish").andExpect(status().isOk());
        assertThatThrownBy(() -> jdbc.sql("update tier_prices set retired_at = now() where id = ?")
                .param(price).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.sql("select retired_at is null from tier_prices where id = ?")
                .param(price).query(Boolean.class).single()).isTrue();
    }

    private ResultActions create(Account account, String name) throws Exception {
        return write(post(TIERS), account, json.writeValueAsString(Map.of(
                "name", name, "description", "A monthly community offer", "benefits", List.of("Updates", "Studio notes"))));
    }

    private UUID tier(Account account, String name) throws Exception {
        return UUID.fromString(response(create(account, name).andExpect(status().isCreated())).path("id").asString());
    }

    private static String tierPath(UUID tier) {
        return TIERS + "/" + tier;
    }

    private ResultActions transition(Account account, UUID tier, String action) throws Exception {
        return write(post(tierPath(tier) + "/" + action), account, null);
    }

    private ResultActions price(Account owner, UUID tier, String interval, long amount, String currency, UUID expected)
            throws Exception {
        String id = expected == null ? "null" : "\"" + expected + "\"";
        return write(put(tierPath(tier) + "/prices/" + interval), owner,
                "{\"amountMinor\":%d,\"currency\":\"%s\",\"expectedCurrentPriceId\":%s}".formatted(amount, currency, id));
    }

    private ResultActions retire(Account owner, UUID tier, String interval, UUID price) throws Exception {
        return write(delete(tierPath(tier) + "/prices/" + interval).param("priceId", price.toString()), owner, null);
    }

    private UUID priceId(ResultActions result) {
        return UUID.fromString(response(result).path("prices").get(0).path("id").asString());
    }

    private ResultActions write(MockHttpServletRequestBuilder request, Account account, String input) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String name = "CH-API-XSRF";
        String value = csrf.getHeader(SET_COOKIE).split(";", 2)[0].substring(name.length() + 1);
        request.cookie(new Cookie(name, value))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").asString());
        if (input != null) {
            request.contentType(APPLICATION_JSON).content(input);
        }
        return authenticated(request, account);
    }

    private ResultActions authenticated(MockHttpServletRequestBuilder request, Account account) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, "Bearer " + account.bearer()));
    }

    private JsonNode response(ResultActions request) {
        return json.readTree(request.andReturn().getResponse().getContentAsByteArray());
    }

    private Account creator(String slug) throws Exception {
        Account account = account(slug);
        write(post(CREATORS + "/onboarding"), account, json.writeValueAsString(Map.of("slug", slug,
                "displayName", "Public studio", "tagline", "Creator community", "about", "Independent creator biography",
                "categorySlugs", List.of("writing"), "acceptRules", true, "rulesVersion", "creator-guidelines-v1")))
                .andExpect(status().isCreated());
        return account;
    }

    private Account account(String slug, String... extraRoles) {
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        Instant now = Instant.now();
        String username = slug.replace('-', '_');
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, 'ACTIVE')")
                .params(user, username + "@example.test", username, "{test}fixture-digest-unused").update();
        jdbc.sql("insert into user_profiles(user_id, display_name, visibility) values(?, 'Personal name', 'PRIVATE')")
                .param(user).update();
        List<String> roles = new ArrayList<>(List.of(extraRoles));
        roles.add("USER");
        for (String role : roles) {
            jdbc.sql("insert into user_roles(user_id, role_id) select ?, id from roles where name = ?")
                    .params(user, role).update();
        }
        jdbc.sql("""
                insert into auth_sessions(id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (:id, :user, :id, :now, :expires, :now)
                """).param("id", session).param("user", user).param("now", now.atOffset(ZoneOffset.UTC))
                .param("expires", now.plusSeconds(3600).atOffset(ZoneOffset.UTC)).update();
        return new Account(user, slug, access.issue(user, session, Set.of(GlobalRole.USER), now));
    }

    private List<Integer> race(Action first, Action second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (Action action : List.of(first, second)) {
                results.add(workers.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Concurrent requests did not start");
                    }
                    return action.run().andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get(10, TimeUnit.SECONDS));
            }
            return statuses;
        }
    }

    private record Account(UUID id, String slug, String bearer) {}

    @FunctionalInterface
    private interface Action {
        ResultActions run() throws Exception;
    }
}
