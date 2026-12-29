package com.jinternals.webhooks.producer.transport;

import java.util.Objects;
import java.util.Optional;

/**
 * Transport-level outcome of a successful outbound webhook delivery (see SPEC.md §19). Returned by
 * {@link OutcomeAwareWebhookTransport#sendWithOutcome} and
 * {@link OutcomeAwareWebhookTransport#sendPerAttemptWithOutcome}
 * so {@link com.jinternals.webhooks.producer.client.WebhookPublisher} can assemble a
 * {@link WebhookDeliveryResult} without breaking the existing {@code void} {@link WebhookTransport#send} SPI.
 *
 * @param attempts   total delivery attempts made (always {@code >= 1})
 * @param statusCode the {@code 2xx} HTTP status code returned by the destination, or {@link Optional#empty()}
 *                   when the transport does not perform a synchronous HTTP delivery (for example, a queue or
 *                   a custom {@code WebhookTransport} that only implements {@code void send(...)})
 */
public record TransportOutcome(int attempts, Optional<Integer> statusCode) {

    public TransportOutcome {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be >= 1, was " + attempts);
        }
        Objects.requireNonNull(statusCode, "statusCode must not be null");
    }

    /**
     * Convenience outcome for transports that accept a message in a single step with no synchronous HTTP
     * status code (e.g. broker/queue-backed transports or legacy {@code void send(...)} implementations).
     */
    public static TransportOutcome accepted() {
        return new TransportOutcome(1, Optional.empty());
    }

    /** Convenience outcome for a single synchronous HTTP delivery that received a {@code 2xx} status code. */
    public static TransportOutcome ofHttpStatus(int statusCode) {
        return new TransportOutcome(1, Optional.of(statusCode));
    }
}
