# ADR 0008. Private profile media and discovery

Status: accepted.

Use the existing profile table and account UUID. Username changes affect the profile URL, while the authentication subject and ownership remain linked to the account UUID. New and backfilled profiles default to PRIVATE. Public details, search, and profile image reads share the effective status and visibility policy.

Store image bytes in a private S3-compatible bucket with metadata in PostgreSQL. Re-encode supported images and proxy them through the application with no-store. This adds an application hop per image but applies privacy changes to the next request without waiting for a signed URL to expire. Retain the previous image until the replacement commits, then remove its detached object. Failed compensation can leave an orphan for operational reconciliation.

Protect administrator availability with the existing PostgreSQL advisory lock when a user deactivates. Revoke sessions and record the status transition in the audit log within the same transaction. [Profile contract](../profile-contract.md)
