# Authentication and authorization security

## Accounts and authority

Registration assigns only `USER` and creates a pending account and profile. Verification atomically consumes a single-use token and activates only pending accounts. Login uses Spring Security's AuthenticationManager and returns the same credential error for missing accounts, incorrect passwords, and inactive status. Registration and recovery accept eligible email requests generically. Username conflicts return `409 username_unavailable` because usernames are public identifiers.

The resource server derives authorities from the current database roles. ADMIN inherits MODERATOR, MODERATOR inherits USER, and CREATOR inherits USER. ADMIN has no implied creator authority. Ownership, monetization, and subscription entitlements remain separate. Session routes resolve the account from the JWT and constrain each query or mutation to its user ID.

| Operation | Visitor | Active USER or CREATOR | Active MODERATOR | Active ADMIN |
|---|---|---|---|---|
| Public auth and health | Allowed | Allowed | Allowed | Allowed |
| Current account, password and sessions | 401 | Own only | Own only | Own only |
| Moderation accounts and suspension | 401 | 403 | Ordinary accounts | Ordinary accounts |
| Admin overview, user reads and roles read | 401 | 403 | 403 | Allowed |
| Admin role replacement, suspension, ban and restore | 401 | 403 | 403 | Eligible targets other than self |
| Administrative audit | 401 | 403 | 403 | Read only |
| Bootstrap | No HTTP access | No HTTP access | No HTTP access | Explicit offline operator command, once |

Pending verification, suspended, banned and deactivated accounts receive 401 for protected requests. Missing or invalid CSRF and rejected origins can fail earlier with 403. Moderation conceals targets with any assignment beyond USER. Session IDs outside an account's ownership are concealed with 404.

Administrative writes recheck the actor's current roles, status and session while holding the actor row lock. Allowed role replacement preserves USER and the existing CREATOR assignment. Real role changes and restrictions revoke all live target sessions. The advisory lock serializes administrator changes and prevents competing commands from removing the last usable administrator. [Transition and API contract](authorization-contract.md)

## Credentials and tokens

- New passwords use Argon2id with at least 19 MiB memory, two iterations and parallelism one. The validation policy accepts 12–128 Unicode characters and password-manager passphrases. Recognized legacy BCrypt encodings can be checked with the original 72-byte limit. Use password change or reset to replace a legacy hash.
- Access tokens use RS256 and the configured issuer and audience. Validation checks the key ID, signature, subject and session UUIDs, issued-at time, and expiration. Default lifetime is 15 minutes. A valid signature still requires an active account and live session at the time of authorization. Revoking a family, changing or resetting a password, or changing the account status takes effect on subsequent requests. Removing a role removes that authority on subsequent requests even if the old JWT still lists it. Requests already authorized may be in flight.
- Login and refresh issue a 256-bit opaque refresh token. PostgreSQL stores its SHA-256 digest and records the replacement in the same transaction. The 30-day family deadline is absolute. An old token presented during the three-second default overlap returns a conflict with no cookie update. Subsequent replay within a still-live family revokes the family. The transaction commits before the controller emits the authentication error. Replay history persists through the family deadline.
- Email verification and reset links carry random tokens in the fragment. The client clears the fragment before showing a deliberate confirmation or submission action. The database retains only digests. Issuing another link replaces unused links for the same purpose. Password changes also invalidate outstanding reset tokens and all sessions. Links are valid for 24 hours (verification) and 30 minutes (reset) by default. SMTP runs after commit. Bounded delivery failures leave the resend and recovery routes available.

## Browser boundary

`CH-REFRESH` is scoped to `/api/v1/auth` and `CH-API-XSRF` to `/api`. Both cookies are HttpOnly, host-only and SameSite=Lax. HTTPS production requires Secure cookies. Explicit dev and test profiles support local HTTP. The frontend obtains a masked token from `GET /api/v1/auth/csrf` and sends it in `X-XSRF-TOKEN` on unsafe requests, including bearer-authenticated administration and moderation writes. If supplied, Origin must equal the configured frontend origin. The application does not grant CORS or use forwarded headers to define trust.

Nginx and Vite use the same-origin `/api` proxy. Nginx serves a restrictive CSP, denies framing, and disables referrers and MIME sniffing. The SPA keeps the access token in memory, coordinates cookie writes with Web Locks when available, and uses single-flight refresh within a tab. An eligible bearer operation gets at most one retry after a 401. A CSRF failure can reinitialize the CSRF cookie and retry the original write once. Browser storage holds only the theme preference. Cross-tab notices carry event names and no credentials. Sign-out clears account-specific query data.

The SPA rechecks workspace authority when entering a staff route, on focus, and every 30 seconds while visible. A role change, invalidated session, or workspace 403 clears protected query data. Already rendered content can remain visible until the client encounters one of these signals. The server rejects requests made after the relevant change commits.

## Operations and threat model

Creator onboarding adds CREATOR only in the same transaction that creates its draft. Private studio operations require both live creator authority and ownership. Published page and media reads also check effective owner status. Account restrictions temporarily hide public creator content while retaining the page and follow records. Personal profile privacy is independent. [Creator contract](creator-contract.md)

Membership uses the same creator boundary and checks the live session while holding the owner lock for writes. CSRF applies to catalog changes. Public responses contain current offers only and filter unavailable creator pages before returning tiers. Benefits are rendered as text and confer no permissions. PostgreSQL protects currency consistency and immutable price history. [Membership contract](membership-contract.md)

