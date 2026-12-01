# Architecture

CreatorHub runs one Spring Boot API and one PostgreSQL database. The React app calls the same-origin `/api` namespace, proxied by Vite locally and Nginx in Compose. Liquibase owns schema changes. Hibernate validates mapped tables at startup.

```mermaid
flowchart LR
    Browser --> Proxy[Vite or Nginx]
    Proxy --> API[Spring MVC API]
    API --> DB[(PostgreSQL)]
```

## Module ownership

Packages under `com.creatorhub` use the names below. Phase 02 implements `user` persistence and `auth` workflows. The other business packages describe future boundaries. Health and shared runtime configuration sit outside the business modules.

| Package | Owns |
| --- | --- |
| `auth` | Registration, credential workflows, verification, session rotation and token revocation. Consumes the account and role API from `user`. |
| `user` | Accounts, password hash persistence, profiles, roles, and account status. |
| `creator` | Creator profile, monetization eligibility, categories and follows. |
| `membership` | Membership tiers, benefits and immutable price revisions. |
| `subscription` | Membership lifecycle and entitlement decisions from confirmed billing outcomes. |
| `billing` | Provider account references, Checkout, financial records, and settlement reconciliation. |
| `post` | Creator publishing, audiences, tags and post attachments. |
| `media` | Storage metadata, upload lifecycle and access to stored assets. |
| `community` | Comments, reactions and bookmarks. Enforces the post's access policy. |
| `notification` | Delivery preferences, notifications and dispatch. |
| `analytics` | Derived metrics from approved module data. |
| `moderation` | Reports, case review, and enforcement through the responsible module. |
| `admin` | Privileged workflows and audit records. |

## Boundaries

- Organize code within a feature by responsibility when it has a concrete implementation. Controllers use DTOs. Application services own transactions and decisions, and repositories and entities stay internal to their feature.
- Cross-module calls use a narrow API with UUIDs or immutable values. Keep JPA associations inside one module. A cross-module database foreign key protects integrity without introducing a JPA association across modules.
- ArchUnit checks dependency cycles, persistence isolation and HTTP-layer rules. Shared infrastructure depends on neither domain entities nor business packages.
- The database design describes an outbox for workflows that need durable retries. Add a dispatcher with the first concrete use case.

## HTTP and runtime

`GET /api/health` reports process liveness. PostgreSQL and Mailpit have separate startup probes in Compose. The authentication module owns the Spring Security filter chain and uses the user module's internal account service rather than its JPA repositories. Known API and security failures use RFC 9457 with stable codes. [OpenAPI](openapi.yaml) · [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)

Development and test profiles use console output. The production profile uses structured JSON console logs. Datasource credentials come from the environment, and JVM-side auditing and JDBC use UTC instants. [Setup](../README.md)

The frontend separates application setup and routing, page composition, feature queries, UI components and shared HTTP infrastructure. Authentication initializes before protected routes render. The browser holds access tokens in memory, restores sessions through the refresh cookie, and coordinates cookie mutations between tabs using Web Locks where available.
