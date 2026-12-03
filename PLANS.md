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

## Phase 05. Creator Profiles (locally verified)

- Added transactional onboarding, an independent creator identity, categories, links, private avatar and cover storage, and a draft, preview, publication and withdrawal workflow. Onboarding grants `CREATOR` through the live authority model and keeps existing roles and sessions. Creator Studio, discovery and free following use persisted data. [Creator contract](docs/creator-contract.md)
- Changeset `008-creator-profiles` added five creator tables, 14 seeded categories, creator media purposes and a creator-onboarding audit action. Verified clean and Phase 04 upgrade migrations, Hibernate validation and private SeaweedFS access. Account restrictions immediately hide creator discovery, public pages and media, and block studio access.
- Java 25 Maven Wrapper `verify` passed 95 tests and packaged the JAR. The affected authentication, creator, user-profile and ArchUnit suites passed a 55-test rerun after linear input normalization and the media-write session check. Three additional creator input tests passed in a targeted run. Across these runs, 98 distinct backend tests passed, including 81 PostgreSQL tests, five of which also used SeaweedFS. No tests failed or skipped in these runs.
- Frontend type checking, ESLint, formatting, all 54 Vitest tests and production build passed. `npm --prefix e2e test` passed all six Chrome journeys with no skips on an isolated PostgreSQL, SeaweedFS and Mailpit stack. The creator journey covers studio editing, images, publication, discovery and following. Staff and profile regressions cover restricted creators and personal privacy. The final rerun waited for the guest session probe before browser reload after an intermittent CSRF response in the earlier run.
- Standalone Java on `8081` and Vite on `5173` passed the creator flow through the development proxy, including Mailpit and image upload. The temporary Java and Vite processes and isolated browser containers were stopped. Test volumes were retained.
- Validated Compose and upgraded `creatorhub-runtime` through `008-creator-profiles`. Existing account, profile, role, audit and media rows matched across the upgrade. Both persistent volumes and existing objects were preserved. Health, same-origin API, private bucket and creator smoke checks passed. The two runtime smoke accounts were deactivated and the test image was removed. The runtime remains running.
- The initial GitHub Actions Compose job omitted the storage credentials needed by SeaweedFS and the backend on a fresh checkout. The Compose smoke runner now generates disposable database, JWT and storage credentials in isolated paths and checks service readiness, the Nginx proxy and bucket privacy.
- Ran `bash scripts/verify-compose.sh` with isolated ports on Windows using Git Bash, Java 25 and Docker Desktop. Configuration validation, image builds, service readiness, direct and proxied health, Mailpit, anonymous bucket denial and disposable resource cleanup passed. The existing runtime remained healthy.
- The next step is review of `feature/phase-05-creator-profiles` against Phase 04 merge `5682cf3`. Membership tiers are reserved for Phase 06. Private storage still needs production reconciliation and backups. The frontend build reports a main chunk near 503 kB before compression.

## Phase 06. Membership Tiers (locally verified)

- Baseline `cd4f0ff` merges Phase 05 and its Compose CI fix. The main-branch CI run passed. Work continues on `feature/phase-06-membership-tiers`.
- Implemented creator-owned drafts, publication, withdrawal and archival. Workspace writes serialize against account restrictions and enforce a ten-tier limit and atomic ordering.
- Added `009-membership-tiers` for member catalog currency, tiers, immutable monthly and yearly price versions and ordered plain-text benefits. A real PostgreSQL migration run passed five tests including the populated Phase 05 upgrade. [Membership contract](docs/membership-contract.md)
- Added Studio editing, price history and private preview. Public offerings require both the creator and tier to be published and eligible. Type checking, ESLint, formatting, all 62 Vitest tests and production build passed. All seven Chrome Playwright journeys passed and the membership journey passed again after rebuilding the final lazy-route frontend.
- The fresh-credential Compose smoke script passed on isolated ports. Standalone Java on `8081` and Vite on `5173` passed authentication, creator onboarding, draft visibility, replacement pricing, public savings, withdrawal and archival through the development proxy. The temporary Java and Vite processes were stopped.
- The initial Maven suite exposed duplicate reorder input being classified as a conflict. The implementation now rejects duplicate IDs as invalid input. Java 25 Maven Wrapper `verify` passed all 118 tests with zero failures or skips and packaged the production JAR. The suite includes 101 PostgreSQL tests, 19 membership tests and five tests using SeaweedFS.
- Upgraded the existing `creatorhub-runtime` with `docker compose --env-file .local/runtime.env -p creatorhub-runtime up -d --build --wait`. Docker bridge attachment failed initially and recovered after recreating only the stopped application containers. Existing users, profiles, roles, audits, creator profiles and follow rows matched before and after the migration. Both volumes and all six existing objects were verified. The runtime membership smoke passed and its dedicated account was deactivated. The runtime remains running.
- Review the Phase 06 branch before integrating it. Private archived-tier lists and price history currently have no pagination. Vite still reports a main bundle above 500 kB. Phase 07 posts and content management remain planned.

