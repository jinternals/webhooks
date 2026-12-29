package com.jinternals.webhooks.producer.transport;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable delivery receipt returned on a successful outbound webhook publish (see SPEC.md §19).
 *
 * <p>{@code @WebhookClient} methods may declare either {@code void} (fire-and-forget) or
 * {@code WebhookDeliveryResult} (opt-in receipt). Failures are never represented here — any non-2xx or
 * transport error still fires {@link WebhookDeliveryListener#onDeliveryFailed} and throws
 * {@link WebhookDeliveryException}.
 *
 * <p>{@link #url()} is sanitized on construction via {@link SafeUrl#sanitize} so embedded credentials or
 * query tokens never leak if a result is serialized to JSON, logged, or persisted in an audit store.
 *
 * @param messageId   the generated Standard Webhooks {@code webhook-id} (e.g. {@code msg_<uuid>})
 * @param type        the {@code @WebhookType} event type string
 * @param destination the configured {@code webhooks.producer.destinations.<name>}
 * @param url         the log-safe destination URL (userinfo, query string, and fragment stripped)
 * @param timestamp   the event timestamp written into the JSON envelope
 * @param attempts    total delivery attempts made (always {@code >= 1})
 * @param statusCode  the {@code 2xx} HTTP status returned by the destination, or {@link Optional#empty()} when
 *                    delivered through a non-HTTP / queue-backed transport
 */
public record WebhookDeliveryResult(
        String messageId,
        String type,
        String destination,
        String url,
        Instant timestamp,
        int attempts,
        Optional<Integer> statusCode) {

    public WebhookDeliveryResult {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be >= 1, was " + attempts);
        }
        Objects.requireNonNull(statusCode, "statusCode must not be null");
        url = SafeUrl.sanitize(url);
    }

    @Override
    public String toString() {
        return "WebhookDeliveryResult[messageId="
                + messageId
                + ", type="
                + type
                + ", destination="
                + destination
                + ", url="
                + url
                + ", timestamp="
                + timestamp
                + ", attempts="
                + attempts
                + ", statusCode="
                + statusCode
                + "]";
    }
}
