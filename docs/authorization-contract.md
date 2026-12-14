# Phase 03 authorization contract

Phase 16 report, case and platform visibility permissions extend this contract. [Administration and moderation](administration-moderation.md)

## Permission matrix

| Operation | Visitor | Active USER or CREATOR | Active MODERATOR | Active ADMIN |
|---|---|---|---|---|
| Public auth and health | Allowed | Allowed | Allowed | Allowed |
| Current account, password and sessions | 401 | Own only | Own only | Own only |
| Moderation users, details and suspension | 401 | 403 | Ordinary accounts only | Ordinary accounts only in this workspace |
| Admin overview, user list and detail | 401 | 403 | 403 | Any account |
| Admin assigned roles read and replacement | 401 | 403 | 403 | Read any, replace eligible accounts other than self |
| Admin suspend, ban and restore | 401 | 403 | 403 | Eligible accounts other than self |
| Administrative audit log | 401 | 403 | 403 | Read only |
| First administrator bootstrap | No HTTP access | No HTTP access | No HTTP access | Explicit offline operator command, once |

Pending verification, suspended, banned and deactivated accounts cannot authenticate or access protected operations. Public auth operations still apply the Phase 02 status and generic response rules. An expired temporary suspension permits a fresh sign-in. Owning a session grants access only to that session, regardless of elevated authorities. Roles are directly assigned. Effective authorities follow ADMIN → MODERATOR → USER and CREATOR → USER. ADMIN does not inherit CREATOR.

## Writes and concurrency

- Role replacement supplies a unique set and includes USER. Only ADMIN and MODERATOR can change through this API. Preserve the target's existing CREATOR assignment. Changes require an active target other than the actor. No-op replacement produces no audit event or session revocation.
- Suspend an effectively active account, with a reason of 10–500 characters and an absolute UTC expiration in the future. The maximum is 7 days for moderator workspace operations and 90 days for admin operations. Moderator access covers accounts with exactly the USER assignment. An ineligible privileged target is concealed with 404 in the moderator workspace.
- Admins can ban active or currently suspended accounts with a reason. A ban replaces an existing suspension and has no expiration. Admins can restore a current Phase 03 restriction with a reason. A restore cannot activate an unverified or deactivated account. Legacy restricted accounts without a Phase 03 record remain blocked.
- Suspension expires at the stored instant. The effective account status becomes ACTIVE without a job, and older sessions remain revoked. A later write may close the historical record. The detail response retains historical entries and distinguishes ACTIVE, EXPIRED and REVOKED.
- Preserve at least one usable ADMIN after initialization. All admin and moderator mutations and bootstrap take the same PostgreSQL transaction advisory lock, lock the actor and target using the account row, recheck current authority and session, and commit restrictions, role changes, revocations and audit rows together. Phase 02 auth operations retain their account-row lock and never take the admin lock.
- Voluntary account deactivation takes that same administrator lock before the account row lock and requires current password and an active session. It preserves the last usable administrator and adds `USER_DEACTIVATED` to the audit stream. [Profile contract](profile-contract.md)
- Creator onboarding takes the same locks and records `CREATOR_ONBOARDED` while granting CREATOR and creating the corresponding profile. Live authority checks apply the grant immediately to the existing session. [Creator contract](creator-contract.md)
- Membership workspace writes require a live CREATOR session and lock the owner account row before checking eligibility and mutating the catalog. Out-of-scope tier identifiers return 404. Staff authority alone grants no workspace access. Public catalog reads require a published and eligible creator at the same database snapshot as the tier and offer read. [Membership contract](membership-contract.md)
- Post workspace operations require an eligible CREATOR and ownership. Mutations of existing posts also require the last observed version. Public routes conceal unpublished posts and unavailable creators. An eligible follower may read followers-only bodies. Paid audiences require verified current coverage for the creator and, for selected-tier posts, an exact qualifying tier. [Post contract](post-contract.md)
- Library metadata and upload operations require an eligible CREATOR and ownership. Attachments are also scoped to their parent post and asset owner. Each native playback or download request checks the live grant and the same post audience decision as post detail. [Media contract](media-contract.md)
- Bootstrap uses an explicit non-web operator invocation with profile `admin-bootstrap` and `creatorhub.bootstrap.user-id`. It targets an active account with USER and fails if an administrator is already assigned or an earlier bootstrap audit record exists.

## HTTP

All paths start at `/api/v1`. Every operation below uses a bearer access token. POST and PUT additionally require the CSRF token from `GET /auth/csrf` as `X-XSRF-TOKEN` and the matching HttpOnly `CH-API-XSRF` cookie scoped to `/api`. The refresh cookie remains scoped to `/api/v1/auth`.

| Method and path | Request | Successful response |
|---|---|---|
| GET /admin/overview | | Overview |
| GET /admin/users | User filters | Page of UserSummary |
| GET /admin/users/{userId} | | UserDetail |
| GET /admin/users/{userId}/roles | | Roles |
| PUT /admin/users/{userId}/roles | Roles | UserDetail |
| POST /admin/users/{userId}/suspend | Reason and expiresAt | UserDetail |
| POST /admin/users/{userId}/ban | Reason | UserDetail |
| POST /admin/users/{userId}/restore | Reason | UserDetail |
| GET /admin/audit-logs | Audit filters | Page of AuditEvent |
| GET /moderation/users | User filters, excluding role | Page of UserSummary |
| GET /moderation/users/{userId} | | UserDetail |
| POST /moderation/users/{userId}/suspend | Reason and expiresAt | UserDetail |

