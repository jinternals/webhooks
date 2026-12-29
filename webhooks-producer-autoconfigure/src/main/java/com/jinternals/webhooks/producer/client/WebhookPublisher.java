package com.jinternals.webhooks.producer.client;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.jinternals.webhooks.core.annotations.WebhookType;
import com.jinternals.webhooks.core.model.WebhookHeaders;
import com.jinternals.webhooks.core.secret.SecretProvider;
import com.jinternals.webhooks.producer.config.WebhookProducerProperties;
import com.jinternals.webhooks.producer.config.WebhookProducerProperties.Destination;
import com.jinternals.webhooks.producer.sign.WebhookSigner;
import com.jinternals.webhooks.producer.transport.AttemptAwareWebhookTransport;
import com.jinternals.webhooks.producer.transport.NoOpWebhookDeliveryListener;
import com.jinternals.webhooks.producer.transport.OutcomeAwareWebhookTransport;
import com.jinternals.webhooks.producer.transport.TransportOutcome;
import com.jinternals.webhooks.producer.transport.WebhookDeliveryListener;
import com.jinternals.webhooks.producer.transport.WebhookDeliveryResult;
import com.jinternals.webhooks.producer.transport.WebhookTransport;
import io.micrometer.observation.annotation.Observed;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * The engine behind every {@code @WebhookClient} proxy (see SPEC.md §19): given an event object and a
 * destination name, it derives the {@code type} from the event's {@link WebhookType} annotation, builds the
 * Standard Webhooks envelope, serializes it <strong>once</strong>, signs that exact byte payload, and
 * hands the signed request to the pluggable {@link WebhookTransport}.
 *
 * <p>When paired with an {@link AttemptAwareWebhookTransport} (such as the default
 * {@link com.jinternals.webhooks.producer.transport.RetryingWebhookTransport}), each retry updates
 * {@code webhook-timestamp} and re-computes {@code webhook-signature} while preserving the original
 * {@code webhook-id} and serialized envelope {@code timestamp}, per the Standard Webhooks specification.
 *
 * <p>Stateless and thread-safe.
 */
public class WebhookPublisher {

    private static final Logger log = LoggerFactory.getLogger(WebhookPublisher.class);

    private final ObjectMapper objectMapper;
    private final WebhookSigner signer;
    private final WebhookTransport transport;
    private final SecretProvider<Destination> secretProvider;
    private final WebhookProducerProperties properties;
    private final Clock clock;
    private final WebhookDeliveryListener deliveryListener;
    private final ConcurrentMap<Class<?>, String> eventTypes = new ConcurrentHashMap<>();

    public WebhookPublisher(
            ObjectMapper objectMapper,
            WebhookSigner signer,
            WebhookTransport transport,
            SecretProvider<Destination> secretProvider,
            WebhookProducerProperties properties) {
        this(objectMapper, signer, transport, secretProvider, properties, Clock.systemUTC());
    }

    public WebhookPublisher(
            ObjectMapper objectMapper,
            WebhookSigner signer,
            WebhookTransport transport,
            SecretProvider<Destination> secretProvider,
            WebhookProducerProperties properties,
            Clock clock) {
        this(objectMapper, signer, transport, secretProvider, properties, clock, new NoOpWebhookDeliveryListener());
    }

    public WebhookPublisher(
            ObjectMapper objectMapper,
            WebhookSigner signer,
            WebhookTransport transport,
            SecretProvider<Destination> secretProvider,
            WebhookProducerProperties properties,
            Clock clock,
            WebhookDeliveryListener deliveryListener) {
        this.objectMapper = objectMapper;
        this.signer = signer;
        this.transport = transport;
        this.secretProvider = secretProvider;
        this.properties = properties;
        this.clock = clock;
        this.deliveryListener = deliveryListener;
    }

    /**
     * Build, sign, and send the event to the named destination. When the destination declares
     * {@code additional-secrets}, the payload is <strong>dual-signed</strong> with every secret and all
     * signatures travel in one space-separated {@code webhook-signature} header, for zero-downtime
     * rotation (SPEC.md §19a).
     *
     * @param destinationName the {@code webhooks.producer.destinations.<name>} to publish to
     * @param event           a {@code @WebhookType}-annotated event object
     * @throws IllegalArgumentException if the destination is unknown or the event lacks {@code @WebhookType}
     * @throws IllegalStateException    if the payload cannot be serialized
     *
     * <p>Instrumented with {@link Observed @Observed} (SPEC.md §13): with actuator (and optionally a tracer
     * bridge) on the host classpath this emits a {@code webhook.send} timer and a tracing span. Disable via
     * the standard {@code management.observations.enable.webhook.send=false}.
     */
    @Observed(name = "webhook.send", contextualName = "webhook send")
    public void publish(String destinationName, Object event) {
        doPublish(destinationName, event);
    }

    /**
     * Build, sign, and send the event to the named destination, returning an immutable
     * {@link WebhookDeliveryResult} receipt on success. Failures still fire
     * {@link WebhookDeliveryListener#onDeliveryFailed} and throw
     * {@link com.jinternals.webhooks.producer.transport.WebhookDeliveryException}.
     *
     * @param destinationName the {@code webhooks.producer.destinations.<name>} to publish to
     * @param event           a {@code @WebhookType}-annotated event object
     * @return the delivery receipt (generated {@code webhook-id}, timestamp, attempt count, and optional
     *         HTTP {@code 2xx} status)
     * @throws IllegalArgumentException if the destination is unknown or the event lacks {@code @WebhookType}
     * @throws IllegalStateException    if the payload cannot be serialized
     */
    @Observed(name = "webhook.send", contextualName = "webhook send")
    public WebhookDeliveryResult publishWithResult(String destinationName, Object event) {
        return doPublish(destinationName, event);
    }

