---
name: webhooks-consumer
description: Receive and verify Standard Webhooks in a Spring Boot app with the jinternals webhooks-consumer-starter. Use when the user wants to accept, receive, verify, or handle incoming webhooks in Spring Boot or Java, add a webhook endpoint or receiver, check webhook-signature HMAC (whsec_) or Ed25519 (whpk_) signatures, or write @WebhookType / @WebhookHandler code. Also use to debug 400/413/500 responses from a webhooks-consumer endpoint.
license: Apache-2.0
compatibility: Requires Java 21+ and Spring Boot 4.x (webhooks 1.x line). Maven or Gradle.
metadata:
  library: io.github.jinternals:webhooks-consumer-starter
  library-line: "1.x"
  docs: https://github.com/jinternals/webhooks/tree/main/docs
---

# Receive webhooks with webhooks-consumer-starter

The starter auto-configures a [Standard Webhooks](https://www.standardwebhooks.com/) receiver. The user
declares endpoints in config, writes a `@WebhookType` event class and a `@WebhookHandler` method; the library
does body-size limiting, signature verification, replay protection, strict deserialization, Bean Validation,
and dispatch. **Do not hand-roll any of those steps** — no custom controller, no manual HMAC, no
`@RequestBody` parsing.

## Step 0 — Check compatibility first

Inspect the build file **and** ask what the sender sends before writing code:

| Check | Action |
| --- | --- |
| Spring Boot **4.x**, Java **21+**, Servlet stack (Spring MVC) | Use webhooks **1.x** (this skill). |
| Spring Boot 3.x or older, Java < 21, or WebFlux-only (reactive) | **Stop.** This library does not support it; tell the user. |
| The sender follows [Standard Webhooks](https://www.standardwebhooks.com/): headers `webhook-id`, `webhook-timestamp`, `webhook-signature`, and a JSON body `{"type": "...", "timestamp": "...", "data": {...}}` | Use this skill. |
| The sender uses its own scheme (e.g. Stripe's `Stripe-Signature`, GitHub's `X-Hub-Signature-256`, a different body shape) | **Stop and tell the user.** This library can't verify or parse it; use the provider's own SDK instead. A `whsec_`-looking secret alone does **not** mean the sender is Standard Webhooks–compliant. |

Use the latest `1.x` release from Maven Central
(https://central.sonatype.com/artifact/io.github.jinternals/webhooks-consumer-starter). `1.0.0` is the
minimum.

## Step 1 — Add the dependency

Maven:

```xml
<dependency>
  <groupId>io.github.jinternals</groupId>
  <artifactId>webhooks-consumer-starter</artifactId>
  <version>1.0.0</version>
</dependency>
```

Gradle (Kotlin DSL):

```kotlin
implementation("io.github.jinternals:webhooks-consumer-starter:1.0.0")
```

No `@Enable…` annotation and no `@ComponentScan` changes are needed — it auto-configures from the classpath.

## Step 2 — Declare the endpoint and its secret

```yaml
webhooks:
  consumer:
    endpoints:
      - path: /webhooks/crm                 # absolute, unique, starts with "/"
        secret: ${CRM_WEBHOOK_SECRET}       # whsec_... (shared with the sender) — never hard-code
        # types: [contact.created, contact.updated]   # optional allow-list; omit = accept any known type
```

Secret rules (validated at startup — a bad secret fails boot):

- **`v1` HMAC (default):** `whsec_` + Base64 of 24–64 random bytes, the **same** value the sender uses.
  If the user needs a new one: `echo "whsec_$(openssl rand -base64 32)"`.
- **`v2a` Ed25519:** `secret` is the sender's `whpk_` **public** key, and `endpoint-id` is **required**
  (same value as the sender, must not contain `.`).
- Keep secrets in environment variables / a secrets manager, referenced with `${…}`.
- Secrets are validated whenever the application context starts — **including every `@SpringBootTest`**. An
  unset `${CRM_WEBHOOK_SECRET}` makes existing tests such as `contextLoads()` fail, so also add a test-only
  value in `src/test/resources/application.yaml` (or `.properties`), e.g.
  `webhooks.consumer.endpoints[0].secret: whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw` (a public test vector; never
  use it in production). Because list properties are replaced as a whole, repeat the endpoint's `path` too.

If the app uses **Spring Security**, webhook requests are rejected (`401`/`403`) before the library sees them.
Permit the webhook paths and exempt them from CSRF — the signature is the authentication:

```java
http.authorizeHttpRequests(auth -> auth.requestMatchers("/webhooks/**").permitAll() /* existing rules… */)
    .csrf(csrf -> csrf.ignoringRequestMatchers("/webhooks/**"));
```

## Step 3 — Model each event type

The `@WebhookType` value is the wire `type` string; the class is what the envelope's `data` object
deserializes into. Records are preferred. Put these classes **under the `@SpringBootApplication` package** —
that is where they are discovered. If they live in a shared module with a different package, publish your own
registry covering **all** event packages (it replaces the default scan):

```java
import com.jinternals.webhooks.consumer.registry.WebhookTypeScanner;
import com.jinternals.webhooks.core.registry.WebhookTypeRegistry;
import java.util.List;

// in a @Configuration class
@Bean
WebhookTypeRegistry webhookTypeRegistry() {
    return WebhookTypeScanner.scan(List.of("com.example.app", "com.example.events"));
}
```

```java
import com.jinternals.webhooks.core.annotations.Redact;
import com.jinternals.webhooks.core.annotations.WebhookType;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

@WebhookType("contact.created")
public record ContactCreated(@NotBlank String id, @Email @Redact String email) {}
```

- One class per `type`; duplicates fail at startup.
- The reader is **strict**: any JSON field in `data` that the class doesn't declare → `400`. Model every
  field the sender sends (or agree a schema with them).
- Bean Validation annotations on the class *are* the payload schema — there is no separate config.
- Mark PII with `@Redact` (`@Redact(show = 4)` keeps the last 4 chars visible).

## Step 4 — Write the handler

```java
import com.jinternals.webhooks.consumer.annotations.WebhookHandler;
import com.jinternals.webhooks.consumer.model.WebhookMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ContactWebhookHandlers {

    private static final Logger log = LoggerFactory.getLogger(ContactWebhookHandlers.class);

    @WebhookHandler
    public void onContactCreated(ContactCreated event, WebhookMetadata metadata) {
        log.info("webhook {} received: {}", metadata.webhookId(), metadata.redactedEvent());
        // business logic — must be idempotent (see Step 5)
    }
}
```

- The method lives on a Spring bean. It is selected by its **event parameter type**.
- Parameters: exactly one `@WebhookType` event, plus optionally one `WebhookMetadata`, in either order.
- Every modelled `@WebhookType` needs a handler — a modelled type with no handler returns `500`.
- Log `metadata.redactedEvent()`, **never** the raw event (it contains unredacted values).
- Return normally for success. Throwing in the default `sync` mode returns `500`, so the sender retries.

## Step 5 — Make it safe for retries

Senders retry, so the same `webhook-id` (`metadata.webhookId()`) can arrive more than once.

1. Preferred: make the handler idempotent (upsert, or dedupe on `metadata.webhookId()` in your own store).
2. Cheap single-instance guard (lossy on restart):
   ```yaml
   webhooks:
     consumer:
       in-memory-idempotency: true
   ```
3. Multi-instance: provide a shared `IdempotencyGuard` `@Bean` (e.g. Redis) — see
   [Beans & SPIs](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/reference/beans-and-spis.md).

## Step 6 — Test it with a correctly signed request

Add `spring-boot-starter-webmvc-test` (test scope). Sign exactly as Standard Webhooks `v1` does:
`base64(HMAC-SHA256(key = base64-decoded part after "whsec_", message = id + "." + timestamp + "." + body))`.

```java
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

// List properties are replaced as a whole, so set every field of the endpoint, not just the secret.
@SpringBootTest(properties = {
    "webhooks.consumer.endpoints[0].path=/webhooks/crm",
    "webhooks.consumer.endpoints[0].secret=" + ContactWebhookTest.SECRET
})
@AutoConfigureMockMvc
class ContactWebhookTest {

    static final String SECRET = "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw"; // test-only value

    @Autowired MockMvc mvc;

    @Test
    void validSignatureIsAccepted() throws Exception {
        String id = "msg_test_1";
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String body = "{\"type\":\"contact.created\",\"data\":{\"id\":\"c_1\",\"email\":\"a@example.com\"}}";

        mvc.perform(post("/webhooks/crm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("webhook-id", id)
                        .header("webhook-timestamp", ts)
                        .header("webhook-signature", sign(SECRET, id, ts, body))
                        .content(body))
                .andExpect(status().isNoContent());
    }

    static String sign(String secret, String id, String ts, String body) throws Exception {
        byte[] key = Base64.getDecoder().decode(secret.substring("whsec_".length()));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        byte[] sig = mac.doFinal((id + "." + ts + "." + body).getBytes(StandardCharsets.UTF_8));
        return "v1," + Base64.getEncoder().encodeToString(sig);
    }
}
```

Adjust the path to match the app's config. The test only needs the endpoint(s) it exercises, but list every
field they use (`types`, `endpoint-id`, …). Remember that `validate-secrets-on-startup` runs on **every**
`@SpringBootTest` (including pre-existing ones like `contextLoads()`), so put test-only endpoint config in
`src/test/resources/application.yaml` (Step 2) so `mvn test` / `./gradlew test` passes without env vars. Also
worth testing: a tampered body → `400`; a timestamp older than 5 minutes → `400`.

## Responses the endpoint returns

| Status | Meaning | Sender behaviour |
| --- | --- | --- |
| `204` | Processed (sync) / accepted (async) / duplicate / unknown type under `ack-and-ignore` | Stops |
| `400` | Bad signature, stale timestamp, missing headers, malformed JSON, unknown field, validation failure, unknown type under `reject` | Stops (don't retry) |
| `413` | Body over `max-body-size` (default `256KB`) | Stops |
| `500` | Handler threw (sync), no handler for a modelled type, endpoint misconfigured | Retries |

All error bodies are RFC 7807 `application/problem+json`.

## Troubleshooting

Verification failures return `400` with `type: urn:webhooks:verification-failed` and the cause in `detail`
(the same cause is the `reason` tag on the `webhook.verification.failed` metric):

| Symptom | Likely cause → fix |
| --- | --- |
| Boot fails mentioning the secret or key | Missing/blank `secret`; not `whsec_`/`whpk_`, not Base64, or wrong length; a `whsk_` **private** key configured on the consumer (use the `whpk_` public key); or a `whpk_` endpoint with a missing `endpoint-id` or one containing `.`. |
| `401` or `403` before verification | Spring Security (or CSRF protection) blocked `/webhooks/**`. Permit `/webhooks/**` and exempt it from CSRF (Step 2), unless layering OAuth2/JWT transport auth intentionally. |
| `400` `detail`: `No matching signature found` | Secret differs from the sender's; `endpoint-id` differs from the sender's (`v2a`); or a proxy/filter changed the body. The signature covers the **raw** bytes. |
| `400` `detail`: `Message timestamp too old` / `too new` | Clock skew, a delayed/replayed request, or the sender passed epoch **milliseconds** instead of seconds (`too new`). Fix clocks/units; raise `replay-tolerance` (default `5m`) only if justified. |
| `400` `detail`: `Missing required headers` | A proxy is stripping `webhook-id` / `webhook-timestamp` / `webhook-signature` (or the sender doesn't follow Standard Webhooks — Step 0). |
| `400` `detail`: `No webhook secret configured for this endpoint` | A custom `SecretProvider` returned no secret at request time, or `validate-secrets-on-startup: false` hid a missing `secret` (by default a missing secret fails boot). |
| `400` with `type: urn:webhooks:invalid-payload` or `urn:webhooks:payload-validation-failed` | Sender added a field your `@WebhookType` doesn't declare (strict reader), malformed JSON, or Bean Validation failed. |
| `400` with `type: urn:webhooks:unknown-type` | `unknown-type-policy` is `reject` and `type` has no `@WebhookType` class (or is outside `endpoints[].types`). |
| `204` but handler never ran | `type` has no `@WebhookType` class (or is outside `types`) and policy is `ack-and-ignore`; the class is outside the `@SpringBootApplication` package (publish a `@Bean WebhookTypeRegistry` via `WebhookTypeScanner.scan(...)` — Step 3); or the `webhook-id` was already seen and dropped as a duplicate by `in-memory-idempotency` / a custom `IdempotencyGuard`. |
| `500` with `type: urn:webhooks:no-handler` | A `@WebhookType` class has no matching `@WebhookHandler` method, or the handler class isn't a Spring bean (missing `@Component`). |

## Rules — do not

- Do not write a `@RestController` / `@PostMapping` for webhook paths; the library registers them.
- Do not implement HMAC/Ed25519 verification yourself in production code (tests only, as above).
- Do not set `signature-verification-enabled: false` unless the user explicitly asks **and** the transport is
  authenticated another way (e.g. mTLS, OAuth2).
- Do not set `replay-window-enabled: false` unless the user explicitly asks for a case such as replaying
  stored fixtures or a queue that delays deliveries without re-signing.
- Do not add Servlet filters that read or rewrite the request body before the library sees it.
- Do not commit real secrets.

## Further options (read the docs when needed)

- Slow handlers: `webhooks.consumer.handler.mode: async` (returns `204` before running; failures go to a
  `HandlerFailureListener` bean) — [Reliability](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/reliability.md)
- Secret rotation (`additional-secrets`), `v2a` Ed25519 setup —
  [Verification & security](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/verification-and-security.md)
- OAuth2 bearer in front of signatures —
  [Transport authentication](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/guides/transport-authentication.md)
- Every `webhooks.consumer.*` property —
  [Configuration reference](https://raw.githubusercontent.com/jinternals/webhooks/main/docs/reference/configuration.md)
- Full docs bundle for AI tools: https://raw.githubusercontent.com/jinternals/webhooks/main/llms-full.txt
