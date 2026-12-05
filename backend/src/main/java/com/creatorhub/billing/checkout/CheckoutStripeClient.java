package com.creatorhub.billing.checkout;

import com.creatorhub.billing.connect.StripeConnectGateway;
import com.creatorhub.billing.connect.StripeConnectSettings;
import com.stripe.StripeClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(StripeCheckoutSettings.class)
public class CheckoutStripeClient {
    private final StripeConnectGateway connect;
    private final StripeClient client;

    CheckoutStripeClient(StripeConnectGateway connect, StripeConnectSettings identity, StripeCheckoutSettings settings) {
        this.connect = connect;
        settings.validate(identity);
        this.client = settings.enabled() ? StripeClient.builder().setApiKey(identity.secretKey())
                .setConnectTimeout(2500).setReadTimeout(4000).setMaxNetworkRetries(0).build() : null;
    }

    public StripeClient client() {
        verifyPlatform();
        return client;
    }

    public void verifyPlatform() {
        if (client == null) throw CheckoutProblems.disabled();
        connect.verifyPlatform();
    }
}