    private WebhookDeliveryResult doPublish(String destinationName, Object event) {
        if (event == null) {
            throw new IllegalArgumentException(
                    "Cannot publish a null event to webhook destination: " + destinationName);
        }
        Destination destination = properties.getDestinations().get(destinationName);
        if (destination == null) {
            throw new IllegalArgumentException("Unknown webhook destination: " + destinationName);
        }

        String type = typeOf(event);
        String messageId = "msg_" + UUID.randomUUID();
        Instant eventTimestamp = clock.instant();

        String body = serialize(type, eventTimestamp, event);

        Supplier<Map<String, List<String>>> headersSupplier;
        if (signer.isEnabled()) {
            List<String> secrets = resolveSecrets(destinationName, destination);
            headersSupplier = () -> signedHeaders(destination.getEndpointId(), secrets, messageId, body);
        } else {
            // Signing disabled (NoOpWebhookSigner): no secret required, no webhook-signature header.
            headersSupplier = () -> unsignedHeaders(messageId);
        }

        TransportOutcome outcome;
        if (transport instanceof OutcomeAwareWebhookTransport outcomeAware) {
            TransportOutcome reported =
                    outcomeAware.sendPerAttemptWithOutcome(destination.getUrl(), messageId, headersSupplier, body);
            outcome = reported != null ? reported : TransportOutcome.accepted();
        } else if (transport instanceof AttemptAwareWebhookTransport attemptAware) {
            attemptAware.sendPerAttempt(destination.getUrl(), messageId, headersSupplier, body);
            outcome = TransportOutcome.accepted();
        } else {
            transport.send(destination.getUrl(), headersSupplier.get(), body);
            outcome = TransportOutcome.accepted();
        }

        WebhookDeliveryResult result = new WebhookDeliveryResult(
                messageId,
                type,
                destinationName,
                destination.getUrl(),
                eventTimestamp,
                outcome.attempts(),
                outcome.statusCode());
        notifySuccess(result);
        return result;
    }

    private void notifySuccess(WebhookDeliveryResult result) {
        try {
            deliveryListener.onDeliverySucceeded(result);
        } catch (RuntimeException listenerError) {
            log.warn(
                    "WebhookDeliveryListener threw while handling successful delivery to {} "
                            + "(the delivery succeeded and its result is still returned to the caller)",
                    result.url(),
                    listenerError);
        }
    }

    private List<String> resolveSecrets(String destinationName, Destination destination) {
        List<String> secrets = secretProvider.secretsFor(destination);
        if (secrets == null || secrets.isEmpty()) {
            throw new IllegalStateException("No signing secret configured for webhook destination: " + destinationName);
        }
        for (String secret : secrets) {
            if (secret == null || secret.isBlank()) {
                throw new IllegalStateException(
                        "SecretProvider returned a null/blank signing secret for webhook destination: "
                                + destinationName);
            }
        }
        return secrets;
    }

    private Map<String, List<String>> signedHeaders(
            @Nullable String endpointId, List<String> secrets, String messageId, String body) {
        long attemptSeconds = clock.instant().getEpochSecond();
        String signature = sign(secrets, endpointId, messageId, attemptSeconds, body);
        return Map.of(
                WebhookHeaders.ID, List.of(messageId),
                WebhookHeaders.TIMESTAMP, List.of(Long.toString(attemptSeconds)),
                WebhookHeaders.SIGNATURE, List.of(signature));
    }

    private Map<String, List<String>> unsignedHeaders(String messageId) {
        long attemptSeconds = clock.instant().getEpochSecond();
        return Map.of(
                WebhookHeaders.ID, List.of(messageId),
                WebhookHeaders.TIMESTAMP, List.of(Long.toString(attemptSeconds)));
    }

    /**
     * Sign the payload with every resolved secret and combine them into one {@code webhook-signature}
     * header value (see SPEC.md §19a). With a single secret this is just that one signature; with
     * {@code additional-secrets} configured for rotation it is a space-separated list of signatures over
     * the same payload, so a receiver that accepts the primary <em>or</em> any additional secret
     * verifies successfully — zero-downtime blue/green rotation.
     */
    private String sign(
            List<String> secrets, @Nullable String endpointId, String messageId, long timestamp, String payload) {
        @Nullable String combined = null;
        for (String secret : secrets) {
            String sig = signer.sign(secret, endpointId, messageId, timestamp, payload);
            combined = (combined == null) ? sig : combined + " " + sig;
        }
        return java.util.Objects.requireNonNull(combined);
    }

    /** The {@code type} string from the event's {@link WebhookType} annotation, cached per event class. */
    private String typeOf(Object event) {
        return eventTypes.computeIfAbsent(event.getClass(), WebhookPublisher::resolveType);
    }

    private static String resolveType(Class<?> eventClass) {
        WebhookType type = eventClass.getAnnotation(WebhookType.class);
        if (type == null) {
            throw new IllegalArgumentException("Event " + eventClass.getName() + " is not annotated with @WebhookType");
        }
        if (type.value().isBlank()) {
            throw new IllegalArgumentException("Event " + eventClass.getName() + " has a blank @WebhookType value");
        }
        return type.value();
    }

    @JsonPropertyOrder({"type", "timestamp", "data"})
    private record OutboundEnvelope(String type, String timestamp, Object data) {}

    /** Serialize the full envelope {@code {type, timestamp, data}} in a single streaming pass. */
    private String serialize(String type, Instant timestamp, Object event) {
        try {
            return objectMapper.writeValueAsString(new OutboundEnvelope(type, timestamp.toString(), event));
        } catch (JacksonException e) {
            throw new IllegalStateException("Failed to serialize webhook payload: " + e.getMessage(), e);
        }
    }
}
