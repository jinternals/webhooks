# AGENTS.md

Guidance for AI coding agents working **on this repository** (the Webhooks Toolkit for Spring Boot).
Format: [agents.md](https://agents.md). Human contributors: see [CONTRIBUTING.md](CONTRIBUTING.md) — this file
summarises it for agents and never contradicts it.

> Using the library *in your own app* (not changing it)? Install the Agent Skills in [`skills/`](skills/)
> or point your assistant at [`llms.txt`](llms.txt) instead.

## Project overview

A [Standard Webhooks](https://www.standardwebhooks.com/)-compliant toolkit for sending and receiving webhooks in
Spring Boot, published to Maven Central as `io.github.jinternals:*`.

- **Consumer** — verifies (`v1` HMAC-SHA256 / `v2a` Ed25519), deserializes, validates, and dispatches inbound
  webhooks to `@WebhookHandler` methods.
- **Producer** — builds, signs, and delivers outbound webhooks from `@WebhookClient` interfaces with in-process retry.
- **Design scope:** stateless by design — no persistence, no queue, no delivery history. Do not add storage.

Stack: Java 21, Spring Boot 4.2.x (Spring Framework 7, Jackson 3), Maven 3.9+, JSpecify, Lombok.
Release lines: `1.x` → Spring Boot 4.x (this branch: `main`), `2.x` reserved for Spring Boot 5.x.

## Repository layout

| Path | What it is |
| --- | --- |
| `webhooks-core/` | Shared wire model, `@WebhookType`, `@Redact`, redactor, type registry, `SecretProvider<T>`, key/signature utils (`com.jinternals.webhooks.core.*`). |
| `webhooks-consumer-autoconfigure/` | Receiver auto-configuration (`com.jinternals.webhooks.consumer.*`: `web`, `verify`, `dispatch`, `registry`, `validation`, `idempotency`, `metrics`, …). |
| `webhooks-consumer-starter/` | Thin starter POM for receiver apps. No code. |
| `webhooks-producer-autoconfigure/` | Sender auto-configuration (`com.jinternals.webhooks.producer.*`: `client`, `sign`, `transport`, `security`, …). |
| `webhooks-producer-starter/` | Thin starter POM for sender apps. No code. |
| `webhooks-sample/` | **Separate Maven reactor** of runnable demo apps + Docker integration tests. Consumes the *installed* libraries. |
| `docs/` | The documentation site (guides, reference, operations). `docs/reference/SPEC.md` is the design spec. |
| `skills/` | Agent Skills ([agentskills.io](https://agentskills.io)) for library *users*. |
| `llms.txt`, `llms-full.txt` | AI-readable docs index and full-docs bundle ([llmstxt.org](https://llmstxt.org)). `llms-full.txt` is generated. |

## Build and test commands

```bash
mvn test                                         # fast inner loop
mvn clean verify                                 # build + tests + 100% JaCoCo gate (~1 min)
mvn -T 1C clean verify -Pmutation,format         # full CI gate: Spotless + 100% JaCoCo + 100% PIT
mvn -pl webhooks-consumer-autoconfigure -am verify   # one module (add -Pmutation for PIT)

# Samples (separate reactor; install the libraries first)
mvn install -DskipTests
mvn -f webhooks-sample/pom.xml -Pformat verify
bash webhooks-sample/integration-test.sh         # Docker required (also -nats.sh, -auth.sh)

# Docs bundle for AI tools — rerun after editing llms.txt or anything in docs/
python3 scripts/generate_llms_full.py           # --check exits non-zero if llms-full.txt is stale
```

## Code style

- Formatting is enforced by Spotless + Palantir Java Format (4-space indent, 120 columns).
  Run `mvn spotless:apply` (and `mvn -f webhooks-sample/pom.xml spotless:apply` for samples) before finishing.
- Null-safety: library packages are `@NullMarked` (JSpecify) via `package-info.java` — mark nullable values
  `@Nullable`. NullAway (Error Prone) enforces this at compile time in the `webhooks-sample` reactor.
- Public API types and SPIs need Javadoc. The release build runs doclint — a broken `{@link}` fails CI.
- Auto-configured beans back off with `@ConditionalOnMissingBean` so users can replace them. Keep it that way
  for any new bean; document new extension points in `docs/reference/beans-and-spis.md`.
- Error messages must never echo secret values.

## Testing rules (CI will fail otherwise)

- **100% line and branch coverage** (JaCoCo) on every library module, on every `mvn verify`.
- **100% mutation score** (PITest, `STRONGER` mutators) with `-Pmutation` — always on in CI.
  Tests must *assert* behaviour; tests that merely execute code leave mutants alive.
- Never lower thresholds. If something truly can't be unit-tested, exclude it in that module's `pom.xml` with a
  comment explaining why, and call it out in the PR description.
- Reports: `<module>/target/site/jacoco/`, `<module>/target/pit-reports/`.

## Docs and changelog

Any user-visible behaviour change must update, in the same change:

1. `README.md` (quick reference) and the relevant page under `docs/`;
2. `docs/reference/SPEC.md` for spec-level behaviour;
3. `docs/reference/configuration.md` for any new/changed `webhooks.*` property;
4. the matching skill under `skills/` if it changes how users write consumer/producer code;
5. an entry under **Unreleased** in `CHANGELOG.md` (Keep a Changelog format);
6. then regenerate `llms-full.txt` with `python3 scripts/generate_llms_full.py`. A new page under `docs/` must
   also be listed in `llms.txt` (the script fails otherwise).

## Security considerations

- Signature verification happens **before** parsing, logging, or dispatch. Do not move any processing ahead of it
  (the only exception is the `max-body-size` check, which is deliberately first).
- Constant-time signature comparison only. Sensitive headers stay redacted in `WebhookMetadata`.
- The replay window is on by default (`5m`). Don't change secure defaults without an issue discussion.
- Report vulnerabilities privately per [SECURITY.md](SECURITY.md) — never in public issues or commits.

## Git and PR conventions

- Branch from `main` (e.g. `fix/clock-skew-overflow`). Maintenance branches are `1.0.x`-style.
- Imperative, focused commit messages ("Add …", "Fix …"). Reference issues with `Fixes #123`.
- Features or API changes: an issue discussing the design should exist first — the scope is deliberately small.
- Don't bump versions or edit release workflows unless asked; see `docs/operations/releasing.md`.
