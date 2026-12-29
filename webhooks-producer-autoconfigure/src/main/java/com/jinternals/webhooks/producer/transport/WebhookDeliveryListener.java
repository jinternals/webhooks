package com.jinternals.webhooks.producer.transport;

/**
 * Outbound delivery lifecycle hook for the stateless producer (see SPEC.md §20).
 *
 * <ul>
 *   <li>{@link #onDeliveryFailed(DeliveryFailure)} is the dead-letter hook: it fires <strong>once per
 *       delivery</strong> at the moment {@link RetryingWebhookTransport} stops trying (a fatal {@code 4xx}
 *       or a retryable failure whose {@code max-attempts} are exhausted), immediately <em>before</em> the
 *       exception is rethrown to the caller. Intermediate retry attempts are not reported here (they are
 *       logged at {@code WARN}).</li>
 *   <li>{@link #onDeliverySucceeded(WebhookDeliveryResult)} is an optional {@code default} hook invoked once
 *       by {@link com.jinternals.webhooks.producer.client.WebhookPublisher} when a delivery succeeds (either
 *       a {@code 2xx} HTTP response or acceptance by a custom/queue transport).</li>
 * </ul>
 *
 * <p>The default is {@link NoOpWebhookDeliveryListener}; publish a {@code @Bean WebhookDeliveryListener}
 * to receive callbacks (it is {@code @ConditionalOnMissingBean}).
 *
 * <p><strong>Contract.</strong> Implementations should be fast and must not throw: the toolkit isolates both
 * callbacks so a misbehaving listener cannot mask the original {@link WebhookDeliveryException} or turn a
 * successful delivery into a failure.
 */
@FunctionalInterface
public interface WebhookDeliveryListener {

    /**
     * Invoked once when a delivery is abandoned, before the failure is rethrown to the caller.
     *
     * @param failure the abandoned delivery (signed request, attempt count, last cause)
     */
    void onDeliveryFailed(DeliveryFailure failure);

    /**
     * Optional hook invoked once when a delivery succeeds (either a {@code 2xx} HTTP response or acceptance
     * by a custom/queue transport). Defaults to a no-op so {@link WebhookDeliveryListener} remains a
     * {@link FunctionalInterface} and existing implementations stay source- and binary-compatible.
     *
     * <p>Like {@link #onDeliveryFailed}, implementations should be fast and must not throw; the toolkit
     * isolates any thrown exception so a misbehaving listener cannot turn a successful delivery into a failure.
     *
     * @param result the immutable delivery receipt
     */
    default void onDeliverySucceeded(WebhookDeliveryResult result) {}
}
