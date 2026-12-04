package com.creatorhub.billing.connect;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.param.AccountCreateParams;
import com.stripe.param.AccountLinkCreateParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(StripeConnectSettings.class)
class StripeSdkConnectGateway implements StripeConnectGateway {
    private static final Logger LOG = LoggerFactory.getLogger(StripeSdkConnectGateway.class);
    private static final String OPERATION_METADATA = "creatorhub_operation_id";
    private static final Duration PLATFORM_TTL = Duration.ofMinutes(5);
    private static final Duration FAILURE_TTL = Duration.ofSeconds(5);
    private static final RequestOptions READ_OPTIONS = RequestOptions.builder().setMaxNetworkRetries(1).build();

    private final StripeConnectSettings settings;
    private final Clock clock;
    private final StripeClient client;
    private final Semaphore requests = new Semaphore(12);
    private Instant verifyAfter = Instant.MIN;
    private boolean verified;
    private boolean mismatched;

    StripeSdkConnectGateway(StripeConnectSettings settings, Clock clock, Environment environment) {
        this.settings = settings;
        this.clock = clock;
        settings.validate(environment.acceptsProfiles(Profiles.of("prod")));
        this.client = settings.enabled() ? StripeClient.builder().setApiKey(settings.secretKey())
                .setConnectTimeout(2500).setReadTimeout(4000).setMaxNetworkRetries(0).build() : null;
    }

    @Override
    public synchronized void verifyPlatform() {
        if (client == null) {
            throw ConnectProblems.disabled();
        }
        if (clock.instant().isBefore(verifyAfter)) {
            if (mismatched) {
                throw ConnectProblems.platformMismatch();
            }
            if (!verified) {
                throw ConnectProblems.unavailable();
            }
            return;
        }
        verified = false;
        mismatched = false;
        try {
            com.stripe.model.Account platform = invoke("verify_platform",
                    () -> client.v1().accounts().retrieveCurrent(READ_OPTIONS));
            if (!settings.platformAccountId().equals(platform.getId())
                    || !settings.platformCountry().equals(platform.getCountry())
                    || Boolean.TRUE.equals(platform.getDeleted())) {
                mismatched = true;
                LOG.warn("Stripe Connect platform identity or country did not match configuration.");
                throw ConnectProblems.platformMismatch();
            }
            verified = true;
        } finally {
            verifyAfter = clock.instant().plus(verified ? PLATFORM_TTL : FAILURE_TTL);
        }
    }

    @Override
    public Account create(UUID operationId, String country) {
        verifyPlatform();
        var controller = AccountCreateParams.Controller.builder()
                .setFees(AccountCreateParams.Controller.Fees.builder()
                        .setPayer(AccountCreateParams.Controller.Fees.Payer.APPLICATION).build())
                .setLosses(AccountCreateParams.Controller.Losses.builder()
                        .setPayments(AccountCreateParams.Controller.Losses.Payments.APPLICATION).build())
                .setRequirementCollection(AccountCreateParams.Controller.RequirementCollection.STRIPE)
                .setStripeDashboard(AccountCreateParams.Controller.StripeDashboard.builder()
                        .setType(AccountCreateParams.Controller.StripeDashboard.Type.EXPRESS).build())
                .build();
        var capabilities = AccountCreateParams.Capabilities.builder()
                .setCardPayments(AccountCreateParams.Capabilities.CardPayments.builder().setRequested(true).build())
                .setTransfers(AccountCreateParams.Capabilities.Transfers.builder().setRequested(true).build())
                .build();
        var parameters = AccountCreateParams.builder().setCountry(country).setController(controller)
                .setCapabilities(capabilities).putMetadata(OPERATION_METADATA, operationId.toString()).build();
        var options = RequestOptions.builder().setIdempotencyKey("creatorhub-connect-account:" + operationId)
                .setMaxNetworkRetries(1).build();
        var response = invoke("create_account", () -> client.v1().accounts().create(parameters, options));
        if (response.getMetadata() == null || !operationId.toString().equals(response.getMetadata().get(OPERATION_METADATA))) {
            throw ConnectProblems.unavailable();
        }
        return normalize(response);
    }

