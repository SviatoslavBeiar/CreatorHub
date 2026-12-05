package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.StripeCheckoutGateway;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration(proxyBeanMethods = false)
public class BrowserPaymentEvidence {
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
                String key = key(attempt);
                return Optional.of(new PaymentEvidence(attempt.sessionId(), "PAYMENT_CONFIRMED", session.expiresAt(),
                        new PaymentEvidence.Subscription("sub_" + key, "active"),
                        new PaymentEvidence.Payment("in_" + key, "inpay_" + key, "pi_" + key, "ch_" + key,
                                "tr_" + key, "fee_" + key, null, Instant.now())));
            }

            private String key(PaymentStore.Attempt attempt) {
                return attempt.id().toString().replace("-", "");
            }
        };
    }
}
