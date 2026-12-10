package com.creatorhub.billing.subscription;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import static com.creatorhub.billing.subscription.SubscriptionModels.Binding;
import static com.creatorhub.billing.subscription.SubscriptionModels.ProviderState;

@TestConfiguration(proxyBeanMethods = false)
public class BrowserSubscriptionEvidence {
    @Bean
    @Primary
    SubscriptionProvider browserSubscriptionProvider() {
        return new SubscriptionProvider(null) {
            private final ConcurrentHashMap<UUID, Boolean> scheduled = new ConcurrentHashMap<>();

            @Override
            ProviderState read(Binding binding) {
                String key = binding.checkout().toString().replace("-", "");
                if (!binding.providerId().equals("sub_" + key)) {
                    throw new IllegalStateException("Expected the browser checkout subscription.");
                }
                Instant start = Instant.now().truncatedTo(ChronoUnit.DAYS);
                Instant end = start.atOffset(ZoneOffset.UTC).plusMonths("MONTHLY".equals(binding.interval()) ? 1 : 12).toInstant();
                boolean cancel = scheduled.getOrDefault(binding.id(), false);
                return new ProviderState("active", "si_" + key, start, start, end, cancel,
                        cancel ? end : null, null, null, "in_" + key, false);
            }

            @Override
            void setCancellation(Binding binding, boolean cancel, UUID operation) {
                scheduled.put(binding.id(), cancel);
            }
        };
    }
}
