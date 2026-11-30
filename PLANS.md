# CreatorHub implementation roadmap

## Phase 00. Project foundation (complete)

Set up the Java and React monorepo, Maven and npm builds, PostgreSQL and Liquibase, Docker Compose, CI, and a health check through the frontend origin.

## Phase 01. Account persistence and application foundations (complete)

- Define module ownership and verify backend boundaries with ArchUnit.
- Migrate the account, role, profile, and authentication-token tables on PostgreSQL. Seed the four global roles and validate mapped tables with Hibernate.
- Implement the users' persistence model, creation invariant, and case-insensitive lookup. Add UTC auditing and RFC 9457 infrastructure.
- Consolidate frontend routing, query configuration, HTTP errors, and reusable loading and error states. Keep the health page as the only API consumer.
- Document the full relational design. Track planned tables and constraints separately from the deployed schema.

## Phase 02. Authentication and JWT (next)

- Decide password encoding and upgrade policy, JWT key custody and rotation, browser token storage, CSRF protections, and the threat model. Keep access tokens short-lived and define refresh reuse detection with family revocation.
- Implement public registration with server-assigned `USER`, email verification, sign-in, refresh rotation, logout, and password reset. Protect credential flows with enumeration-resistant responses, rate limits, and auditable state changes.
- Define account status transitions and authorizations. Add tests for concurrent refresh, replay, invalidation, disabled accounts, and attempts to self-assign privileged roles before exposing routes.

## Phase 03. Creators, memberships, and content

Implement creator ownership and onboarding, tier and price management, membership entitlements, creator posts, gated media, and community interactions. Verify authorization for each audience and lifecycle state.

## Phase 04. Billing and payouts

Decide the Stripe Connect charge model and financial liability. Implement onboarding, hosted Checkout, recurring Billing, webhook ingestion, and reconciliation in test mode. Verify duplicates, ordering, renewals, failures, refunds, commissions, and payouts. [Payments design](docs/payments.md)

## Phase 05. Operations and engagement

Introduce notification delivery and preferences, creator analytics, reports, and administrative workflows. Add operational alerts, data retention, and backup and restore checks before launch.
