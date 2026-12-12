package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.StripeCheckoutGateway;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration(proxyBeanMethods = false)
public class BrowserPaymentEvidence {
    private static final long EXPIRING_MEMBERSHIP_FIXTURE_AMOUNT = 3500;
    private static final long TEST_CLOCK_FIXTURE_AMOUNT = 1717;

    @Bean
    @Primary
    RecurringInvoiceStripe browserInvoiceEvidence() {
        return new RecurringInvoiceStripe(null) {
            @Override
            List<String> recentInvoices(RecurringInvoiceStore.Membership membership) {
                return List.of("in_" + key(membership.checkout()));
            }

            @Override
            InvoiceObservation read(RecurringInvoiceStore.Membership membership, String invoiceId, String eventType) {
                var attempt = membership.checkout();
                String key = key(attempt);
                boolean recoveryFixture = attempt.amount() == EXPIRING_MEMBERSHIP_FIXTURE_AMOUNT;
                boolean renewal = recoveryFixture && invoiceId.equals("in_renewal" + key);
                if ((!renewal && !invoiceId.equals("in_" + key)) || !membership.providerId().equals("sub_" + key)) {
                    throw new IllegalStateException("Expected the browser checkout invoice.");
                }
                Instant start = paymentStart(attempt, renewal);
                Instant end = recoveryFixture && !renewal ? periodStart()
                        : start.atOffset(ZoneOffset.UTC).plusMonths("MONTHLY".equals(attempt.interval()) ? 1 : 12).toInstant();
                var period = new ServicePeriod(start, end);
                String reason = renewal ? "subscription_cycle" : "subscription_create";
                String currency = attempt.currency().toLowerCase(Locale.ROOT);
                if (renewal && "invoice.payment_failed".equals(eventType)) {
                    return new InvoiceObservation(invoiceId, "open", reason, currency, attempt.amount(), 0,
                            attempt.amount(), "FAILED", period, start, null, null, null, null, false);
                }
                return new InvoiceObservation(invoiceId, "paid", reason, currency, attempt.amount(),
                        attempt.amount(), 0, "PAID", period, start, start, null,
                        new InitialPaymentStripe.VerifiedPayment(payment(attempt, renewal), FinancialValidity.VALID), null,
                        testClock(attempt));
            }
        };
    }

    @Bean
    @Primary
    InitialPaymentStripe browserPaymentEvidence(StripeCheckoutGateway gateway) {
        return new InitialPaymentStripe(null) {
            @Override
            Optional<PaymentEvidence> read(PaymentStore.Attempt attempt, String sessionHint, String subscriptionHint) {
                if (attempt.sessionId() == null) {
                    return Optional.empty();
                }
                var session = gateway.session(attempt.sessionId());
                if (!("sub_" + key(attempt)).equals(subscriptionHint)) {
                    return session == null ? Optional.empty()
                            : Optional.of(new PaymentEvidence(attempt.sessionId(), "expired".equals(session.status()) ? "EXPIRED" : "OPEN",
                                    session.expiresAt(), null, null));
                }
                return Optional.of(new PaymentEvidence(attempt.sessionId(), "PAYMENT_CONFIRMED", session.expiresAt(),
                        new PaymentEvidence.Subscription("sub_" + key(attempt), "active"), payment(attempt, false),
                        testClock(attempt)));
            }
        };
    }

    private static String key(PaymentStore.Attempt attempt) {
        return attempt.id().toString().replace("-", "");
    }

    private static Instant periodStart() {
        return Instant.now().truncatedTo(ChronoUnit.DAYS);
    }

    private static Instant paymentStart(PaymentStore.Attempt attempt, boolean renewal) {
        return attempt.amount() == EXPIRING_MEMBERSHIP_FIXTURE_AMOUNT && !renewal
                ? periodStart().minus(1, ChronoUnit.DAYS) : periodStart();
    }

    private static PaymentEvidence.Payment payment(PaymentStore.Attempt attempt, boolean renewal) {
        String key = (renewal ? "renewal" : "") + key(attempt);
        long fee = BigDecimal.valueOf(attempt.amount()).multiply(attempt.feePercent()).movePointLeft(2)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        return new PaymentEvidence.Payment("in_" + key, "inpay_" + key, "pi_" + key, "ch_" + key,
                "tr_" + key, "fee_" + key, fee, paymentStart(attempt, renewal));
    }

    private static boolean testClock(PaymentStore.Attempt attempt) {
        return attempt.amount() == TEST_CLOCK_FIXTURE_AMOUNT && "PLN".equals(attempt.currency());
    }
}
