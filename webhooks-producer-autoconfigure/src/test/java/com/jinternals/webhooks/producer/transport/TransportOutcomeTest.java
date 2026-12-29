package com.jinternals.webhooks.producer.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TransportOutcomeTest {

    @Test
    void factoryMethodsCreateExpectedOutcomes() {
        TransportOutcome accepted = TransportOutcome.accepted();
        assertThat(accepted.attempts()).isEqualTo(1);
        assertThat(accepted.statusCode()).isEmpty();

        TransportOutcome http = TransportOutcome.ofHttpStatus(204);
        assertThat(http.attempts()).isEqualTo(1);
        assertThat(http.statusCode()).isEqualTo(Optional.of(204));
    }

    @Test
    void outcomeAwareDefaultSendPerAttemptDelegatesToSendWithOutcome() {
        AtomicInteger calls = new AtomicInteger();
        OutcomeAwareWebhookTransport transport = new OutcomeAwareWebhookTransport() {
            @Override
            public void send(String url, Map<String, List<String>> headers, String body) {
                throw new AssertionError("send() should not be called directly");
            }

            @Override
            public TransportOutcome sendWithOutcome(String url, Map<String, List<String>> headers, String body) {
                calls.incrementAndGet();
                assertThat(url).isEqualTo("https://crm.example.com/webhooks");
                assertThat(headers).containsEntry("webhook-id", List.of("msg_1"));
                assertThat(body).isEqualTo("{}");
                return TransportOutcome.ofHttpStatus(202);
            }
        };

        TransportOutcome outcome = transport.sendPerAttemptWithOutcome(
                "https://crm.example.com/webhooks", "msg_1", () -> Map.of("webhook-id", List.of("msg_1")), "{}");

        assertThat(calls.get()).isEqualTo(1);
        assertThat(outcome).isEqualTo(TransportOutcome.ofHttpStatus(202));
    }

    @Test
    void attemptAwareFourArgDefaultDelegatesToThreeArgSendPerAttempt() {
        AtomicInteger calls = new AtomicInteger();
        AttemptAwareWebhookTransport transport = new AttemptAwareWebhookTransport() {
            @Override
            public void send(String url, Map<String, List<String>> headers, String body) {
                throw new AssertionError("send() should not be called directly");
            }

            @Override
            public void sendPerAttempt(
                    String url, java.util.function.Supplier<Map<String, List<String>>> headersSupplier, String body) {
                calls.incrementAndGet();
                assertThat(url).isEqualTo("https://crm.example.com/webhooks");
                assertThat(headersSupplier.get()).containsEntry("webhook-id", List.of("msg_1"));
                assertThat(body).isEqualTo("{}");
            }
        };

        transport.sendPerAttempt(
                "https://crm.example.com/webhooks", "msg_1", () -> Map.of("webhook-id", List.of("msg_1")), "{}");

        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void rejectsInvalidAttemptsOrNullStatusCode() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TransportOutcome(0, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("attempts must be >= 1");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TransportOutcome(1, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("statusCode");
    }
}
