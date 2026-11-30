# Security

Spring Security permits anonymous `GET /api/health` and denies all other requests by default. The API creates no login session and has no default user or login flow. The response contains only the status. Vite and Nginx send same-origin `/api` requests to the backend.

## Global roles

| Role | Planned scope |
| --- | --- |
| `USER` | Manage one's account and participate in eligible memberships and content. |
| `CREATOR` | Manage a creator profile and its tiers and content when ownership permits. |
| `MODERATOR` | Review reports and perform explicitly granted moderation actions. |
| `ADMIN` | Perform explicitly granted administrative operations with audit records. |

## Controls for later phases

- Enforce authorization in the backend at the application use case and resource levels. Combine global roles with ownership, audience, or current entitlement as applicable. Treat browser routes as navigation.
- Decide on the authentication and session model before introducing write endpoints. If browser sessions use cookies, use Secure, HttpOnly, and appropriate SameSite settings and enforce CSRF protections for state-changing requests.
- Terminate HTTPS at trusted ingress and keep the database and backend on private networks in deployment. Feed credentials from the deployment environment and rotate them independently of builds.
- Apply request limits to authentication, writes, uploads and provider endpoints when those surfaces are introduced. Avoid logging tokens, passwords, raw payment data or sensitive user identifiers. Audit changes to roles, enforcement actions and financial operations.
- Keep Stripe endpoint secrets scoped to their endpoints and environments. See [payments.md](payments.md) for signature verification and replay handling.
