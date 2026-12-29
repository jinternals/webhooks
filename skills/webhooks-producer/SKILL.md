---
name: webhooks-producer
description: Send signed Standard Webhooks from a Spring Boot app with the jinternals webhooks-producer-starter. Use when the user wants to send, publish, emit, deliver, or dispatch outgoing webhooks from Spring Boot or Java, notify a partner or customer endpoint via webhook, sign webhook payloads (whsec_ HMAC or whsk_ Ed25519), or write @WebhookClient / @EnableWebhookClients code. Also use to debug WebhookDeliveryException, retries, or rejected deliveries.
license: Apache-2.0
compatibility: Requires Java 21+ and Spring Boot 4.x (webhooks 1.x line). Maven or Gradle.
metadata:
  library: io.github.jinternals:webhooks-producer-starter
  library-line: "1.x"
  docs: https://github.com/jinternals/webhooks/tree/main/docs
---

# Send webhooks with webhooks-producer-starter

The starter turns a declared `@WebhookClient` interface into a sender that builds the
[Standard Webhooks](https://www.standardwebhooks.com/) envelope, signs it fresh on every attempt, POSTs it,
and retries transient failures in-process. **Do not hand-roll any of that** — no `RestClient`/`WebClient`
calls to webhook URLs, no manual HMAC, no manual `webhook-*` headers.

## Step 0 — Check compatibility first

Inspect the build file **and** check how destination URLs are determined before writing code:

| Check | Action |
| --- | --- |
| Spring Boot **4.x**, Java **21+** | Use webhooks **1.x** (this skill). |
| Spring Boot 3.x or older, or Java < 21 | **Stop.** This library does not support it; tell the user. |
| Fixed named destination(s) configured in `webhooks.producer.destinations.<name>` | Use this skill. |
| Dynamic per-customer / per-tenant URLs and secrets stored in a database per call | **Stop and clarify with the user.** `@WebhookClient` binds to a static destination name in configuration and its methods cannot take a per-call URL argument. |

Use the latest `1.x` release from Maven Central
(https://central.sonatype.com/artifact/io.github.jinternals/webhooks-producer-starter). `1.0.0` is the
minimum.

## Step 1 — Add the dependency

Maven:

```xml
<dependency>
  <groupId>io.github.jinternals</groupId>
  <artifactId>webhooks-producer-starter</artifactId>
  <version>1.0.0</version>
</dependency>
```

Gradle (Kotlin DSL):

```kotlin
implementation("io.github.jinternals:webhooks-producer-starter:1.0.0")
```

## Step 2 — Declare a named destination

```yaml
webhooks:
  producer:
    destinations:
      crm:                                          # the name @WebhookClient(destination = "crm") uses
        url: https://partner.example.com/webhooks/crm
        secret: ${CRM_WEBHOOK_SECRET}               # whsec_... shared with the receiver — never hard-code
```

Secret rules (destinations are validated at startup — a bad URL or secret fails boot):

- **`v1` HMAC (default):** `whsec_` + Base64 of 24–64 random bytes; the receiver uses the **same** value.
  If the user needs a new one: `echo "whsec_$(openssl rand -base64 32)"`.
- **`v2a` Ed25519:** `secret` is your `whsk_` **private** key (give the receiver only the `whpk_` public key),
  and `endpoint-id` is **required** (same value as the receiver, must not contain `.`).
- Keep secrets in environment variables / a secrets manager, referenced with `${…}`.
- Destinations (`url` and `secret`) are validated whenever the application context starts — **including every
  `@SpringBootTest`**. An unset `${CRM_WEBHOOK_SECRET}` makes existing tests such as `contextLoads()` fail, so
  also add test-only values in `src/test/resources/application.yaml` (or `.properties`), e.g.
  `url: http://localhost:8080/webhooks/crm` and `secret: whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw` (a public test
  vector; never use it in production).

## Step 3 — Model each event type

The `@WebhookType` value becomes the envelope `type`; the object becomes `data`. Records are preferred.

```java
import com.jinternals.webhooks.core.annotations.WebhookType;

@WebhookType("contact.created")
public record ContactCreated(String id, String email) {}
```

- Keep exactly one class per `type`. (The producer doesn't check this, but if the app also has
  `webhooks-consumer-starter`, duplicate `@WebhookType` values fail startup.)
- If the same codebase also receives these events, reuse the same classes.
- Receivers using this toolkit reject unknown fields, so **adding a field is a breaking change** for them —
  coordinate, or introduce a new type (e.g. `contact.created.v2`).

## Step 4 — Declare the client and enable it

```java
import com.jinternals.webhooks.producer.annotations.WebhookClient;

@WebhookClient(destination = "crm")
public interface CrmWebhooks {
    void send(ContactCreated event);
    void send(ContactUpdated event);   // overloads: each event's @WebhookType sets the wire type
}
```

```java
import com.jinternals.webhooks.producer.annotations.EnableWebhookClients;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@EnableWebhookClients(clients = CrmWebhooks.class)   // or basePackageClasses / basePackages
public class Application {}
```

- `@EnableWebhookClients` is **required** — without it no client bean exists.
- Prefer `clients = …` (explicit, no scanning). With no attributes it scans the annotated class's package.
- Methods take exactly one `@WebhookType` event and return `void` (fire-and-forget) or `WebhookDeliveryResult` (`1.1.0+`, opt-in receipt with `messageId`, `timestamp`, `attempts`, and `Optional<Integer> statusCode`). Failures still throw `WebhookDeliveryException`.

## Step 5 — Inject, call, and handle failure

```java
import com.jinternals.webhooks.producer.transport.WebhookDeliveryException;
import org.springframework.stereotype.Service;

@Service
public class ContactService {

    private final CrmWebhooks crm;

    public ContactService(CrmWebhooks crm) {
        this.crm = crm;
    }

    public void contactCreated(String id, String email) {
        try {
            crm.send(new ContactCreated(id, email));
        } catch (WebhookDeliveryException e) {
            // Retries are already exhausted (or the receiver returned a fatal 3xx/4xx, or transport failed).
            // Inspect e.getStatusCode() (Optional<Integer>, empty on network/timeout/SSRF failure) and
            // e.getRetryAfter() (Optional<Duration>). Decide: enqueue for later, alert, or drop. Don't swallow.
        }
    }
}
```

What the call does:

| Receiver result | Behaviour |
| --- | --- |
| `2xx` | Returns normally. |
| `5xx`, `429`, timeout, connection error | Retried with exponential backoff + jitter, honouring `Retry-After`, up to `retry.max-attempts` (default `3`), then throws. |
| `3xx` redirect, other `4xx`, or host blocked by `security.allowed-hosts` | Throws immediately, no retry. Redirects are never followed. |

- `send` is **synchronous** and blocks the calling thread through all retries (worst case ≈
  attempts × (`connect-timeout` 5s + `read-timeout` 10s) + backoff). Don't call it inside a DB transaction or
  a latency-critical request path; publish after commit (`@TransactionalEventListener(phase = AFTER_COMMIT)`)
  **and** off the request thread (e.g. `@Async` or an executor — `AFTER_COMMIT` alone still blocks the HTTP
  request thread).
- Nothing is persisted. For durable delivery, register a `WebhookDeliveryListener` `@Bean` (dead-letter hook)
  or a custom `WebhookTransport` backed by a queue — see
  [Zero-loss queueing](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/zero-loss-queueing.md).

## Step 6 — Test it

Remember that `validate-destinations-on-startup` runs on **every** `@SpringBootTest` (including pre-existing
ones like `contextLoads()` and `@MockitoBean` slice/context tests), so keep test-only `url` and `secret`
defaults in `src/test/resources/application.yaml` (Step 2).

- **Plain unit tests (no Spring context):** `CrmWebhooks crm = Mockito.mock(CrmWebhooks.class);` and verify
  `crm.send(…)` was called with the expected event.
- **`@SpringBootTest` with a mock client:** declare `@MockitoBean CrmWebhooks crm;` (test-only destination
  properties still need to be valid so startup validation passes).
- **HTTP integration tests:** point the destination `url` at a local stub server (WireMock, MockWebServer, or
  `HttpServer`), supply **both** `url` and `secret`, and assert the request has `webhook-id`,
  `webhook-timestamp`, `webhook-signature` (starting `v1,` for `whsec_` secrets), and a JSON body with `type`,
  `timestamp` (ISO-8601), and `data`:

```java
@SpringBootTest(properties = {
    "webhooks.producer.destinations.crm.url=http://localhost:${wiremock.server.port}/webhooks/crm",
    "webhooks.producer.destinations.crm.secret=whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw"
})
```

To verify the signature in the test, recompute
`base64(HMAC-SHA256(key = base64-decoded part after "whsec_", message = id + "." + timestamp + "." + body))`.

## Common configuration

```yaml
webhooks:
  producer:
    http:
      connect-timeout: 5s
      read-timeout: 10s
    retry:
      max-attempts: 3        # 1 disables retry
      initial-backoff: 500ms
      max-backoff: 5s
    security:
      allowed-hosts: [partner.example.com]   # SSRF allow-list restricting which hosts destination URLs may target
```

## Troubleshooting

| Symptom | Likely cause → fix |
| --- | --- |
| `NoSuchBeanDefinitionException` for the client | Missing `@EnableWebhookClients`, or it doesn't cover the interface's package. |
| Boot fails with `InvalidWebhookClientException` | A `@WebhookClient` is not an interface or has a blank `destination`, or a method doesn't return `void` or `WebhookDeliveryResult`, doesn't take exactly one argument, or its argument class lacks `@WebhookType` (or has a blank value). The message names the interface or method. |
| Boot fails on a destination (`validate-destinations-on-startup`, on by default) | Missing/invalid `url` (needs `http`/`https` and a host); host not in `security.allowed-hosts`; missing or malformed `secret` (including unset `${…}` in `@SpringBootTest` — Step 2); a `whpk_` **public** key on the producer (use the `whsk_` private key); or a `whsk_` destination with a missing `endpoint-id` or one containing `.`. |
| `IllegalArgumentException: Unknown webhook destination` on send | The name in `@WebhookClient(destination = …)` has no entry under `webhooks.producer.destinations` (checked at call time, not at boot). |
| `WebhookDeliveryException` with `e.getStatusCode()` empty | Network / transport failure (connection refused, DNS/TLS error, `connect-timeout` / `read-timeout` exceeded across attempts), or URL rejected at send time by `security.allowed-hosts` / custom `DestinationUrlValidator`. Inspect `e.getCause()`. |
| `WebhookDeliveryException` with status `3xx` | Redirects are never followed (`Redirect.NEVER`) and not retried. Update `url` to the final target URL. |
| `WebhookDeliveryException` with status `400` | Secret mismatch, `endpoint-id` mismatch (`v2a`), receiver clock skew > 5 min, or the receiver's model doesn't declare a field you send. |
| `WebhookDeliveryException` with status `401` / `403` | Receiver requires transport-level authentication (e.g. OAuth2 Bearer). Attach credentials per attempt via a `WebhookRequestInterceptor` `@Bean`. |
| `WebhookDeliveryException` with status `429` / `5xx` | Transient receiver failure persisted past `retry.max-attempts` (check `e.getRetryAfter()`). Enqueue to a dead-letter store via `WebhookDeliveryListener` or use a queue-backed `WebhookTransport`. |
| Calls are slow | Receiver is slow/failing and retries are blocking; tune timeouts/retry or send off-thread (`@Async` / executor). |

## Rules — do not

- Do not call webhook URLs directly with `RestClient`/`WebClient`/`HttpClient` — use the `@WebhookClient`.
- Do not add a URL parameter to `@WebhookClient` methods — destinations are configured by name only.
- Do not compute signatures or set `webhook-*` headers yourself (outside of test assertions).
- Do not set `signing-enabled: false` unless the user explicitly asks **and** the receiver authenticates the
  transport another way.
- Do not load destination URLs from untrusted config/environment sources without setting `security.allowed-hosts`
  (or a custom `DestinationUrlValidator`).
- Do not commit real secrets or private keys.

## Further options (read the docs when needed)

- Extra headers per attempt (e.g. OAuth2 bearer, trace id): a `WebhookRequestInterceptor` `@Bean` —
  [Transport authentication](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/transport-authentication.md)
- Dead-letter capture, retry tuning, `Retry-After` —
  [Reliability](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/reliability.md)
- Secret rotation (dual-signing via `additional-secrets`), `v2a` Ed25519 —
  [Verification & security](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/verification-and-security.md)
- Secrets from a manager, custom transport, custom `RestClient` —
  [Beans & SPIs](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/reference/beans-and-spis.md)
- Every `webhooks.producer.*` property —
  [Configuration reference](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/reference/configuration.md)
- Full docs bundle for AI tools: https://raw.githubusercontent.com/jinternals/webhooks/main/llms-full.txt
