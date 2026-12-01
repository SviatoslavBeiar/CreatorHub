# ADR 0006. Authentication and browser sessions

**Status** Accepted

CreatorHub signs short-lived access JWTs with an RSA key pair and checks each authorized request against current account roles and the session. PostgreSQL owns refresh family state, including the absolute deadline and replacement history. A state check incurs database reads but avoids stale privilege or session decisions and separate revocation infrastructure.

A single account lock serializes lifecycle operations, and a database uniqueness constraint allows one live refresh credential per family. A short overlap returns a conflict to concurrent refresh clients without rotating or exposing the replacement. Reuse after the overlap revokes the family in a committed transaction. The cost of losing the replacement response can be a fresh sign-in.

The SPA uses a same-origin proxy, a scoped HttpOnly refresh cookie and a separate CSRF cookie with a masked header. Access tokens exist in memory only. Origin validation is anchored to configuration, and production enforces secure cookies and HTTPS. Mail links use fragments and require explicit POST actions to consume tokens.

Argon2id encodes newly set passwords. Mail delivery starts after commit with a bounded executor. Resend and recovery handle transient delivery loss. [Security policy](../security.md) · [API contract](../openapi.yaml)
