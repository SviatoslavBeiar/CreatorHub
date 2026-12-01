# Phase 02 authentication contract

All operations use the same-origin prefix `/api/v1/auth`. JSON requests use `Content-Type: application/json`. Every unsafe operation requires `X-XSRF-TOKEN` from `GET /csrf`, which returns `{ "token": "..." }` and sets the host-only HttpOnly `CH-API-XSRF` cookie scoped to `/api`. Browser authorization uses an in-memory bearer access token, while the host-only HttpOnly `CH-REFRESH` cookie is scoped to the auth prefix. Cookies are Secure in production and SameSite=Lax. The application rejects credentialed cross-origin use.

| Method and path | Request | Success |
| --- | --- | --- |
| `GET /csrf` | None | `200` with `token` |
| `POST /register` | `email`, `username`, `displayName`, `password`, `passwordConfirmation` | `202`, empty |
| `POST /resend-verification` | `email` | `202`, empty |
| `POST /verify-email` | `token` | `204` |
| `POST /login` | `email`, `password` | `200` with `accessToken`, `expiresIn` in seconds, and `user`. Sets refresh cookie. |
| `POST /refresh` | Refresh cookie | Same as login, with a replacement cookie |
| `POST /logout` | Refresh cookie when present | `204`, revokes current family and clears cookie |
| `POST /logout-all` | Bearer | `204`, revokes all families and clears cookie |
| `GET /me` | Bearer | `200` with user |
| `GET /sessions` | Bearer | `200` with array of active session metadata |
| `DELETE /sessions/{sessionId}` | Bearer | `204`; clears cookie when revoking the current session |
| `POST /forgot-password` | `email` | `202`, empty |
| `POST /reset-password` | `token`, `password`, `passwordConfirmation` | `204`, revokes account sessions |
| `POST /change-password` | Bearer, `currentPassword`, `password`, `passwordConfirmation` | `204`, revokes account sessions and clears cookie |

User fields are `id`, `email`, `username`, `displayName`, optional `avatarUrl`, `roles`, `accountStatus`, `emailVerified`, and `createdAt`. Session fields are `id`, `current`, `createdAt`, `expiresAt`, `lastActivityAt`, and optional `device`. Timestamps use ISO 8601. Emails use `#token=...` on `/verify-email` and `/reset-password`, ensuring browser navigation does not send the token to the web server.

Errors use RFC 9457 with a `code` extension. Sign-in failures use `invalid_credentials`, and an incorrect current password on the protected change endpoint uses `invalid_current_password`. Unauthorized bearer or refresh requests use `invalid_session`. Username conflicts use `username_unavailable`. Email links use `invalid_token` or `expired_token`. Validation uses `validation_failed` with field errors where available. Rate limits use `rate_limited` and `Retry-After`. A concurrent refresh against a recently consumed token returns `409` with `refresh_in_progress` and leaves the cookie unchanged. Later replay revokes the family. Security rejection uses `csrf_invalid` or `access_denied`.

Passwords are 12–128 Unicode characters, with matching confirmation. JWT default expiry is 15 minutes. Refresh families expire absolutely after 30 days. Verification and password-reset links expire after 24 hours and 30 minutes respectively. Pending accounts transition to active only after successful verification. All other non-active statuses remain blocked.
