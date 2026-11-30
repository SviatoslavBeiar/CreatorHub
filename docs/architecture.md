# Architecture

CreatorHub is a modular monolith. One Spring Boot process owns API requests and transactions. A React single-page app calls the same-origin `/api` namespace. PostgreSQL persists application data, and Liquibase controls schema changes. Vite proxies development requests and Nginx proxies requests in Compose.

```text
Browser -> Vite (development) or Nginx (Compose) -> Spring MVC /api -> PostgreSQL
```

## Module ownership

| Module | Responsibility and boundary |
| --- | --- |
| Authentication | Identity verification, credentials and session lifecycle. Resolves the authenticated principal through Users. |
| Users | Account identity, profile and global role assignments. |
| Creators | Creator profiles, public creator identity and ownership. |
| Membership tiers | Creator tier definitions, benefit descriptions and sellable pricing revisions. |
| Subscriptions | Membership lifecycle and entitlement decisions. Consumes confirmed Billing outcomes. |
| Billing | Provider integration, external references, payment events, commissions and payout reconciliation. |
| Posts | Creator publishing, audience settings and access decisions using Subscriptions. |
| Media | Upload lifecycle, storage metadata and authorization for media delivery. |
| Comments | Comments and deletion rules within a post's access policy. |
| Notifications | Delivery preferences, notification records and delivery attempts. |
| Analytics | Derived engagement and revenue views using approved module data. |
| Moderation | Reports, case review, enforcement and audit history. |
| Administration | Privileged operations through the owning module's application interface. |

Backend packages under `com.creatorhub` follow these boundaries. The foundation implements infrastructure and a health endpoint. Business module packages document their intended ownership and gain code as their use cases are implemented. The frontend groups its health query and presentation as one feature.

## Module interaction

- Keep controllers, DTOs, application logic and persistence code in the feature that owns them. Create subpackages when the feature needs them.
- Call another module through its application interface and pass UUIDs or immutable data. Keep cross-module dependencies acyclic. Use the owning module for writes and keep JPA relations inside the owning module.
- Place transaction boundaries on application use cases. Introduce durable events when a workflow needs independent retries or asynchronous delivery.
- Validate input at the API boundary and enforce invariants in application logic and database constraints. Serialize DTOs and keep entity mapping explicit.

## Operational interface

The HTTP contract is specified in [openapi.yaml](openapi.yaml). `GET /api/health` verifies that the API process can answer HTTP after startup. It is a liveness signal. PostgreSQL has a separate Compose startup probe. Add a separate readiness signal if deployment needs to check ongoing dependency availability.
