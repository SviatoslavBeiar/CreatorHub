# PostgreSQL schema

The implemented schema extends from accounts and profiles through creator publishing, membership offers, Stripe Sandbox billing, verified entitlements, protected media, engagement, notifications, analytics and platform moderation. Phase 16 added reporting and independent platform visibility in migration `020-moderation` and `021-platform-visibility`. The verified ledger contains 22 changesets. Historical planning sections are explicitly labeled and the deployed billing schema uses the Stripe-specific tables below.

## Conventions and migrations

- Application tables have a UUID primary key named `id`. Association tables also have unique constraints over the participating keys. The deployed PostgreSQL schema can generate UUIDs for SQL inserts, and JPA assigns UUIDs to entities it persists.
- Store timestamps as `timestamptz` and map them to Java `Instant`. Use UTC for auditing and the database session. Use `created_at` and `updated_at` on mutable records where lifecycle tracking is required. Append-only records keep their occurrence timestamp.
- Use named foreign keys. Planned foreign keys default to `ON DELETE RESTRICT` and `ON UPDATE NO ACTION`, with deletion exceptions listed in each section. Index referencing keys when a join, parent delete, or observed access path needs it. A leading column of a unique index can serve the same lookup.
- Use `varchar` with named checks for bounded states. Use nonnegative `bigint` minor units plus an uppercase three-letter ISO 4217 currency on monetary records. Signed adjustments document their sign convention. Application validation must verify supported currencies and provider limits.
- Each owner controls its tables through ordered Liquibase changesets. Keep applied changesets and their paths immutable. Use expand, backfill, and contract migrations when old and new processes will overlap. Test fresh installs and upgrades. Hibernate runs with `ddl-auto=validate` and Open Session in View is disabled.
- Compose mounts PostgreSQL 18 data under `/var/lib/postgresql`. For production, provision separate database roles for application traffic and migrations and verify backup recovery. [PostgreSQL constraints](https://www.postgresql.org/docs/18/ddl-constraints.html) · [PostgreSQL image](https://hub.docker.com/_/postgres)

## Accounts and authentication records (implemented)

```mermaid
erDiagram
    users ||--o| user_profiles : has
    users ||--o{ user_roles : receives
    roles ||--o{ user_roles : defines
    users ||--o{ auth_sessions : owns
    auth_sessions ||--o{ refresh_tokens : rotates
    users ||--o{ email_verification_tokens : verifies
    users ||--o{ password_reset_tokens : resets
```

| Table | Owner | Columns besides ID and key rules |
| --- | --- | --- |
| `users` | `user` | `email` (254), `username` (32), `password_hash` (255), `status`, `created_at`, `updated_at`. Unique expression indexes on `lower(email)` and `lower(username)` also support direct lookup. Usernames are ASCII letters, digits or underscores and contain 3–32 characters. `status` defaults to `PENDING_VERIFICATION` and accepts that state plus `ACTIVE`, `SUSPENDED`, `BANNED`, and `DEACTIVATED`. |
| `roles` | `user` | Unique `name`, limited to `USER`, `CREATOR`, `MODERATOR`, and `ADMIN`. The migration seeds one row per name. |
| `user_roles` | `user` | `user_id`, `role_id`, `assigned_at`. Unique pair `(user_id, role_id)` and index leading with `role_id`. |
| `user_profiles` | `user` | Unique `user_id`, `display_name` (100), optional `bio` (1000), `created_at`, `updated_at`. |
| `auth_sessions` | `auth` | `user_id`, `family_id`, absolute expiry, creation and last activity timestamps, optional revocation and coarse device label. `(user_id, family_id)` uniquely identifies a session's family. Indexes support active session listing and expiry cleanup. |
| `refresh_tokens` | `auth` | `user_id`, `family_id`, unique `token_hash`, `created_at`, `expires_at`, optional `revoked_at`, `consumed_at` and `replaced_by`. A partial unique index allows one unconsumed and unrevoked token per family. Composite foreign keys constrain rotation to the same user and family. |
| `email_verification_tokens` | `auth` | `user_id`, unique `token_hash`, `created_at`, `expires_at`, optional `used_at`. |
| `password_reset_tokens` | `auth` | `user_id`, unique `token_hash`, `created_at`, `expires_at`, optional `used_at`. |

The database checks the basic shape of identifiers and encoded password hashes, and it checks timestamp order. Token digests use 64 lowercase hexadecimal characters. Token indexes support user-wide invalidation, family revocation for refresh, and expiry maintenance. The ASCII username uses `C` collation. Email uses the built-in `pg_unicode_fast` collation and its Unicode lowercase mapping on UTF-8. Lookup and uniqueness use the same expression. Phase 02 must define any additional mailbox normalization and delivery policy. [PostgreSQL collation rules](https://www.postgresql.org/docs/18/collation.html) · [Expression indexes](https://www.postgresql.org/docs/18/indexes-expressional.html)

Deleting a user cascades to its profile, role assignments, and auth token rows. Deleting a role with assignments is restricted. User creation through the account factory requires the seeded `USER` role. That invariant lives in the account creation transaction, so the join table can also represent administrative assignments. Phase 02 must use the factory and keep privileged grant operations behind authorization. See [security.md](security.md).

Changeset `004-auth-sessions` preserves Phase 01 refresh rows as revoked history, then adds rotation constraints. `005-session-order` adjusts the active-session index for listing order. Cleanup removes expired families and their token history together, preserving replay evidence until the absolute session expiry. Token issuance, consumption, rotation, account verification and session revocation acquire the account row lock before rechecking mutable state.

## Authorization and administration (implemented)

`006-authorization` adds nullable `users.suspended_until` and accepts finite timestamps only on suspended rows. A null value preserves the existing behavior for Phase 02 suspended accounts. Effective status reads and administration queries use the same UTC expiration rule. Creation-time and status/time indexes support newest-first directory reads. Substring search supports the initial directory size without a new search extension.

```mermaid
erDiagram
    users ||--o{ account_restrictions : restricted_account
    users ||--o{ account_restrictions : created_by
    users o|--o{ account_restrictions : revoked_by
    users ||--o{ audit_logs : subject
    users o|--o{ audit_logs : actor
```

| Table | Owner | Columns and access rules |
| --- | --- | --- |
| `account_restrictions` | `admin` | `user_id`, `restriction_type`, `reason`, `created_by`, `created_at`, `expires_at`, `revoked_by`, `revoked_at`. A suspension has finite expiry after creation. A ban has no expiry. Revocation timestamp and actor must appear together. A partial unique index allows one unclosed restriction per account. History is indexed by account and creation order. |
| `audit_logs` | `admin` | `actor_user_id`, `action`, `target_type`, `target_id`, bounded JSONB `metadata`, `created_at`. The optional actor is reserved for the offline bootstrap, with a unique partial index enforcing one event. The current target type is USER. Indexes support newest-first reads and filtering by action, actor and target. |

Subject and actor FKs use RESTRICT to preserve security history. The restriction record, user status, session revocation and audit insert share a transaction. Expired suspensions remain in history and may be closed by a subsequent mutation. Removing security history or its users requires an explicit operational retention decision. Rollback of this migration would delete security history and is unsuitable for a deployed database with events.

## User profiles and media (implemented)

Changeset `007-user-profiles` backfills missing profiles from usernames and extends `user_profiles` with location, visibility, and optional avatar and cover IDs. Existing and new profiles start as PRIVATE. The unique normalized username still belongs to `users`. Existing credentials, restrictions, roles, and session records are retained.

| Table | Ownership and constraints |
| --- | --- |
| `user_social_links` | An ordered HTTPS link list for each profile. Profile key, position, and URL constraints prevent orphans, invalid order positions, and duplicate links. |
| `media_assets` | Owner UUID, generated object key, purpose, output content type, size, width, height, readiness and timestamp. Composite profile FKs ensure that a profile references its own media. Image bytes live in object storage. |

```mermaid
erDiagram
    users ||--o| user_profiles : owns
    user_profiles ||--o{ user_social_links : lists
    users ||--o{ media_assets : owns
    user_profiles o|--o| media_assets : avatar
    user_profiles o|--o| media_assets : cover
```

Discovery applies visibility and effective status before paging and uses normalized username then UUID for stable sorting. Current media references are checked before serving an image. The S3 object write and PostgreSQL transaction use compensation on rollback and cleanup after commit. [Profile contract](profile-contract.md)

## Creator profiles and discovery (implemented)

```mermaid
erDiagram
    users ||--o| creator_profiles : owns
    creator_profiles ||--o{ creator_category_assignments : classified_as
    creator_categories ||--o{ creator_category_assignments : classifies
    creator_profiles ||--o{ creator_follows : followed_by
    users ||--o{ creator_follows : follows
    creator_profiles ||--o{ creator_social_links : lists
    creator_profiles o|--o| media_assets : avatar
    creator_profiles o|--o| media_assets : cover
```

| Table | Ownership and constraints |
| --- | --- |
| `creator_profiles` | Account FK and unique owner, case-insensitive unique slug, independent display text, publication and onboarding timestamps, and owner-checked avatar and cover references. |
| `creator_categories` | Unique slug and seeded reference data with stable display order and an active flag. |
| `creator_category_assignments` | Unique creator and category pairs, with a reverse index for discovery filtering. |
| `creator_social_links` | Profile-owned HTTPS links with position and URL uniqueness. |
| `creator_follows` | Unique follower and creator pair, with indexes for lists and follower counts. |

Changeset `008-creator-profiles` seeds fourteen taxonomy entries and extends the existing media purposes and audit action constraint. User records, personal images, creator media objects and historical audit entries remain independent. Discovery filters publication and effective account status before applying paging. Changeset `012-stripe-connect` later adds the creator's scoped Stripe account mapping.

## Membership tiers (implemented) and historical subscription design

The catalog tables in this section are implemented. The generic `subscriptions` and `subscription_history` names and relationships shown here describe the original future design. The implemented lifecycle uses `stripe_subscriptions`, `stripe_invoices`, `stripe_recurring_payments`, `stripe_paid_periods` and `stripe_subscription_operations` under billing. See [subscription lifecycle](adr/0015-stripe-subscription-lifecycle.md).

```mermaid
erDiagram
    creator_profiles ||--o| creator_membership_settings : configures
    creator_profiles ||--o{ membership_tiers : offers
    membership_tiers ||--o{ tier_prices : prices
    creator_membership_settings ||--o{ tier_prices : governs
    membership_tiers ||--o{ tier_benefits : describes
    users ||--o{ subscriptions : subscribes
    creator_profiles ||--o{ subscriptions : serves
    membership_tiers ||--o{ subscriptions : grants
    tier_prices ||--o{ subscriptions : prices
    subscriptions ||--o{ subscription_history : records
    tier_prices o|--o{ subscription_history : previous_price
    tier_prices o|--o{ subscription_history : resulting_price
```

| Table | Owner | Target columns and access paths |
| --- | --- | --- |
| `creator_membership_settings` | `membership` | One currency row per creator, inserted with the first price. Composite key enforces a single supported currency across the creator's prices. |
| `membership_tiers` | `membership` | Creator FK, name, description, status, sort order and lifecycle timestamps. A partial unique index protects active names per creator. Owner and published-only order indexes support the workspace and storefront. |
| `tier_prices` | `membership` | Composite FKs tie every record to its tier and creator currency. Positive BIGINT minor units, monthly or yearly cadence and unique scoped version. A partial unique index allows one current offer per tier and interval. A trigger protects monetary terms and retired versions from update or deletion. |
| `tier_benefits` | `membership` | Plain-text description and unique zero-based order per tier, restricted to positions 0–9. A deletable draft cascades only its benefits. |
| `subscriptions` | `subscription` | `subscriber_user_id`, `creator_id`, `tier_id`, `tier_price_id`, `status`, `started_at`, optional `current_period_start`, `current_period_end`, `cancel_at`, `ended_at`, audit timestamps. Partial unique `(subscriber_user_id, creator_id)` for `PENDING`, `TRIALING`, `ACTIVE`, `PAST_DUE` and `PAUSED`. Terminal `CANCELED` and `EXPIRED` rows remain as history. Index lists by creator/status and user/status. |
| `subscription_history` | `subscription` | `subscription_id`, optional previous and resulting price IDs, previous status (nullable for creation), resulting status, `reason_code`, `occurred_at`, `source_kind`, and optional `source_key`. Ordered by `(subscription_id, occurred_at, id)`. A unique `(subscription_id, source_kind, source_key)` for identified events prevents applying the same source twice. |

Changeset `009-membership-tiers` creates the four implemented tables without seeding offerings. A deferred constraint checks that every published tier affected by the transaction still has a current offer. The account lock serializes tier creation, price replacement, ordering and creator restrictions. Archive preserves the tier and retires its offers.

The planned subscription holds `creator_id` and `tier_id` alongside its price so PostgreSQL can enforce one open membership per creator. A composite FK `(tier_id, creator_id)` points to `membership_tiers`, and `(tier_price_id, tier_id)` points to `tier_prices`. Supporting composite unique keys on those parents prevent a price or tier from being associated with the wrong creator. This controlled duplication enables the partial uniqueness rule without a cross-table trigger. [PostgreSQL partial indexes](https://www.postgresql.org/docs/18/indexes-partial.html)

Entitlements depend on validated state, tier, and access interval. A checkout return or global role does not grant access. Creators may subscribe to other creators; the application rejects self-subscription using the creator's owner account. Write a history entry in the same transaction as each transition. Use restrictive foreign keys for tier prices, subscriptions and their history. Archive retired tiers and prices. Tier benefits may cascade with a deleted unpublished tier.

## Posts and creator media (implemented)

```mermaid
erDiagram
    creator_profiles ||--o{ posts : publishes
    creator_profiles o|--o{ media_assets : owns_library_assets
    posts ||--o{ post_tiers : restricts_to
    membership_tiers ||--o{ post_tiers : qualifies_for
    posts ||--o{ post_media : attaches
    media_assets ||--o| post_media : may_attach
    posts ||--o{ post_tags : labeled_as
```

| Table | Owner | Target columns and access paths |
| --- | --- | --- |
| `posts` | `post` | Stable UUID, creator, per-creator slug, title, explicit teaser, JSONB content, status, audience, timestamps and edit version. An owner chronology index and partial publication index support the workspace and timeline. |
| `post_tiers` | `post` | Unique post and tier pair. Composite foreign keys enforce that both belong to the stored creator. A linked tier cannot be deleted. Archive preserves associations. |
| `media_assets` | `media` and `medialibrary` | Existing profile columns and library-specific creator UUID, category, display name, lifecycle, timestamps and thumbnail key and size. Composite ownership FK ties each library row to its creator and account. Partial indexes cover list, quota and cleanup queries. Bytes remain in private object storage. |
| `post_media` | `post` | Attachment UUID, post, media, creator, ordered position, caption and alt text. A post cascades its links on eligible draft deletion. An attached asset uses a restrictive FK. Composite FKs enforce same-creator links. Asset UUID is unique across attachments. |
| `post_tags` | `post` | Normalized plain-text tag with a unique position per post. The reverse index supports timeline tag filtering. No global tag lookup is needed. |

Changeset `010-posts` creates the three original post tables without fixtures. Changeset `011-advanced-media` extends `media_assets` and creates `post_media`. State guards require READY storage when attaching and preserve referenced media. Ordered attachment changes increment the existing post version. Never-published draft deletion cascades links without deleting the library assets. [Post contract](post-contract.md) · [Media contract](media-contract.md)

## Stripe Connect accounts and inbox (implemented)

Changeset `012-stripe-connect` creates two billing-owned tables without altering existing profile, catalog, post or media tables. It adds no fixtures.

```mermaid
erDiagram
    creator_profiles ||--o{ creator_stripe_accounts : owns
    creator_stripe_accounts {
        uuid id PK
        uuid creator_id FK
        string environment
        string platform_account_id
        string stripe_account_id
        string country
        string status
        bigint version
    }
    stripe_webhook_events {
        uuid id PK
        string environment
        string platform_account_id
        string stripe_event_id
        string stripe_account_id
        string status
        int attempts
    }
```

- `creator_stripe_accounts` retains a single mapping per creator, environment and platform, including reserved and disconnected rows. The creator foreign key restricts deletion. Unique indexes enforce ownership and provider-ID identity within the platform and Sandbox scope. The row UUID is the stable creation operation identifier. Country and provider ID checks constrain identity. Capability flags, requirement counts and synchronization timestamps capture only the information needed for readiness. Versioned writes prevent older synchronization attempts from replacing newer outcomes.
- `stripe_webhook_events` has a unique provider-event key in the same scope. The inbox records the event identity and type, account, attempts, timestamps and a normalized failure code. The identity index supports idempotent delivery and the locked processing lookup. The event has no account foreign key because signed events for unknown accounts can be recorded as ignored. No raw event or onboarding data is stored. [Recovery](payments.md)

## Initial Checkout records (Phase 10)

Phase 11 extends `stripe_subscriptions` with authoritative billing periods, cancellation, and synchronization information. Verified terminal reconciliation can close the checkout's purchase exclusivity without modifying historical prices or payments. `stripe_subscription_operations` reserves one pending mutation per subscription and uses expiring claims.

`stripe_invoices` belongs to the provider subscription and is unique per Sandbox platform and provider invoice ID. `stripe_recurring_payments` records individual provider payments for an invoice with unique payment identities. `stripe_paid_periods` associates one verified service interval with its original invoice and subscription. Coverage uses the union of those intervals, excluding gaps. Migration 015 backfills only the known initial invoice facts and retains the original payment row.

Migration `016-stripe-entitlement-evidence` adds invoice financial validity, its last authoritative verification instant and whether the invoice belongs to a Stripe Test Clock. Existing invoices keep their payment and period rows. Their adjustment state starts unknown until reconciliation. The subscription and paid-period lookup reuses the checkout reservation and interval indexes. Scoped transfer and pending adjustment indexes support targeted rechecks. Entitlement is derived at read time and has no separate mutable access grant. [Entitlement ADR](adr/0016-paid-content-entitlements.md)

Changesets `013-stripe-checkout` and `014-stripe-initial-payment` add the platform catalog, customer mapping, purchase reservation, signed platform inbox and initial payment records. Applied Connect changesets remain intact.

| Table | Boundary |
| --- | --- |
| `stripe_products` | One durable product operation per local tier and Sandbox platform. |
| `stripe_prices` | One operation per immutable local price version, constrained to its product mapping, platform and tier. |
| `stripe_customers` | One platform customer operation per local user. |
| `checkout_sessions` | Expected price, currency, amount, fee and destination snapshot. The partial unique index reserves at most one nonterminal or payment-confirmed purchase per subscriber, creator and platform. |
| `stripe_subscriptions` | Provider subscription identity and initial payment state tied to one checkout. |
| `stripe_initial_payments` | Verified initial invoice, invoice payment, PaymentIntent and charge, with independent unique provider identities. Optional fee and transfer identifiers capture observed provider data. |
| `stripe_platform_webhook_events` | Durable, scoped platform inbox storing normalized event metadata and processing state. |

## Implemented subscription lifecycle and paid coverage

```mermaid
erDiagram
    users ||--o{ checkout_sessions : starts
    creator_profiles ||--o{ checkout_sessions : receives
    tier_prices ||--o{ checkout_sessions : selects
    checkout_sessions ||--o| stripe_subscriptions : completes
    stripe_subscriptions ||--o| stripe_initial_payments : confirms
    stripe_subscriptions ||--o{ stripe_invoices : bills
    stripe_invoices ||--o{ stripe_recurring_payments : collects
    stripe_invoices ||--o| stripe_paid_periods : verifies
    stripe_subscriptions ||--o{ stripe_paid_periods : covers
    stripe_subscriptions ||--o{ stripe_subscription_operations : manages
```

Changeset `015-stripe-subscription-lifecycle` introduces invoices, recurring payment evidence, paid coverage intervals and lifecycle operations. Coverage is associated with its verified invoice and subscription. Provider identities use scoped uniqueness, monetary values use minor units and currency, and relationships preserve historical records. The entitlement query reads the current coverage evidence and subsequent financial/lifecycle safeguards rather than inferring access from Checkout completion. [Lifecycle](adr/0015-stripe-subscription-lifecycle.md) · [Entitlements](adr/0016-paid-content-entitlements.md)

## Future billing and settlements

This historical design describes possible generic settlement and adjustment tables. The current implemented lifecycle, payment records and paid-period reconciliation are documented in the [subscription lifecycle ADR](adr/0015-stripe-subscription-lifecycle.md). Full refund, dispute, transfer reversal and payout reconciliation remain future work.

```mermaid
erDiagram
    users ||--o{ stripe_customers : pays_as
    creator_stripe_accounts ||--o{ payouts : settles
    creator_stripe_accounts ||--o{ transfers : receives
    stripe_customers ||--o{ checkout_sessions : starts
    tier_prices ||--o{ checkout_sessions : selects
    subscriptions o|--o{ checkout_sessions : completes
    subscriptions ||--o{ invoices : bills
    stripe_customers ||--o{ invoices : billed_to
    invoices ||--o{ payments : collects
    payments ||--o{ refunds : reverses
    payments ||--o{ platform_fees : produces
    refunds o|--o{ platform_fees : adjusts
    payments ||--o{ transfers : allocates
    transfers o|--o{ transfers : reverses
    payments ||--o{ payment_disputes : contested_by
```

Use the resolved Stripe account context ID and `livemode` across provider records. External IDs have unique `(provider_account_id, livemode, external_id)` indexes per object type when present. Select where Stripe Customer, Price, and subscription IDs reside when the charge model is decided. The subscription reference and provider price mapping must be uniquely resolvable in that scope before enabling checkout. A transfer credits a connected account. A payout can settle many balance movements, so it remains separate from individual transfers.

| Table | Owner | Target columns and access paths |
| --- | --- | --- |
| `stripe_customers` | `billing` | `user_id`, Stripe customer ID, account and mode, audit timestamps. Unique `(user_id, provider_account_id, livemode)` for one reusable customer in each context. |
| `checkout_sessions` | `billing` | `stripe_customer_id`, `tier_price_id`, optional `subscription_id`, optional Stripe session ID, account and mode, unique internal `idempotency_key`, status, `expires_at`, audit timestamps. Index open attempts for a customer and price. |
| `invoices` | `billing` | `subscription_id`, `stripe_customer_id`, Stripe invoice ID, account and mode, status, `total_minor`, `currency`, billing period, `issued_at`, optional `paid_at`. Index `(subscription_id, issued_at, id)`. |
| `payments` | `billing` | `invoice_id`, Stripe payment intent ID, optional charge ID scoped uniquely, account and mode, status, `amount_minor`, `currency`, `occurred_at`. Index by invoice and time. |
| `refunds` | `billing` | `payment_id`, Stripe refund ID, account and mode, status, `amount_minor`, `currency`, `reason_code`, `occurred_at`. Index `(payment_id, occurred_at, id)`. |
| `platform_fees` | `billing` | `payment_id`, optional `refund_id`, account and mode, optional external fee entry ID, `kind`, signed `amount_minor`, `currency`, optional `rate_bps` snapshot, `occurred_at`. Unique accounting source per payment and adjustment. Fee collections are positive. Reversals are negative. |
| `transfers` | `billing` | `payment_id`, `creator_stripe_account_id`, optional `reverses_transfer_id`, external transfer or reversal ID, account and mode, status, signed `amount_minor`, `currency`, `occurred_at`. Index by payment and connected account/time. A reversal references the original transfer. |
| `payouts` | `billing` | `creator_stripe_account_id`, Stripe payout ID, account and mode, status, `amount_minor`, `currency`, `created_at`, optional `arrival_at`. Index by connected account and time for reconciliation. |
| `payment_disputes` | `billing` | `payment_id`, Stripe dispute ID, account and mode, status, `amount_minor`, `currency`, `reason_code`, opened time, optional evidence due and closed times. Index by payment and open evidence deadline. |

Use restrictive financial foreign keys and validate context and currency consistency across linked records. Tie refund and fee adjustments to the same payment. Within a locked transaction, prevent cumulative successful refunds or reversals from exceeding their source amount. Append corrections as adjustments and retain provider references for reconciliation. Deduplicate both webhook delivery and the business effect because distinct events can describe the same operation. Delay physical deletion of referenced accounts until the financial retention policy permits it. Use atomic transitions with row-level locks for financial effects. Add optimistic version fields only when an editing workflow needs stale-write detection. [Payments design](payments.md)

## Community engagement (implemented in 017)

```mermaid
erDiagram
    posts ||--o{ comments : receives
    users ||--o{ comments : writes
    comments o|--o{ comments : parent_of
    posts ||--o{ post_likes : receives
    users ||--o{ post_likes : likes
    comments ||--o{ comment_likes : receives
    users ||--o{ comment_likes : likes
    posts ||--o{ post_bookmarks : saved_as
    users ||--o{ post_bookmarks : saves
```

| Table | Access and integrity |
| --- | --- |
| `comments` | Post and author foreign keys. A composite foreign key requires a parent that is a root of the same post. A partial unique index on the post permits one pinned visible root. Thread queries use `(post_id, parent_id, created_at, id)`. Author deletion keeps the thread row and clears the text. |
| `post_likes` | Composite primary key `(post_id, user_id)` and a reverse user index. |
| `comment_likes` | Composite primary key `(comment_id, user_id)` and a reverse user index. |
| `post_bookmarks` | Composite primary key `(user_id, post_id)` and `(user_id, saved_at DESC, post_id DESC)` for page retrieval. An additional index supports post deletion. |

Engagement owns these tables. Post withdrawal and account restrictions leave the relationships in place and current policy governs visibility. Genuine hard deletion of a parent post cascades its engagement, comments restrict hard deletion of their author, and likes and bookmarks cascade with the referenced records. Counts come from indexed relationships and include only visible discussion.

## Notifications (implemented in 018)

```mermaid
erDiagram
    users ||--o{ notifications : receives
    users ||--o{ notification_preferences : sets
    users ||--o{ notification_deliveries : receives
    outbox_events ||--o{ notifications : produces
    outbox_events ||--o{ notification_deliveries : queues
```

| Table | Access and integrity |
| --- | --- |
| `outbox_events` | UUID event, versioned kind, source identifiers, logical unique `(kind, dedup_key)`, processing state, attempts, next attempt, lease and publication cursor. Partial indexes serve pending and expired claims. Source identifiers are durable historical references. |
| `notifications` | Unique recipient and event. Recipient timeline, category and partial unread indexes support bounded pagination and read-state changes. |
| `notification_preferences` | Composite key `(recipient_id, kind, channel)` stores only explicit overrides. |
| `notification_deliveries` | Unique recipient, event and channel. Pending and expired-lease indexes support bounded SMTP processing. |

Recipient-owned entries cascade on hard account deletion. Events with deliveries or inbox entries cannot be hard-deleted. Bounded timeline retention leaves compact outbox and delivery identities available for deduplication. [Notification ADR](adr/0018-notifications-outbox.md)

## Creator analytics

Analytics derives period reports from authoritative billing and engagement tables and current membership counts from the billing entitlement predicate. Receipt identity and currency are preserved. Migration `019-creator-analytics` adds a paid Checkout index keyed by creator and platform for report scoping. It also adds a timestamp default for new post likes while preserving legacy rows as undated. The date filter excludes undated likes and the report discloses their surviving count separately. Reporting creates no analytics ledger or historical backfill. [Analytics ADR](adr/0019-creator-analytics.md)

## Reports and platform moderation

```mermaid
erDiagram
    users ||--o{ content_reports : submits
    users ||--o{ moderation_cases : owns_target
    moderation_cases ||--o{ content_reports : groups
    moderation_cases ||--o{ moderation_actions : records
    users ||--o{ moderation_actions : performs
```

| Table | Owner | Target columns and access paths |
| --- | --- | --- |
| `moderation_cases` | `moderation` | Stable type and resource ID, owner, assignee, state, timestamps and resolution. A partial unique index admits one unresolved case per target. Another bounds the current restriction to one case per target. |
| `content_reports` | `moderation` | One submission per reporter and case. Case/category and reporter-history indexes support bounded review and private history. |
| `moderation_actions` | `moderation` | Case, actor, action, assignment history, reason and timestamp. Terminal action kinds are unique per case. |

Migration `020-moderation` adds these tables and the corresponding audit event types. Case target identifiers are historical references, so a deleted or unavailable resource does not remove its case. Owner, reporter and actor references are constrained account IDs. Migration `021-platform-visibility` adds a nullable `platform_hidden_at` on creator profiles, posts and comments. The flags leave existing account and publication state intact. [Moderation decisions](adr/0020-platform-moderation.md)
