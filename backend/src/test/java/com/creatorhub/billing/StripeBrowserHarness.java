package com.creatorhub.billing;

import com.creatorhub.CreatorHubApplication;
import com.creatorhub.billing.connect.StripeConnectGateway;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs on the test classpath with an isolated development database. The loopback control
 * listener changes the fake provider response while the real application handles all requests.
 */
@TestConfiguration(proxyBeanMethods = false)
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
