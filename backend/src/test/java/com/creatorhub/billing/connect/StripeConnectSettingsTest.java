package com.creatorhub.billing.connect;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StripeConnectSettingsTest {
    private static final String TEST_KEY = "sk_test_" + random();
    private static final String WEBHOOK_SECRET = "whsec_" + random();
    private static final String FRONTEND = "http://127.0.0.1:3000";

    @Test
    void disabledModeDoesNotRequireProviderCredentials() {
        new StripeConnectSettings(false, "sandbox", null, null, null, null, null, null,
                null, null, Duration.ofMinutes(15), Duration.ofSeconds(15)).validate(false);
    }

    @Test
    void rejectsLiveKeysAndMissingCredentialsWithoutIncludingSecretsInErrors() {
        String liveKey = "sk_" + "live_" + random();
        assertThatThrownBy(() -> settings(liveKey, WEBHOOK_SECRET, FRONTEND, null).validate(false))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(liveKey);
        assertThatThrownBy(() -> settings(TEST_KEY, "", FRONTEND, null).validate(false))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(TEST_KEY);
        assertThat(settings(TEST_KEY, WEBHOOK_SECRET, FRONTEND, null).toString())
                .doesNotContain(TEST_KEY, WEBHOOK_SECRET);
    }

    @Test
    void allowsOnlyExactTrustedCallbacksAndRequiresHttpsInProduction() {
        StripeConnectSettings development = settings(TEST_KEY, WEBHOOK_SECRET, FRONTEND, null);
        development.validate(false);
        assertThat(development.returnUrl()).isEqualTo(FRONTEND + "/studio/monetization/return");
        assertThat(development.refreshUrl()).isEqualTo(FRONTEND + "/studio/monetization/refresh");
        assertThatThrownBy(() -> development.validate(true)).isInstanceOf(IllegalStateException.class);
        for (String callback : List.of("https://wrong.example.test/studio/monetization/return",
                FRONTEND + "/studio/monetization/return?destination=https://wrong.example.test",
                FRONTEND + "/studio/monetization/refresh")) {
            assertThatThrownBy(() -> settings(TEST_KEY, WEBHOOK_SECRET, FRONTEND, callback).validate(false))
                    .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(callback);
        }
        settings(TEST_KEY, WEBHOOK_SECRET, "https://studio.example.test", null).validate(true);
    }

    private static StripeConnectSettings settings(String key, String secret, String frontend, String callback) {
        return new StripeConnectSettings(true, "sandbox", key, secret, "acct_CreatorHubFixture",
                "PL", List.of("PL"), frontend, callback, null, Duration.ofMinutes(15), Duration.ofSeconds(15));
    }

    private static String random() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
