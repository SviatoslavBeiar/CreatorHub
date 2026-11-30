# Security

Phase 01 enables anonymous `GET /api/health`. Spring Security denies all other requests. The server creates no session and loads no default user, and the database seeds role definitions without creating any accounts. The frontend calls the API through the same origin.

## Role and account model

| Global role | Intended authority |
| --- | --- |
| `USER` | Manage one's account and participate in eligible content and memberships. Assigned by account creation. |
| `CREATOR` | Manage an owned creator profile, tiers and content when ownership permits. Creator monetization has its own lifecycle. |
| `MODERATOR` | Review reports and perform explicitly granted moderation actions. |
| `ADMIN` | Perform explicitly granted administrative operations with audit records. |

Accounts can hold multiple explicit roles. There is no role hierarchy. A creator uses the same user account to subscribe to other creators. Membership and subscriber access come from subscription entitlements. Public registration must grant only `USER`, and elevated grants need authorization and auditing.

Accounts start at `PENDING_VERIFICATION`. Phase 02 will define how accounts transition to `ACTIVE`, `SUSPENDED`, `BANNED`, and `DEACTIVATED` and which transitions invalidate existing sessions. Put authorization on backend use cases and resource access. Evaluate ownership, account state, and subscription entitlements alongside global roles.

## Credentials and tokens

- Account persistence accepts an encoded password hash. Phase 02 must hash passwords server-side using the selected password encoder and implement parameter upgrades. Format checks protect against accidental misuse and cannot validate how a value was generated.
- Authentication-token tables store SHA-256 digests of high-entropy secrets as lowercase hex. Scope token lookup to its purpose. Generate secrets with a cryptographically secure random source and deliver them only through the intended channel. Never log raw credentials, digests, tokens, authorization headers, or sensitive identifiers.
- Single-use token workflows will consume tokens atomically before expiry. Invalidate outstanding verification or reset tokens in the same transaction when changing the email or credentials they are intended to verify.
- Rotate refresh tokens transactionally and revoke their family on detected reuse. Keep prior revoked digests long enough to identify a replay while a successor remains usable. Decide family lifetime and retention before enabling refresh.

## HTTP and deployment

- MVC error responses use RFC 9457. Validation errors expose only a field name and a controlled message. Unexpected server errors use a generic detail and an incident reference. Security filter rejections retain HTTP 403. [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)
- Configure trusted TLS ingress, restrict database and backend networks, and pass credentials from a secret manager or the deployment environment. Use a restricted database runtime role in production and rotate credentials independently of deployments.
- Before introducing authenticated writes, define browser credential storage and CSRF controls. If cookies carry credentials, enforce Secure, HttpOnly, appropriate SameSite settings, and CSRF protection. Add rate limits on credential and token flows, and record privileged changes in an audit log.
- Keep future Stripe endpoint signing secrets scoped to their endpoints and environments. Verify event signatures before processing. [Payment design](payments.md)