    @Override
    public Optional<Account> retrieve(String accountId) {
        verifyPlatform();
        var response = invoke("retrieve_account", () -> {
            try {
                return client.v1().accounts().retrieve(accountId, READ_OPTIONS);
            } catch (StripeException error) {
                if (Integer.valueOf(404).equals(error.getStatusCode()) && "resource_missing".equals(error.getCode())) {
                    return null;
                }
                throw error;
            }
        });
        if (response == null || Boolean.TRUE.equals(response.getDeleted())) {
            return Optional.empty();
        }
        return Optional.of(normalize(response));
    }

    @Override
    public String onboardingLink(String accountId) {
        verifyPlatform();
        var parameters = AccountLinkCreateParams.builder().setAccount(accountId)
                .setType(AccountLinkCreateParams.Type.ACCOUNT_ONBOARDING).setReturnUrl(settings.returnUrl())
                .setRefreshUrl(settings.refreshUrl()).build();
        return invoke("create_onboarding_link", () -> client.v1().accountLinks().create(parameters)).getUrl();
    }

    @Override
    public String dashboardLink(String accountId) {
        verifyPlatform();
        return invoke("create_dashboard_link", () -> {
            try {
                return client.v1().accounts().loginLinks().create(accountId);
            } catch (StripeException error) {
                if (Integer.valueOf(400).equals(error.getStatusCode())) {
                    logFailure("create_dashboard_link", error);
                    throw ConnectProblems.dashboardUnavailable();
                }
                throw error;
            }
        }).getUrl();
    }

    private static Account normalize(com.stripe.model.Account account) {
        var controller = account.getController();
        if (controller == null || !Boolean.TRUE.equals(controller.getIsController())
                || !"stripe".equals(controller.getRequirementCollection()) || controller.getStripeDashboard() == null
                || !"express".equals(controller.getStripeDashboard().getType()) || controller.getFees() == null
                || !"application".equals(controller.getFees().getPayer()) || controller.getLosses() == null
                || !"application".equals(controller.getLosses().getPayments())) {
            throw ConnectProblems.unavailable();
        }
        var capabilities = account.getCapabilities();
        var requirements = account.getRequirements();
        if (requirements == null || requirements.getCurrentlyDue() == null || requirements.getPastDue() == null
                || requirements.getPendingVerification() == null) {
            throw ConnectProblems.unavailable();
        }
        String disabledReason = requirements.getDisabledReason();
        boolean pending = "requirements.pending_verification".equals(disabledReason) || "under_review".equals(disabledReason);
        boolean restricted = disabledReason != null && !pending && !"requirements.past_due".equals(disabledReason);
        return new Account(account.getId(), account.getCountry(), Boolean.TRUE.equals(account.getDetailsSubmitted()),
                capabilities != null && "active".equals(capabilities.getCardPayments()),
                capabilities != null && "active".equals(capabilities.getTransfers()),
                Boolean.TRUE.equals(account.getChargesEnabled()), Boolean.TRUE.equals(account.getPayoutsEnabled()),
                requirements.getCurrentlyDue().size(), requirements.getPastDue().size(),
                requirements.getPendingVerification().size(), restricted, pending);
    }

    private <T> T invoke(String operation, StripeCall<T> call) {
        if (!requests.tryAcquire()) {
            throw ConnectProblems.limited(Duration.ofSeconds(2));
        }
        try {
            return call.execute();
        } catch (StripeException error) {
            logFailure(operation, error);
            throw ConnectProblems.unavailable();
        } finally {
            requests.release();
        }
    }

    private static void logFailure(String operation, StripeException error) {
        String requestId = error.getRequestId();
        LOG.warn("Stripe Connect request failed (operation={}, status={}, request_id={})", operation,
                error.getStatusCode(), requestId != null && requestId.matches("req_[A-Za-z0-9]{1,80}") ? requestId : "-");
    }

    @FunctionalInterface
    private interface StripeCall<T> {
        T execute() throws StripeException;
    }
}
