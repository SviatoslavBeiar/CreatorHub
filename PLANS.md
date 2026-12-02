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

## Phase 03. Authorization, RBAC, account administration and auditing (locally verified)

- Added the admin and moderation APIs, live role and account-status checks, protected workspace routes and navigation, and the staff UI. The [authorization contract](docs/authorization-contract.md) specifies staff target limits, role replacement, session ownership and RFC 9457 failures.
- Added one-shot offline administrator initialization, timed suspension, bans, eligible restoration, immediate session invalidation and transactional audit history. PostgreSQL serializes staff commands to preserve administrator access. The browser's CSRF requirement applies to bearer-authenticated writes as well as cookie-authenticated operations.
- Passed Maven verification and the Java 25 production JAR build. All 56 backend tests passed, including 42 PostgreSQL tests for auth regression, authorization, administrative races, bootstrap, Liquibase and schema validation.
- Passed frontend type checking, linting, formatting, all 37 Vitest tests and the production build. Passed all three Chrome Playwright journeys, including ordinary user denial, real administrator setup and management, revoked-session behavior, and the moderator boundary on an isolated database.
- Validated Compose and upgraded the existing runtime through `006-authorization`. The app database records and named volume were preserved, all services started, and same-origin health, CSRF and protected-route HTTP checks passed. The runtime has no administrator assignment from verification.
- Before a public deployment, define audit retention and database access controls. During staffed use, keep an approved operator recovery procedure. Phase 04 remains planned.

## Phase 04. User Profiles (locally verified)

- Implemented profile editing, public profiles, social links, visibility-aware discovery, and profile, privacy, and account settings. [Profile contract](docs/profile-contract.md)
- Added private S3-compatible avatar and cover storage, bounded JPEG and PNG decoding, MIME consistency checks, image re-encoding, and privacy-checked delivery. Password-confirmed deactivation revokes sessions and protects the last usable administrator.
- Maven verification and Java 25 packaging passed. All 81 backend tests passed, including 67 PostgreSQL tests. Three of the integration tests also used real SeaweedFS object storage. Frontend type checking, ESLint, formatting, all 49 Vitest tests, and the production build passed. No tests failed or skipped in the final suites.
- All five Chrome Playwright journeys passed on isolated services, including the Phase 02 and 03 regressions, profile editing and media, and last-administrator protection and deactivation. The isolated browser stacks were stopped with volumes retained.
- Standalone Java on port 8081 and Vite on port 5173 passed live Mailpit, JWT, profile writes, multipart upload, and privacy checks. Temporary application processes were stopped.
- Upgraded the existing runtime through `007-user-profiles`. The PostgreSQL volume and existing account, role, and audit records matched the pre-upgrade snapshot. The application and storage are healthy. Anonymous bucket listing returned 403, and profile and media smoke tests passed through Nginx. The smoke account was deactivated and its uploaded image removed.
- Production still needs retention and reconciliation procedures for audit history and any orphaned objects. Profile downloads already held by a viewer can persist after a visibility change. Phase 05 remains planned.

## Phase 05. Creator Profiles

Creator onboarding and creator-specific public profiles follow user profiles.

## Later. Billing and payouts

Decide the Stripe Connect charge model and financial liability. Implement onboarding, hosted Checkout, recurring Billing, webhook ingestion, and reconciliation in test mode. Verify duplicates, ordering, renewals, failures, refunds, commissions, and payouts. [Payments design](docs/payments.md)

## Later. Operations and engagement

Introduce notification delivery and preferences, creator analytics, reports, and administrative workflows. Add operational alerts, data retention, and backup and restore checks before launch.