- Page fields are `items`, `page`, `size`, `total`. Zero-based `page` defaults to 0 and `size` to 20 with a configurable maximum default of 100. Sort by creation time descending and UUID descending for stable ties.
- User filters are `query` (case-insensitive substring on username or display name, max 100 characters), `status` and, for admins, `role`.
- UserSummary fields are `id`, `username`, `displayName`, `status`, `roles`, `emailVerified` and `createdAt`. UserDetail adds `restrictions`, each with `id`, `type` (SUSPENSION or BAN), `reason`, `createdBy`, `createdAt`, `expiresAt`, `revokedBy`, `revokedAt` and `state`. Fields whose values are absent may be null or omitted.
- Roles has a single `roles` array of directly assigned role names.
- Overview fields are `total`, `active`, `pendingVerification`, `restricted` and `recentActivity` (up to five AuditEvent records).
- Audit filters are `action`, `actorId`, `targetId`, `from` (inclusive) and `to` (exclusive). AuditEvent fields are `id`, `actorId` (null/omitted for an operator), `action`, `targetId`, `createdAt` and `metadata` (an object). Restriction changes include reason, old and new states, restriction ID and expiry when relevant. Role changes include old and new sets. Events are ADMIN_BOOTSTRAPPED, USER_ROLES_UPDATED, USER_SUSPENDED, USER_BANNED, USER_RESTORED and ACCOUNT_RESTRICTION_REVOKED when a live restriction is superseded or restored. Successful role and restriction changes include revoked sessions in their own event, avoiding a duplicate activity row.
- Return RFC 9457 responses for malformed requests (400), invalid authentication (401), insufficient authority or missing CSRF (403), unavailable targets (404), and business conflicts (409). Public administrative DTOs never include an email address, hashes or credentials.

| HTTP status | Problem codes |
|---|---|
| 400 | `invalid_request`, `validation_failed`, `invalid_pagination`, `invalid_date_range`, `suspension_expiry_invalid` |
| 401 | `invalid_session` |
| 403 | `access_denied`, `csrf_invalid` |
| 404 | `user_not_found` |
| 409 | `role_transition_invalid`, `self_administration_forbidden`, `last_administrator`, `account_status_conflict` |

## Data and work ownership

- Users owns the account row and `suspended_until`. A status read calculates expiration using a shared Clock. Existing suspended rows with a null timestamp remain blocked.
- Administration owns append-only `audit_logs` and `account_restrictions` and exposes the narrow moderation use cases. Moderation owns its own HTTP entry points and uses the administration facade. Both tables reference retained user accounts. One unclosed restriction per user, a unique bootstrap audit event, and indexes for page and filter queries reinforce the transaction rules.
- Database agent owns new Liquibase files and the changelog master. Backend agent owns Java sources and tests under the admin and moderation packages. Frontend agent owns frontend source and its unit tests, excluding Playwright. The coordinating agent owns remaining integration points, browser journeys and documentation.

## Creator monetization

The `/api/v1/creators/me/monetization` API requires a live session with a directly assigned `CREATOR` role and eligible creator profile. Every action resolves ownership server-side. Mutations also require the browser CSRF token. Staff authority alone confers no monetization access. An account restriction takes precedence over any Stripe capabilities. The exact Connect webhook POST authenticates through a verified Stripe signature and can update existing mappings only. [Payments and Connect](payments.md) · [OpenAPI](openapi.yaml)

## Purchases and payment history

Membership, invoice and payment reads resolve the authenticated user and local resource ownership. Staff and creator roles confer no subscriber billing access. Cancel, resume, refresh and Billing Portal requests require a valid session and CSRF. A restricted subscriber can request identity-verified billing assistance. Paid authorization combines verified billing evidence with current account, creator, post and session policy checks. [Entitlement ADR](adr/0016-paid-content-entitlements.md)

An active authenticated subscriber can purchase another eligible creator’s current published offer. CreatorHub resolves destination and amounts independently of the browser. The subscriber’s user UUID scopes checkout and payment history reads and checkout mutations. Browser POSTs require CSRF. Platform webhook verification is limited to the exact billing webhook route and uses its own destination secret. Paid access requires the confirmed payment to be reconciled into a currently qualifying service period.

## Engagement

Anonymous readers may see visible discussion on published public posts. Other discussion and new likes require current full access, including the matching creator and original tier for selected-tier posts. Authors can edit their own visible comments while eligible and remove their own historical comments after access ends. Eligible post owners can hide, restore and pin within their own published posts. A creator cannot edit another author's text or restore an author deletion. Only the authenticated owner can read or remove their bookmarks. Saving a discoverable teaser grants no content access. [Engagement ADR](adr/0017-community-engagement.md)

## Notifications

Inbox and preference operations are scoped to the current session's user. Read-state mutations require CSRF and return 404 for another user's notification. The timeline re-evaluates relevant post and comment access and withholds obsolete targets. Publication delivery uses the exact current entitlement or following policy. Billing notices stay private to the account that owns the activity. [Notification ADR](adr/0018-notifications-outbox.md)

## Creator analytics

Overview and CSV export derive creator identity from the authenticated, eligible Creator Studio owner. Staff roles confer no access to another creator's analytics. Date, timezone, currency and report parameters affect filtering only. [Analytics ADR](adr/0019-creator-analytics.md)
