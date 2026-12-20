# Architecture

CreatorHub runs one Spring Boot API and one PostgreSQL database. The React app calls the same-origin `/api` namespace, proxied by Vite locally and Nginx in Compose. Liquibase owns schema changes. Hibernate validates mapped tables at startup.

```mermaid
flowchart LR
    Browser --> Proxy[Vite or Nginx]
    Proxy --> API[Spring MVC API]
    API --> DB[(PostgreSQL)]
    API --> S3[(Private S3-compatible storage)]
    API --> Stripe[Stripe Sandbox]
    Stripe -->|Signed webhooks| API
    DB --> Worker[Outbox and reconciliation workers]
    Worker --> Mail[SMTP / local Mailpit]
    Worker --> Stripe
```

## Module ownership

Packages under `com.creatorhub` use the names below. Implemented workflows cover authentication, profiles and discovery, membership and billing, content and protected media, engagement and notifications, analytics, administration and platform moderation. Health and shared runtime configuration sit outside the business modules.

| Package | Owns |
| --- | --- |
| `auth` | Registration, credential workflows, verification, session rotation and token revocation. Consumes the account and role API from `user`. |
| `user` | Accounts, roles, profile editing, privacy, discovery and access to current profile images. |
| `creator` | Creator onboarding, independent creator identity, categories, free follows, discovery and publication policy. |
| `membership` | Membership tiers, benefits and immutable price revisions. |
| `subscription` | Membership lifecycle and entitlement decisions from confirmed billing outcomes. |
| `billing` | Stripe Sandbox Connect, platform catalog and customer synchronization, Checkout reservations, initial payment evidence and separate signed inboxes. |
| `post` | Post lifecycle, text documents, audiences, tags, attachments and read projections for creator timelines and the following feed. |
| `media` | Bounded image decoding and private S3-compatible object storage for profiles and post assets. |
| `medialibrary` | Creator-owned uploads, quota reservations, asset lifecycle, temporary delivery grants and streaming. |
| `engagement` | Post discussion, creator comment moderation, likes and private bookmarks. |
| `notification` | Delivery preferences, notifications and dispatch. |
| `analytics` | Derived metrics from approved module data. |
| `moderation` | Account moderation HTTP operations through the administration facade, private reports, staff cases and platform visibility decisions. |
| `admin` | Role replacement, restriction workflows, administrative read models, first-administrator bootstrap and audit records. |

## Boundaries

- Organize code within a feature by responsibility when it has a concrete implementation. Controllers use DTOs. Application services own transactions and decisions, and repositories and entities stay internal to their feature.
- Cross-module calls use a narrow API with UUIDs or immutable values. Keep JPA associations inside one module. A cross-module database foreign key protects integrity without introducing a JPA association across modules.
- ArchUnit checks dependency cycles, persistence isolation and HTTP-layer rules. Shared infrastructure depends on neither domain entities nor business packages.
- Administration calls the owning modules to change roles and status or to revoke sessions. Administrative list and detail queries use read-only projections over account data. The account row lock orders those changes with authentication writes. A transaction-scoped PostgreSQL advisory lock serializes the small set of commands that affect administrator availability. [Authorization contract](authorization-contract.md)
- Profile and image authorization belongs to the user module. The media module handles bytes and metadata behind a small storage boundary. Account deactivation belongs to authentication and shares the administrator lock and audit writer. [Profile contract](profile-contract.md)
- The creator module uses the same user authority service and private media boundary. It owns publication checks for its own media and resolves stable creator UUIDs for relationships. [Creator contract](creator-contract.md)
- Membership uses a creator-owned boundary to resolve eligible owners and public creators. Catalog writes serialize under the owner account lock. The module owns tier lifecycle, benefits, ordering, currency and price versions. Billing and content entitlement decisions use these immutable catalog references. [Membership contract](membership-contract.md)
- Post uses the same creator boundary and account lock as membership. The catalog validates tier selections, and a batched billing query supplies currently qualifying original tiers. Public read projections share creator eligibility and resolve publication, follows and audience consistently. Only full detail carries a body. [Post contract](post-contract.md)
- Post attachments use the Media Library's ready asset boundary. Post applies the same audience decision for bodies and asset delivery. The library provides storage and byte ranges while profile media retains its existing paths. [Media contract](media-contract.md)
- Engagement uses the post module's publication and audience decision for comments, likes and saved post projections. The engagement module owns its transactions, reaction uniqueness, moderation and private bookmark pagination. [Engagement ADR](adr/0017-community-engagement.md)
- Billing uses the creator module's current owner policy. It stores a stable creator UUID and a platform-scoped Stripe mapping. Studio mutations use the owner's current session and CSRF controls. The Connect webhook verifies Stripe independently and can reconcile only an existing mapping. No catalog, post or media policy depends on Stripe onboarding. [ADR 013](adr/0013-stripe-connect.md)
- Checkout resolves eligibility and an immutable catalog offer server-side. The billing-owned reservation coordinates checkout creation and independent platform events. Financial reconciliation stores initial subscription identity and payment history without exposing it through the post entitlement boundary. [ADR 014](adr/0014-stripe-checkout.md)
- Billing owns subscription lifecycle snapshots, cancellation intents, invoices, payment evidence and verified paid periods. Its entitlement boundary returns qualifying tiers from current, verified PostgreSQL evidence. Stripe remains the recurring collector and is contacted by reconciliation outside the content request path. [Subscription lifecycle ADR](adr/0015-stripe-subscription-lifecycle.md) · [Entitlement ADR](adr/0016-paid-content-entitlements.md)
- Domain transactions append identifier-only events through the shared outbox writer. The notification module resolves authoritative recipients, checks current post access, and dispatches private in-app and optional email effects. [Notification ADR](adr/0018-notifications-outbox.md)
- Moderation records staff decisions independently of creator lifecycle state. Creator, post and discussion visibility policies apply the platform flags to ordinary reads. Case metadata gives staff a bounded review surface without granting private content access. [Administration and moderation](administration-moderation.md)

Creator Analytics uses read-only reports over billing, catalog and engagement data. It shares the billing entitlement predicate for current recurring metrics and derives the profile from the authenticated Creator Studio owner. Ordinary requests have no provider or notification side effects. [Analytics ADR](adr/0019-creator-analytics.md)

## HTTP and runtime

`GET /api/health` reports process liveness. PostgreSQL and Mailpit have separate startup probes in Compose. The authentication module owns the Spring Security filter chain and uses the user module's internal account service rather than its JPA repositories. Known API and security failures use RFC 9457 with stable codes. [OpenAPI](openapi.yaml) · [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)

Development and test profiles use console output. The production profile uses structured JSON console logs. Datasource credentials come from the environment, and JVM-side auditing and JDBC use UTC instants. Docker Compose provides the local runtime and persistent data stores. Operational production deployment remains deferred. [Local development and deployment](local-development.md)

The frontend separates application setup and routing, page composition, feature queries, UI components and shared HTTP infrastructure. Authentication initializes before protected routes render. The browser holds access tokens in memory, restores sessions through the refresh cookie, and coordinates cookie mutations between tabs using Web Locks where available. Workspace routes verify current account roles before rendering protected data and discard restricted query state when access is lost. Spring Security and service checks enforce the boundary independently of navigation.

The user module supplies effective account status and current roles to request authorization through targeted reads. The authentication module independently checks whether the bearer session remains active. Post reads that require a consistent database snapshot repeat the account and session checks inside that snapshot. [Phase 20 measurements](performance.md)