Posts use the same live creator ownership and CSRF controls. The server validates a bounded structured document, disallows arbitrary nodes and attributes, and accepts only credential-free absolute HTTPS links. The browser renders text nodes and supported formatting elements. Feed entries and locked details disclose only deliberately authored teasers and public metadata. Following grants access only to followers-only posts, and creator or staff roles grant no cross-creator paid access. [Post contract](post-contract.md)

The Library accepts allowlisted file formats over size-bounded multipart requests and reserves storage quota before writing objects. Post delivery inherits the audience decision. A short-lived HttpOnly grant is bound to the exact content path and viewer session. Streaming applies current authorization to each request, including byte ranges. Locked posts never disclose attachment metadata. Documents download with nosniff. File validation cannot establish that a document or media stream is malware-free. [Media contract](media-contract.md)

Profile reads and discovery include the same effective account status and visibility policy. Media is checked on every read and served through CreatorHub with no-store. Owners can load their current private images in authenticated settings. The gateway keeps its private S3 credentials on the server. An image or profile downloaded by a viewer can remain on that viewer's device after a visibility change.

Profile edits use an allowlist of fields. Social links accept absolute HTTPS URLs with no credentials, and CreatorHub does not fetch them. Uploaded JPEG and PNG images are validated and decoded within byte and pixel bounds, then re-encoded without input metadata. The browser retains object previews only for the lifetime of the relevant UI.

Deactivation requires deliberate confirmation and current password. The administrator advisory lock serializes this operation with role management and restriction commands. Last-administrator protection remains in force. Deactivation revokes sessions and password-reset links, conceals the account and its media, and records an audit event. Account data remains stored. Self-service reactivation is outside this phase. [Profile contract](profile-contract.md)

- Persistent development keys are generated locally. Production requires secure key files and an HTTPS frontend origin. The key ID is derived from the public key. Rotate by introducing support for a separate verification key set before a rolling rotation. With the current single-key configuration, a coordinated key replacement invalidates existing access JWTs immediately. Live refresh sessions can acquire tokens signed by the new key.
- Rate limits are configurable fixed-minute buckets by operation, connection peer, and hashed normalized identity, with a bounded in-memory map. If behind Nginx the peer bucket can be shared by all clients. Use trusted ingress rate limits before running multiple instances or accepting public traffic. Arbitrary client forwarding headers do not determine the bucket. An exceeded limit returns `429` with `Retry-After`.
- Treat XSS, compromised endpoints, exposed SMTP mailboxes, and signing-key disclosure as trust failures. Same-origin scripts can make authorized requests in a compromised browser even when cookies are HttpOnly. Keep the frontend free of untrusted scripts, enforce TLS, restrict ingress and database access, and use SMTP TLS in production. Mailpit is local-only. Configure secret files and the SMTP sender independently per environment.
- Security events log the action and outcome without account identifiers, raw credentials, cookies, tokens, or signing keys. No durable mail queue is configured. A process restart can lose pending email, so users can request a new link. A retry of a refresh whose replacement cookie was lost can require a fresh sign-in.
- Administrative audit events commit in the same transaction as the state changes. They store actor and target IDs, bounded reason and state metadata, and the number of sessions revoked. Do not enter credentials, tokens or unnecessary personal data in reasons. The API exposes read access only to ADMIN. PostgreSQL administrators can still edit rows, so this is application-level append-only history. Protect production backups, grant the application only SELECT and INSERT on audit logs, and agree on retention and approved erasure procedures before public deployment. The local deployment retains all administrative events.
- First administrator setup requires deployment access and a nominated active account UUID. Protect the setup environment alongside existing database access. Restore operator access after exceptional loss through an audited, separately approved database recovery procedure. No self-service recovery bypass exists.
- Suspension expires at the stored instant. The workflow never issues sessions automatically on expiry or restore. Previously revoked credentials remain unusable. Password verification and recovery never override a restriction.

## Stripe Connect boundary

- The integration defaults to disabled. Enabled instances require a Sandbox key and an expected platform account and country. The provider client verifies platform identity before account operations. Country selection is constrained to the configured same-country Sandbox policy. Retrieve and rotate API keys and signing secrets in local configuration or a secret manager.
- Only a current eligible creator can manage their mapping. Mutations retain CSRF protection. Hosted redirects use configured callbacks and verified Stripe hosts. Temporary Account Links and Express login links are sent with `Cache-Control: no-store`; the application does not persist them. KYC and bank details stay at Stripe. Locally stored requirement data consists of normalized counts and capability flags.
- Only `POST /api/v1/webhooks/stripe/connect` is exempt from CSRF and browser authentication. It verifies the original UTF-8 bytes with the Stripe SDK and a destination-specific signature secret, accepts a five-minute timestamp window and caps the body at 64 KiB. It rejects live events and verifies Connect account context for supported snapshot types. It never logs the webhook body, signatures or SDK error bodies. Configure this route at a trusted HTTPS ingress and apply connection and request-rate limits appropriate to Stripe delivery.
- Provider failures and stale synchronization suppress readiness. Revoked or unavailable mappings remain retained but unusable. Automatic retry of an unresolved account creation stops before the provider's idempotency retention window can expire. A compromised platform API key or webhook signing secret breaks the corresponding trust boundary. Rotate them separately and follow Stripe's delivery and credential history during incident review. [Connect design and runbook](payments.md)

[API contract](openapi.yaml) · [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html) · [Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)
