# CreatorHub implementation roadmap

## Phase 00. Project foundation (complete)

Set up the Java and React monorepo, Maven and npm builds, PostgreSQL and Liquibase, Docker Compose, CI, and a health check through the frontend origin.

## Phase 01. Account persistence and application foundations (complete)

- Define module ownership and verify backend boundaries with ArchUnit.
- Migrate the account, role, profile, and authentication-token tables on PostgreSQL. Seed the four global roles and validate mapped tables with Hibernate.
- Implement the users' persistence model, creation invariant, and case-insensitive lookup. Add UTC auditing and RFC 9457 infrastructure.
- Consolidate frontend routing, query configuration, HTTP errors, and reusable loading and error states. Keep the health page as the only API consumer.
- Document the full relational design. Track planned tables and constraints separately from the deployed schema.

## Phase 02. Authentication and JWT (locally verified)

- Implemented pending registration, verification and resend with Mailpit, Argon2id password hashing, and password recovery and change.
- Implemented RS256 access tokens, live account and role checks, refresh rotation and replay revocation, session management, and scoped HttpOnly cookies with same-origin CSRF protection.
- Added the React authentication flows, dashboard, security and session pages, responsive layout, and persistent theme preference. Access tokens stay in memory.
- Verified Java 25 packaging and all 42 backend tests, including 28 PostgreSQL tests. Verified a fresh Compose installation and upgraded the existing runtime database through changesets `004` and `005`.
- Verified frontend type checking, linting, formatting, all 25 Vitest tests, and production build. Passed two Chrome Playwright journeys using real Mailpit messages and an isolated Compose database. Also verified the standalone Maven and Vite launch paths.
- Production deployment still requires production key custody, HTTPS ingress, and SMTP configuration. [API contract](docs/authentication-contract.md) · [Security decisions](docs/security.md)

## Phase 03. Authorization, RBAC, and creator workflows (pending)

Define authorization and RBAC policies before exposing privileged operations. Then implement creator ownership and onboarding, tier and price management, membership entitlements, creator posts, gated media, and community interactions. Verify authorization for each audience and lifecycle state.

## Phase 04. Billing and payouts

Decide the Stripe Connect charge model and financial liability. Implement onboarding, hosted Checkout, recurring Billing, webhook ingestion, and reconciliation in test mode. Verify duplicates, ordering, renewals, failures, refunds, commissions, and payouts. [Payments design](docs/payments.md)

## Phase 05. Operations and engagement

Introduce notification delivery and preferences, creator analytics, reports, and administrative workflows. Add operational alerts, data retention, and backup and restore checks before launch.
