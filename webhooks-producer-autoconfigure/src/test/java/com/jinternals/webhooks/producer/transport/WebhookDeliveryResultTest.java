package com.jinternals.webhooks.producer.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WebhookDeliveryResultTest {

    @Test
    void exposesDeliveryMetadataAndSanitizesUrlInToString() {
        Instant timestamp = Instant.parse("2026-12-28T10:00:00Z");
        WebhookDeliveryResult result = new WebhookDeliveryResult(
                "msg_123",
                "contact.created",
                "crm",
                "https://user:secret@crm.example.com/webhooks?token=xyz",
                timestamp,
                2,
                Optional.of(202));

        assertThat(result.messageId()).isEqualTo("msg_123");
        assertThat(result.type()).isEqualTo("contact.created");
        assertThat(result.destination()).isEqualTo("crm");
        assertThat(result.url())
                .isEqualTo("https://crm.example.com/webhooks")
                .doesNotContain("secret")
                .doesNotContain("token=xyz");
        assertThat(result.timestamp()).isEqualTo(timestamp);
        assertThat(result.attempts()).isEqualTo(2);
        assertThat(result.statusCode()).contains(202);

        String rendered = result.toString();
        assertThat(rendered)
                .contains("msg_123")
                .contains("contact.created")
                .contains("crm")
                .contains("https://crm.example.com/webhooks")
                .contains("attempts=2")
                .contains("statusCode=Optional[202]")
                .doesNotContain("secret")
                .doesNotContain("token=xyz");
    }

    @Test
    void supportsEmptyStatusCodeForAsyncOrQueueTransports() {
        Instant timestamp = Instant.parse("2026-12-28T10:00:00Z");
        WebhookDeliveryResult result = new WebhookDeliveryResult(
                "msg_456",
                "contact.created",
                "crm",
                "https://crm.example.com/webhooks",
                timestamp,
                1,
                Optional.empty());

        assertThat(result.statusCode()).isEmpty();
        assertThat(result.toString()).contains("statusCode=Optional.empty");
    }

    @Test
    void rejectsInvalidAttemptsOrNullStatusCode() {
        Instant timestamp = Instant.parse("2026-12-28T10:00:00Z");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new WebhookDeliveryResult(
                        "msg_1",
                        "contact.created",
                        "crm",
                        "https://crm.example.com/webhooks",
                        timestamp,
                        0,
                        Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("attempts must be >= 1");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new WebhookDeliveryResult(
                        "msg_1", "contact.created", "crm", "https://crm.example.com/webhooks", timestamp, 1, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("statusCode");
    }
}