## Phase 07. Posts and Creator Feed (locally verified)

- Baseline `6388af5` includes the Phase 06 merge and the Compose credential fix. Main CI passed.
- Implemented bounded rich text, stable creator-owned posts, optimistic draft and lifecycle writes, ordered tags and creator-owned tier selections. [Post contract](docs/post-contract.md)
- Added audience-aware detail, creator timeline and following feed. Locked responses omit the body completely and paid audiences deny viewers without entitlements.
- Implemented the Studio editor and private preview, public timeline and post detail, and Following Feed. Type checking, ESLint, formatting, all 68 Vitest tests and the production build passed. The first Chrome run passed six of eight journeys. After scoping Studio navigation, waiting for the saved edit route and using the audience control's accessible role, the targeted post rerun passed. The final `npm --prefix e2e test` run on an isolated Compose database passed all eight journeys with no failures or skips.
- Java 25 Maven Wrapper `verify` passed all 132 tests with zero failures or skips and packaged the JAR. That includes 115 PostgreSQL tests, 14 post integration tests and five tests using SeaweedFS. Clean installation, Hibernate validation and the populated Phase 06 migration passed.
- Fresh-credential Compose smoke and standalone Java/Vite verification passed. `creatorhub-runtime` upgraded through `010-posts` and remains healthy. Before any smoke fixtures were created, PostgreSQL records and both volume identities matched the baseline and all six existing media objects were readable. The live smoke confirmed onboarding, membership setup, drafts, publication, follower-only body access, feed, withdrawal and archive. Its dedicated accounts were deactivated.
- Review the Phase 07 branch before integration. Paid audience access awaits real entitlements. Advanced post media is planned for Phase 08. Vite retains its main-bundle size warning.

## Phase 08. Media Library and attachments (locally verified)

- Baseline `73777eb` includes the Phase 07 merge. Main CI passed.
- Reused private S3 storage. Additive changeset `011-advanced-media` extends the media schema with creator ownership, lifecycle and quota accounting, adds constrained post attachments, and retains profile images. [Media contract](docs/media-contract.md)
- Implemented versioned post attachments and same-origin, session-bound grants. Every new Range request rechecks current post and viewer authorization. Locked detail carries no media metadata.
- Implemented the Studio Media Library, picker and authorized previews and playback. Type checking, ESLint, formatting, all 74 Vitest tests and production build passed. Full Chrome regression passed all ten journeys after correcting the inline upload assertion. Both media journeys passed again on the final backend after the proxied health check. An earlier targeted attempt had timed out during session initialization immediately after rebuilding the backend.
- Java 25 Maven Wrapper `verify` passed 140 tests. The final focused run passed 43 tests and packaged the JAR after moving the upload concurrency guard ahead of multipart parsing. Across those runs, 146 distinct tests passed, including 128 PostgreSQL tests and 18 real object-storage tests. The focused suite covered grant expiry, concurrent quota and attachment/deletion, and storage and database recovery. No tests failed or skipped in those Maven runs.
- Fresh-credential Compose startup passed. Standalone Java and Vite passed upload, storage quota, private attachment, follower Range delivery, revocation and deletion. `creatorhub-runtime` upgraded through `011-advanced-media` and passed the same smoke through Nginx. Existing rows, both named volumes and all six profile media objects were preserved.
- The runtime remains running. The isolated browser stack was stopped with its volumes retained. Review the Phase 08 branch before integration. No malware scan or transcoding is configured. Playback depends on browser codec support and Vite retains its main-bundle size warning.

## Later. Billing and payouts

Decide the Stripe Connect charge model and financial liability. Implement onboarding, hosted Checkout, recurring Billing, webhook ingestion, and reconciliation in test mode. Verify duplicates, ordering, renewals, failures, refunds, commissions, and payouts. [Payments design](docs/payments.md)

## Later. Operations and engagement

Introduce notification delivery and preferences, creator analytics, reports, and administrative workflows. Add operational alerts, data retention, and backup and restore checks before launch.
