package com.creatorhub.billing;

import com.creatorhub.CreatorHubApplication;
import com.creatorhub.billing.checkout.StripeCheckoutGateway;
import com.creatorhub.billing.connect.StripeConnectGateway;
import com.creatorhub.billing.payment.BrowserPaymentEvidence;
import com.creatorhub.billing.subscription.BrowserSubscriptionEvidence;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs on the test classpath with an isolated development database. The loopback control
 * listener changes the fake provider response while the real application handles all requests.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({BrowserPaymentEvidence.class, BrowserSubscriptionEvidence.class})
public class StripeBrowserHarness {
    public static void main(String[] args) {
        String database = System.getenv("SPRING_DATASOURCE_URL");
        if (database == null || !database.matches("jdbc:postgresql://127\\.0\\.0\\.1:55432/[A-Za-z0-9_]+")) {
            throw new IllegalStateException("The browser test harness requires the isolated loopback database on port 55432.");
        }
        SpringApplication.from(CreatorHubApplication::main).with(StripeBrowserHarness.class).run(args);
    }

    @Bean(destroyMethod = "close")
    @Primary
    BrowserGateway browserStripeGateway() throws IOException {
        String controlToken = System.getenv("CREATORHUB_E2E_STRIPE_CONTROL_TOKEN");
        if (controlToken == null || !controlToken.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new IllegalStateException("Set a generated control token for the isolated Stripe browser harness.");
        }
        return new BrowserGateway(controlToken);
    }

    @Bean
    @Primary
    StripeCheckoutGateway browserCheckoutGateway() {
        return new BrowserCheckoutGateway();
    }

    private static final class BrowserCheckoutGateway implements StripeCheckoutGateway {
        private final ConcurrentHashMap<String, BrowserPrice> prices = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

        @Override public String product(UUID operation, UUID tierId, String name, String existingId) {
            return existingId == null ? key("prod_", operation) : existingId;
        }

        @Override public void renameProduct(String productId, String name) {}

        @Override public String price(UUID operation, UUID priceId, String productId, long amountMinor,
                                      String currency, String interval, String existingId) {
            String id = existingId == null ? key("price_", operation) : existingId;
            prices.putIfAbsent(id, new BrowserPrice(amountMinor, currency.toLowerCase(Locale.ROOT)));
            return id;
        }

        @Override public String customer(UUID operation, UUID subscriberId) { return key("cus_", operation); }

        @Override public Session createSession(SessionRequest request) {
            String id = key("cs_test_", request.checkoutId());
            BrowserPrice price = prices.get(request.price());
            return sessions.computeIfAbsent(id, ignored -> new Session(id, false, "subscription", "open", "unpaid",
                    request.customer(), request.checkoutId().toString(), request.checkoutId().toString(),
                    price.amountMinor(), price.currency(), request.expiresAt(),
                    "https://checkout.stripe.com/c/pay/" + id, request.price(), 1L));
        }

        @Override public Session session(String sessionId) { return sessions.get(sessionId); }

        @Override public Optional<Session> findSession(UUID checkoutId, String customerId, Instant startedAt) {
            return Optional.ofNullable(session(key("cs_test_", checkoutId)));
        }

        @Override public void expire(String sessionId, UUID checkoutId) {
            sessions.computeIfPresent(sessionId, (id, session) -> new Session(id, false, "subscription", "expired",
                    "unpaid", session.customer(), session.clientReferenceId(), session.checkoutMetadataId(),
                    session.amountTotal(), session.currency(), session.expiresAt(), null, session.priceId(), 1L));
        }

        private static String key(String prefix, UUID id) { return prefix + id.toString().replace("-", ""); }

        private record BrowserPrice(long amountMinor, String currency) { }
    }

    static final class BrowserGateway implements StripeConnectGateway, AutoCloseable {
        private final ConcurrentHashMap<String, Account> accounts = new ConcurrentHashMap<>();
        private final AtomicInteger linkSequence = new AtomicInteger();
        private final HttpServer server;
        private final byte[] authorization;

        BrowserGateway(String controlToken) throws IOException {
            authorization = ("Bearer " + controlToken).getBytes(StandardCharsets.UTF_8);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 8489), 4);
            server.createContext("/state/", this::state);
            server.start();
        }

        @Override
        public void verifyPlatform() {}

        @Override
        public Account create(UUID operationId, String country) {
            String accountId = "acct_Browser" + operationId.toString().replace("-", "");
            return accounts.computeIfAbsent(accountId, key -> snapshot(key, country, "onboarding"));
        }

        @Override
        public Optional<Account> retrieve(String accountId) {
            return Optional.ofNullable(accounts.get(accountId));
        }

        @Override
        public String onboardingLink(String accountId) {
            return "https://connect.stripe.com/setup/browser-fixture/" + accountId + "/" + linkSequence.incrementAndGet();
        }

        @Override
        public String dashboardLink(String accountId) {
            return "https://connect.stripe.com/express/browser-fixture/" + accountId + "/" + linkSequence.incrementAndGet();
        }

        private void state(HttpExchange exchange) throws IOException {
            try (exchange) {
                String supplied = exchange.getRequestHeaders().getFirst("Authorization");
                if (!"POST".equals(exchange.getRequestMethod()) || supplied == null
                        || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                String[] parts = exchange.getRequestURI().getPath().split("/", -1);
                if (parts.length != 4 || !parts[2].matches("acct_Browser[A-Za-z0-9]+")
                        || !parts[3].matches("onboarding|pending|payments|ready|restricted")) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                Account updated = accounts.computeIfPresent(parts[2], (id, current) -> snapshot(id, current.country(), parts[3]));
                exchange.sendResponseHeaders(updated == null ? 404 : 204, -1);
            }
        }

        private static Account snapshot(String id, String country, String state) {
            return switch (state) {
                case "onboarding" -> new Account(id, country, false, false, false, false, false, 2, 0, 0, false);
                case "pending" -> new Account(id, country, true, false, false, false, false, 0, 0, 1, false);
                case "payments" -> new Account(id, country, true, true, true, true, false, 0, 0, 0, false);
                case "ready" -> new Account(id, country, true, true, true, true, true, 0, 0, 0, false);
                case "restricted" -> new Account(id, country, true, false, false, false, false, 0, 2, 0, true);
                default -> throw new IllegalArgumentException("Invalid browser provider state");
            };
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
