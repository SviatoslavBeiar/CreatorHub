# Authentication security

## Accounts and authority

Registration assigns only `USER` and creates a pending account and profile. Verification atomically consumes a single-use token and activates only pending accounts. Login uses Spring Security's AuthenticationManager and returns the same credential error for missing accounts, incorrect passwords, and inactive status. Registration and recovery accept eligible email requests generically. Username conflicts return `409 username_unavailable` because usernames are public identifiers.

The resource server derives authorities from the current database roles. ADMIN inherits MODERATOR, MODERATOR inherits USER, and CREATOR inherits USER. ADMIN has no implied creator authority. Ownership, monetization, and subscription entitlements remain separate. Session routes resolve the account from the JWT and constrain each query or mutation to its user ID.

## Credentials and tokens

- New passwords use Argon2id with at least 19 MiB memory, two iterations and parallelism one. The validation policy accepts 12–128 Unicode characters and password-manager passphrases. Recognized legacy BCrypt encodings can be checked with the original 72-byte limit. Use password change or reset to replace a legacy hash.
- Access tokens use RS256 and the configured issuer and audience. Validation checks the key ID, signature, subject and session UUIDs, issued-at time, and expiration. Default lifetime is 15 minutes. A valid signature still requires an active account and live session at the time of authorization. Revoking a family, changing or resetting a password, or changing the account status takes effect on subsequent requests. Removing a role removes that authority on subsequent requests even if the old JWT still lists it. Requests already authorized may be in flight.
- Login and refresh issue a 256-bit opaque refresh token. PostgreSQL stores its SHA-256 digest and records the replacement in the same transaction. The 30-day family deadline is absolute. An old token presented during the three-second default overlap returns a conflict with no cookie update. Subsequent replay within a still-live family revokes the family. The transaction commits before the controller emits the authentication error. Replay history persists through the family deadline.
- Email verification and reset links carry random tokens in the fragment. The client clears the fragment before showing a deliberate confirmation or submission action. The database retains only digests. Issuing another link replaces unused links for the same purpose. Password changes also invalidate outstanding reset tokens and all sessions. Links are valid for 24 hours (verification) and 30 minutes (reset) by default. SMTP runs after commit. Bounded delivery failures leave the resend and recovery routes available.

## Browser boundary

`CH-REFRESH` and the CSRF cookie are HttpOnly, host-only, SameSite=Lax, and scoped to `/api/v1/auth`. HTTPS production requires Secure cookies. Explicit dev and test profiles support local HTTP. The frontend obtains a masked CSRF token from `GET /csrf` and sends it in `X-XSRF-TOKEN` on unsafe requests, including login, refresh and logout. If supplied, Origin must equal the configured frontend origin. The application does not grant CORS or use forwarded headers to define trust.

Nginx and Vite use the same-origin `/api` proxy. Nginx serves a restrictive CSP, denies framing, and disables referrers and MIME sniffing. The SPA keeps the access token in memory, coordinates cookie writes with Web Locks when available, and uses single-flight refresh within a tab. An eligible bearer operation gets at most one retry after a 401. A CSRF failure can reinitialize the CSRF cookie and retry the original write once. Browser storage holds only the theme preference. Cross-tab notices carry event names and no credentials. Sign-out clears account-specific query data.

## Operations and threat model

- Persistent development keys are generated locally. Production requires secure key files and an HTTPS frontend origin. The key ID is derived from the public key. Rotate by introducing support for a separate verification key set before a rolling rotation. With the current single-key configuration, a coordinated key replacement invalidates existing access JWTs immediately. Live refresh sessions can acquire tokens signed by the new key.
- Rate limits are configurable fixed-minute buckets by operation, connection peer, and hashed normalized identity, with a bounded in-memory map. If behind Nginx the peer bucket can be shared by all clients. Use trusted ingress rate limits before running multiple instances or accepting public traffic. Arbitrary client forwarding headers do not determine the bucket. An exceeded limit returns `429` with `Retry-After`.
- Treat XSS, compromised endpoints, exposed SMTP mailboxes, and signing-key disclosure as trust failures. Same-origin scripts can make authorized requests in a compromised browser even when cookies are HttpOnly. Keep the frontend free of untrusted scripts, enforce TLS, restrict ingress and database access, and use SMTP TLS in production. Mailpit is local-only. Configure secret files and the SMTP sender independently per environment.
- Security events log the action and outcome without account identifiers, raw credentials, cookies, tokens, or signing keys. No durable mail queue is configured. A process restart can lose pending email, so users can request a new link. A retry of a refresh whose replacement cookie was lost can require a fresh sign-in.

[API contract](openapi.yaml) · [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html) · [Spring Security CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)
