# CreatorHub

**Full-stack creator membership platform** built as an end-to-end software engineering portfolio project. CreatorHub lets independent creators publish content, build communities and offer paid memberships, while readers discover creators, follow free content and unlock premium posts with verified subscriptions.

![Java 25](https://img.shields.io/badge/Java-25-ED8B00?logo=openjdk&logoColor=white) ![Spring Boot 4.2](https://img.shields.io/badge/Spring_Boot-4.2-6DB33F?logo=springboot&logoColor=white) ![React 19](https://img.shields.io/badge/React-19-149ECA?logo=react&logoColor=white) ![TypeScript 6](https://img.shields.io/badge/TypeScript-6-3178C6?logo=typescript&logoColor=white) ![PostgreSQL 18](https://img.shields.io/badge/PostgreSQL-18-4169E1?logo=postgresql&logoColor=white) ![Docker Compose](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white) ![Stripe Sandbox](https://img.shields.io/badge/Stripe-Sandbox-635BFF?logo=stripe&logoColor=white) [![CI](https://github.com/SviatoslavBeiar/CreatorHub/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/SviatoslavBeiar/CreatorHub/actions/workflows/ci.yml)

[Features](#product-features) · [Architecture](#system-architecture) · [Payments](#payments-and-premium-access) · [Performance](#measured-performance) · [Testing](#automated-testing-and-ci) · [Get started](#run-locally) · [Demo](docs/demo.md)

## Product features

| Audience             | Capabilities                                                                                                                                                                                                                     |
| -------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Members and visitors | Verified registration, session management, personal profiles and privacy, discovery, creator follows, following feed, public and gated posts, comments, replies, likes, private bookmarks, notifications and membership history. |
| Creators             | Onboarding, branded storefronts, owner-only preview, post drafts and publishing, rich text and attachments, media library, monthly and yearly tier offers, Stripe Connect Sandbox onboarding, and analytics with CSV exports.    |
| Moderators           | Scoped report and case review, assignment, decisions, reversible restrictions on eligible posts and comments, and auditable actions.                                                                                             |
| Administrators       | Account and role administration, restrictions, audit logs, creator storefront moderation, operational dashboard and read-only currency-separated financial summaries.                                                            |

### Discover, follow and publish

<p align="center"><a href="docs/screenshots/creator-studio-preview.png"><img src="docs/screenshots/creator-studio-preview.png" width="900" alt="Creator Studio published page preview"></a></p>

_Owner-only Studio preview of the published creator page, with edit, unpublish and public-view controls._

The responsive interface supports both light and dark themes. React Router separates public, authenticated and staff workspaces, and TanStack Query handles server state. Secondary workspaces load on demand.

## System architecture

CreatorHub is a **modular monolith** with explicit domain ownership and transactional boundaries. One deployable Spring Boot API keeps the local system straightforward to operate while narrow interfaces, ArchUnit checks and separate persistence ownership keep features independently understandable.

```mermaid
flowchart LR
    Browser[React + TypeScript] --> Proxy[Nginx / Vite same-origin proxy]
    Proxy --> API[Spring Boot API]
    API --> Auth[Authentication and authorization]
    API --> Domain[Creator, membership, content and social modules]
    API --> Staff[Analytics and administration]
    Auth --> DB[(PostgreSQL 18)]
    Domain --> DB
    Staff --> DB
    Domain --> Storage[(Private S3-compatible storage)]
    Domain --> Billing[Billing and reconciliation]
    Billing --> Stripe[Stripe Sandbox]
    Stripe -->|Signed webhooks| Billing
    Billing --> DB
    DB --> Outbox[Transactional outbox workers]
    Outbox --> SMTP[SMTP / local Mailpit]
```

| Layer                    | Technologies and decisions                                                                                                                                       |
| ------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Backend                  | Java 25, Spring Boot 4.2, Spring MVC, Spring Security, JPA/Hibernate and JDBC projections. Services own transactions and business authorization.                 |
| Frontend                 | React 19, TypeScript 6, Vite 8, React Router, TanStack Query, Tailwind CSS 4. Domain API adapters and on-demand workspace routes separate data and presentation. |
| Persistence              | PostgreSQL 18, Liquibase, UUIDs, foreign keys, constraints, row locks and immutable price revisions. Hibernate validates mapped tables on startup.               |
| Storage and integrations | Private SeaweedFS S3-compatible storage, Stripe Connect/Checkout Sandbox, Mailpit for local email and durable webhook inboxes.                                   |
| Tooling                  | Docker Compose, Maven Wrapper, npm, GitHub Actions, JUnit/Testcontainers, Vitest, Playwright, k6 and Chrome performance instrumentation.                         |

### Database and domain model

```mermaid
erDiagram
    users ||--|| user_profiles : owns
    users ||--o{ auth_sessions : signs_in_with
    users ||--o| creator_profiles : owns
    users ||--o{ creator_follows : follows
    creator_profiles ||--o{ creator_follows : receives
    creator_profiles ||--o{ membership_tiers : offers
    membership_tiers ||--o{ tier_prices : versions
    creator_profiles ||--o{ posts : publishes
    posts ||--o{ post_media : attaches
    media_assets ||--o{ post_media : referenced_by
    posts ||--o{ comments : receives
    users ||--o{ content_reports : submits
    moderation_cases ||--o{ content_reports : groups
    users ||--o{ checkout_sessions : starts
    tier_prices ||--o{ checkout_sessions : selects
    checkout_sessions ||--o| stripe_subscriptions : produces
    stripe_subscriptions ||--o{ stripe_invoices : bills
    stripe_subscriptions ||--o{ stripe_paid_periods : verifies
```

This simplified model shows the principal relationships. Financial amounts are stored in integer minor units with currency, and provider identities and verified paid periods are retained for independent entitlement checks. Logical restrictions preserve content and audit history. Schema changes are appended through versioned Liquibase migrations and checked on fresh and populated PostgreSQL databases.

[Architecture](docs/architecture.md) · [Database model](docs/database.md) · [Architectural decisions](docs/adr/) · [OpenAPI 3.1 contract](docs/openapi.yaml)

## Security and account management

Authentication uses verified email accounts, Argon2id password hashing, short-lived RSA-signed JWT access tokens held in browser memory and rotated refresh tokens in HttpOnly cookies. Refresh rotation, replay handling, live session checks, CSRF and trusted-origin validation protect browser mutations. Session revocation remains effective after access tokens have been issued. Explicit server-side role, account-state, resource ownership, publication and audience checks enforce access independently of client navigation.

<p align="center"><a href="docs/screenshots/active-sessions.png"><img src="docs/screenshots/active-sessions.png" width="900" alt="Active sessions list with current device, activity timestamps, expiration and revocation actions"></a></p>

_Active sessions show signed-in devices, last activity and expiration with individual revocation and sign-out-everywhere controls._

[Authentication](docs/authentication-contract.md) · [Authorization](docs/authorization-contract.md) · [Security design](docs/security.md)

## Payments and premium access

Stripe Sandbox integration separates creator payment readiness from content publishing. Creators complete Stripe-hosted Connect onboarding and synchronize payment and payout capabilities. When eligible, a member selects a current price. The backend reserves the operation, validates the offer and destination, creates hosted Checkout and reconciles verified provider evidence through signature-checked webhooks and bounded retries. Subscription lifecycle supports cancellation, renewal and reconciliation of invoices and paid periods. A redirect alone cannot unlock content.

<table>
  <tr><td width="50%"><a href="docs/screenshots/monetization-onboarding-required.png"><img src="docs/screenshots/monetization-onboarding-required.png" width="570" alt="Studio Monetization onboarding required and Checkout unavailable"></a></td><td width="50%"><a href="docs/screenshots/monetization-ready.png"><img src="docs/screenshots/monetization-ready.png" width="570" alt="Studio Monetization with payment processing and payouts ready in Sandbox"></a></td></tr>
  <tr><td>Initial connection state shows outstanding requirements and unavailable Checkout.</td><td>After synchronization, the Studio shows submitted details, payment and payout readiness in Sandbox.</td></tr>
  <tr><td colspan="2" align="center"><a href="docs/screenshots/stripe-hosted-onboarding.png"><img src="docs/screenshots/stripe-hosted-onboarding.png" width="740" alt="Stripe-hosted Sandbox onboarding shows identity verification in progress"></a><br>Stripe-hosted test onboarding indicates that identity verification is pending.</td></tr>
</table>

<table>
  <tr><td width="50%"><a href="docs/screenshots/stripe-hosted-checkout.png"><img src="docs/screenshots/stripe-hosted-checkout.png" width="570" alt="Stripe Sandbox Checkout for the Expedition Club monthly tier with empty payment fields"></a></td><td width="50%"><a href="docs/screenshots/checkout-payment-confirmed.png"><img src="docs/screenshots/checkout-payment-confirmed.png" width="570" alt="CreatorHub Stripe Checkout return with confirmed initial Sandbox payment and active subscription"></a></td></tr>
  <tr><td>Stripe-hosted Checkout presents the selected monthly offer and test payment form.</td><td>CreatorHub displays the confirmed initial Sandbox payment and active provider subscription.</td></tr>
</table>

Premium access evaluates current verified paid coverage and tier eligibility against PostgreSQL evidence. The same decision protects post bodies, discussion and attachments. Locking a post returns its intended teaser while withholding protected content.

<table>
  <tr><td width="43%" align="center"><a href="docs/screenshots/creator-storefront.png"><img src="docs/screenshots/creator-storefront.png" width="365" alt="Olivia Bennett storefront with membership tiers and a locked paid post preview"></a></td><td width="57%" align="center"><a href="docs/screenshots/premium-post-unlocked.png"><img src="docs/screenshots/premium-post-unlocked.png" width="500" alt="Unlocked paid Lightroom workflow article with full content and attachment section"></a></td></tr>
  <tr><td>Creator storefront with cover, categories, membership pricing and recent posts. The paid Lightroom post card is marked locked.</td><td>Full Lightroom article under an authorized view, including the attachment section.</td></tr>
</table>

[Stripe design and Sandbox setup](docs/payments.md) · [Subscription lifecycle ADR](docs/adr/0015-stripe-subscription-lifecycle.md) · [Entitlement ADR](docs/adr/0016-paid-content-entitlements.md)

### Private media and notifications

Uploads are validated and stored privately through the media service. Profile images have purpose-specific access rules. Post assets use quota reservations, ownership and readiness checks, temporary delivery grants and streaming with byte-range support. Access is evaluated again when protected bytes are requested. The browser never receives storage credentials.

A transactional outbox records events alongside the originating state change. Bounded workers process durable events and deduplicate per recipient while honoring notification preferences. Notifications cover supported creator, community, billing and moderation events through in-app delivery and optional email. A durable, signature-verified Stripe inbox separately handles external events and retries.

[Media contract](docs/media-contract.md) · [Outbox and notification ADR](docs/adr/0018-notifications-outbox.md)

## Creator analytics and administration

Creator Studio derives revenue, membership, audience, engagement and recurring revenue metrics from persisted evidence, with date range, timezone and currency filters and CSV exports. Financial totals stay currency-separated. Unavailable data is represented explicitly.

<p align="center"><a href="docs/screenshots/creator-analytics.png"><img src="docs/screenshots/creator-analytics.png" width="900" alt="Creator analytics filters, revenue cards, charts and recurring metrics"></a></p>

_Creator analytics shows filters, CSV export controls, local Sandbox collection totals and fee breakdown, revenue and paid-member trends, and recurring-revenue snapshots._

Staff review user reports in scoped moderation cases. Assignment, review, resolution and restoration are recorded with audit events. Platform visibility is independent of creator publication and audience decisions. Administrators also get a real-data operational overview and read-only financial summaries.

<table>
  <tr><td width="50%"><a href="docs/screenshots/administration-dashboard.png"><img src="docs/screenshots/administration-dashboard.png" width="570" alt="Administration dashboard with platform account and activity metrics and recent audit events"></a></td><td width="50%"><a href="docs/screenshots/moderation-cases.png"><img src="docs/screenshots/moderation-cases.png" width="570" alt="Moderation case queue with filters and resolved post case"></a></td></tr>
  <tr><td>Administrative account, platform and moderation counters with recent audit activity.</td><td>Filterable case queue showing a resolved post case with a platform restriction.</td></tr>
</table>

Staff account and internal record identifiers were masked in the supplied screenshots. Captures contain local demo and Sandbox data. Click any image for its original resolution.

[Analytics metric contract](docs/adr/0019-creator-analytics.md) · [Administration and moderation](docs/administration-moderation.md) · [Screenshot index](docs/screenshots/README.md)

## Measured performance

Phase 20 compared baseline and optimized images on the same local hardware and synthetic dataset with 600 creators, 67,882 follows and 4,912 posts. Results below are controlled local measurements, with three virtual users for API workloads and a throttled mobile Chrome profile for navigation.

| Metric                                          |   Baseline |    Optimized |        Change |
| ----------------------------------------------- | ---------: | -----------: | ------------: |
| Follower-ranked discovery P95                   |  384.19 ms |     26.77 ms |   93.0% lower |
| Discovery throughput                            | 8.67 req/s | 135.74 req/s |         15.7× |
| Admin user directory SQL statements per request |          9 |            5 |   44.4% fewer |
| Following feed SQL statements per request       |         15 |            9 |   40.0% fewer |
| Analytics overview SQL statements per request   |         16 |           11 |   31.3% fewer |
| Landing JavaScript transferred                  |  576,413 B |    186,196 B | 67.7% smaller |
| Mobile landing LCP                              |   4,936 ms |     2,648 ms |   46.4% lower |

**210,054 timed HTTP requests with zero errors** across 96 runs and 16 endpoints. Query planning changes aggregate eligible follows using the existing index, targeted account/role projections avoid unnecessary Hibernate hydration, and analytics reuses financial evidence. Lazy route loading and static compression reduce initial transfer. Feed and analytics HTTP latency varied despite fewer SQL calls. Phase 16 repeated focused discovery/feed measurements with 16,316 requests and zero errors, preserving statement counts of 4, 4 and 9. These measurements describe the local benchmark environment.

[Complete methodology, results and limitations](docs/performance.md) · [Phase 16 regression comparison](docs/administration-moderation.md#focused-performance-comparison)

## Automated testing and CI

Latest reviewed main CI recorded 230 backend tests with zero failures, errors or skips and 164 frontend tests across 16 files. Phase 16 local verification also recorded 18 passing Playwright journeys, production builds, clean and populated migrations and Hibernate validation. The Phase 16 PR and reviewed main baseline passed backend, frontend and Compose GitHub Actions jobs.

- **Backend** uses JUnit, Testcontainers PostgreSQL and deterministic Stripe adapter fixtures for database, authorization, entitlement, moderation and billing behavior.
- **Frontend** uses Vitest and Testing Library alongside type checking, ESLint, formatting and the production build.
- **End-to-end** uses Playwright with isolated accounts, storage, Mailpit and Sandbox fixture adapters. Genuine Stripe Sandbox verification is a separate manual workflow.
- **CI** builds and verifies the backend, frontend and Compose connectivity on pushes and pull requests. The repository has local deployment instructions and Docker images. Production delivery is a future milestone.

[CI workflow](.github/workflows/ci.yml) · [Phase 16 PR checks](https://github.com/SviatoslavBeiar/CreatorHub/actions/runs/49314437036) · [Reviewed main CI](https://github.com/SviatoslavBeiar/CreatorHub/actions/runs/50517363644) · [Test instructions](docs/local-development.md#run-checks)

## Run locally

Install Java 25, Docker with Compose v2 and Git. For standalone development, install Node.js 26 with npm. From a fresh checkout:

```sh
git clone https://github.com/SviatoslavBeiar/CreatorHub.git
cd CreatorHub
cp .env.example .env
# Set a local POSTGRES_PASSWORD in .env before startup.
java scripts/GenerateDevAuthKeys.java
java scripts/GenerateDevMediaCredentials.java
docker compose up -d --build --wait
curl --fail http://127.0.0.1:3000/api/health
```

On Windows PowerShell, use `Copy-Item .env.example .env` for the template. On POSIX, set `CREATORHUB_BACKEND_USER` to the UID:GID that owns the generated key directory if needed. Keep generated keys, media credentials and named volumes across restarts. Stripe defaults to disabled for fresh local setups. The trusted frontend origin must match the browser URL.

| Service                | Local URL                                                     |
| ---------------------- | ------------------------------------------------------------- |
| CreatorHub frontend    | [127.0.0.1:3000](http://127.0.0.1:3000)                       |
| Same-origin API health | [127.0.0.1:3000/api/health](http://127.0.0.1:3000/api/health) |
| Backend health         | [127.0.0.1:8080/api/health](http://127.0.0.1:8080/api/health) |
| Mailpit                | [127.0.0.1:8025](http://127.0.0.1:8025)                       |

Register, open the email verification link in Mailpit, and sign in. Use `docker compose stop` to pause the stack while retaining data. See [local development and deployment](docs/local-development.md) for existing project-specific configuration, independent development ports, automated checks and Stripe overlays, and [manual verification](docs/manual-verification.md) for first administrator bootstrap and feature workflows.

## Portfolio demo

The local portfolio dataset uses fictional people and original generated imagery. It includes Olivia Bennett, a photographer, Daniel Morgan, a software engineer, Emma Wilson, a free follower, and James Carter, a member shown completing a Sandbox purchase. Each creator has a storefront, two tier offers and three posts covering public, follower-only and paid content. Demo credentials and fixture scripts stay in the local ignored directory. On a fresh checkout, use the documented manual workflows to recreate the sample independently.

[Demo walkthrough, six post routes and screenshot context](docs/demo.md)

## Known limitations and roadmap

- Phases 00–17 and 20 have implemented and verified milestones recorded in [PLANS.md](PLANS.md). Phase 16 was merged through PR #17. Phase 18 security audit/penetration testing, Phase 19 final integration testing and Phase 21 release deployment remain deferred.
- Billing is verified in Stripe Sandbox. Complete refund, dispute, transfer reversal and payout reconciliation, financial retention policies and real-payment operational review remain future work.
- Performance evidence comes from local synthetic workloads. Sustained production load, external clients, CDN behavior and field Core Web Vitals remain unmeasured.
- The current deployment model is local Docker Compose. Production readiness still requires real infrastructure configuration, operational alerting and verified backup/restore procedures.

[Requirements](docs/requirements.md) · [Roadmap and evidence](PLANS.md) · [Frontend design](docs/frontend-design.md)
