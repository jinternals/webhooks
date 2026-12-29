package com.jinternals.webhooks.producer.transport;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Optional {@link WebhookTransport} extension for transports that can report a {@link TransportOutcome}
 * (attempt count and optional HTTP {@code 2xx} status code) on successful delivery.
 *
 * <p>Keeping this on an opt-in sub-interface (the same pattern as {@link AttemptAwareWebhookTransport})
 * preserves {@link WebhookTransport} as a single-method {@link FunctionalInterface} and ensures existing
 * custom transports and Mockito mocks of {@code WebhookTransport} continue calling {@code send(...)}
 * without modification.
 */
public interface OutcomeAwareWebhookTransport extends WebhookTransport {

    /**
     * Deliver a fully-signed webhook request and report its {@link TransportOutcome}.
     *
     * @param url     the absolute destination URL
     * @param headers the request headers (including the Standard Webhooks {@code webhook-*} headers)
     *                as name -&gt; list of values
     * @param body    the raw JSON body exactly as signed
     * @return the delivery outcome (attempt count and optional HTTP {@code 2xx} status code)
     * @throws WebhookDeliveryException if delivery fails (non-2xx response or transport error)
     */
    TransportOutcome sendWithOutcome(String url, Map<String, List<String>> headers, String body);

    /**
     * Per-attempt counterpart for transports that refresh attempt-scoped headers across retries. Defaults to
     * evaluating {@code headersSupplier} once and delegating to {@link #sendWithOutcome(String, Map, String)}.
     *
     * <p><strong>Important:</strong> {@link com.jinternals.webhooks.producer.client.WebhookPublisher} checks
     * {@code OutcomeAwareWebhookTransport} before {@link AttemptAwareWebhookTransport}. Any custom transport
     * that implements <em>both</em> interfaces must override this method; otherwise the default implementation
     * evaluates {@code headersSupplier} once and bypasses {@code sendPerAttempt}.
     *
     * @param url             the absolute destination URL
     * @param messageId       the immutable {@code webhook-id} shared across all attempts
     * @param headersSupplier supplies freshly-signed headers for each attempt
     * @param body            the raw JSON body (whose envelope {@code timestamp} stays fixed across retries)
     * @return the delivery outcome (attempt count and optional HTTP {@code 2xx} status code)
     * @throws WebhookDeliveryException if delivery ultimately fails
     */
    default TransportOutcome sendPerAttemptWithOutcome(
            String url, String messageId, Supplier<Map<String, List<String>>> headersSupplier, String body) {
        return sendWithOutcome(url, headersSupplier.get(), body);
    }
}
