package com.jinternals.webhooks.sample.producer.client;

import com.jinternals.webhooks.producer.annotations.WebhookClient;
import com.jinternals.webhooks.producer.transport.WebhookDeliveryResult;
import com.jinternals.webhooks.sample.producer.events.ContactCreated;

/**
 * Demo producer client. The {@code webhooks-producer} library generates a proxy bean for this
 * interface; calling {@link #contactCreated(ContactCreated)} builds the Standard Webhooks envelope from
 * the event's {@code @WebhookType} ({@code contact.created}), signs it, POSTs it to the {@code demo}
 * destination configured under {@code webhooks.producer.destinations.demo}, and returns the opt-in
 * {@link WebhookDeliveryResult} receipt (generated {@code webhook-id}, attempt count, HTTP status).
 *
 * <p>Registered explicitly via {@code @EnableWebhookClients(clients = CrmWebhooks.class)} on
 * {@code ProducerSampleApplication} — the zero-scan, refactor-safe path (see SPEC.md §19).
 */
@WebhookClient(destination = "demo")
public interface CrmWebhooks {

    /** Publish a {@code contact.created} webhook and return its delivery receipt. */
    WebhookDeliveryResult contactCreated(ContactCreated event);
}
