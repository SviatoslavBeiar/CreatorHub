package com.creatorhub.billing.payment;

import com.stripe.model.InvoiceLineItem;
import com.stripe.net.ApiResource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecurringInvoiceStripeTest {
    private static final String LINE = """
            {
                "id": "il_fixture", "object": "line_item", "amount": 2000, "currency": "pln", "quantity": 1,
                "parent": { "type": "subscription_item_details", "subscription_item_details": {
                    "subscription": "sub_fixture", "subscription_item": "si_fixture", "proration": false
                } },
                "pricing": { "type": "price_details", "price_details": { "price": "price_fixture" } },
                "period": { "start": 1706745600, "end": 1709251200 }
            }
            """;

    @Test
    void extractsExactFebruaryServiceDatesFromCurrentStripeLineShape() {
        var line = ApiResource.GSON.fromJson(LINE, InvoiceLineItem.class);
        assertThat(RecurringInvoiceStripe.servicePeriod(membership(), line))
                .isEqualTo(new RecurringInvoiceStripe.ServicePeriod(Instant.parse("2024-02-01T00:00:00Z"),
                        Instant.parse("2024-03-01T00:00:00Z")));
    }

    @Test
    void rejectsProrationAndSubstitutedPriceOrItemAsPaidCoverage() {
        for (String invalid : new String[] { LINE.replace("false", "true"), LINE.replace("price_fixture", "price_other"),
                LINE.replace("si_fixture", "si_other"), LINE.replace("1709251200", "1706745599") }) {
            var line = ApiResource.GSON.fromJson(invalid, InvoiceLineItem.class);
            assertThat(RecurringInvoiceStripe.servicePeriod(membership(), line)).isNull();
        }
    }

    private static RecurringInvoiceStore.Membership membership() {
        var attempt = new PaymentStore.Attempt(UUID.randomUUID(), "PAYMENT_CONFIRMED", "cus_fixture", "price_fixture",
                "acct_fixture", "cs_test_fixture", 2000, "PLN", "MONTHLY", BigDecimal.TEN);
        return new RecurringInvoiceStore.Membership(UUID.randomUUID(), "sub_fixture", "si_fixture", null, attempt);
    }
}
