# Phase 04 profile contract

## Routes and authorization

All API paths are under `/api/v1/users`. Authenticated requests carry the current bearer token. Writes also send the existing masked CSRF header and matching cookie, including multipart uploads.

| Method and path | Request | Response |
|---|---|---|
| GET /me | | PrivateProfile |
| PATCH /me/profile | ProfilePatch | PrivateProfile |
| GET /{username} or /by-username/{username} | Case-insensitive username | PublicProfile or 404 |
| GET /search | `q` 2–100 chars, `page` default 0, `size` default 20 and maximum 50 | `{items,page,size,total}` |
| POST /me/avatar or /me/cover | multipart part `file` | `{url}` |
| DELETE /me/avatar or /me/cover | | 204 |
| GET /media/{mediaId} | JWT when required | Image bytes or 404 |
| POST /me/deactivate | `{currentPassword,confirmed:true}` | 204 |

Public reads allow anonymous clients. Only effectively ACTIVE targets are eligible, including accounts whose temporary suspension expired. PUBLIC is available to anyone, REGISTERED_USERS requires an active authenticated viewer, and PRIVATE is concealed on public reads and search. Private settings use /me. Media follows the same effective status and visibility with an ownership exception for an active owner to view their private image. The asset must still be the current image on the owning profile. JSON and media responses use no-store. Images use same-origin URLs and the frontend uses a bearer-enabled blob fetch for restricted access. Revoke object URLs when unmounting or changing identity. Downloaded copies cannot be recalled.

## Data shapes

- PublicProfile fields are `username`, `displayName`, `bio`, `location`, `avatarUrl`, `coverUrl`, `socialLinks`. Optional text and URLs may be null. Media URLs use `/api/v1/users/media/{mediaId}`.
- PrivateProfile adds `id`, `email`, `visibility`, `createdAt` (account), and `updatedAt` (profile). The existing auth endpoint keeps its authentication DTO.
- ProfilePatch accepts only `username`, `displayName`, `bio`, `location`, `visibility`, and `socialLinks`. Omit a key to retain it. Null or blank clears bio or location. An empty array clears links. Reject null for required fields or arrays, unknown and duplicate keys, and incorrect types. Display names 1–100, bio at most 1000, and location at most 100. Use plain text.
- Social links use `{platform,url}`, in display order, maximum eight. Platforms WEBSITE, GITHUB, INSTAGRAM, YOUTUBE, TIKTOK, TWITCH, LINKEDIN, X and OTHER. URLs must be absolute HTTPS with host, no credentials and at most 2048 characters. Reject duplicate URLs and never fetch submitted URLs.
- Discovery items are `{username,displayName,bio,avatarUrl}`. The bio is shortened to 160 chars. Filter before pagination, use parameterized substring search, sort by normalized username then UUID, and keep queries bounded.
- Preserve existing usernames. Normalize new or changed names to lowercase ASCII 3–32 letters, digits or underscores and forbid admin, administrator, moderator, support, creatorhub, system, api, login, register, settings, dashboard, null, undefined, me, search, media, username-availability and by-username. The existing unique lowercase index remains authoritative. Old username URLs stop resolving after a rename. The /by-username form supports legacy reserved slugs. The UI reports collisions at save.
- Problem Details use existing codes where appropriate, including `validation_failed`, `username_unavailable`, `invalid_session`, `access_denied`, `profile_not_found`, `last_administrator`, and `invalid_current_password`.

## Persistence and ownership

- Migration 007 extends `user_profiles` with `location`, `visibility` (defaults to PRIVATE for new and existing accounts), `avatar_id` and `cover_id`. Backfill missing profiles from usernames. Keep the existing username storage in `users` as the sole source of truth for auth and profiles.
- `user_social_links(id,user_id,platform,url,sort_order,created_at,updated_at)` references the unique profile user ID and supports ordering, uniqueness and cascading on physical deletion. `media_assets(id,owner_id,storage_key,purpose,content_type,file_size,width,height,status,created_at)` records validated images. Composite profile FKs enforce ownership. Store binaries in a private S3-compatible bucket. Accept JPEG and PNG decoded with bounded dimensions and pixels, and re-encode JPEG with no input metadata. Defaults are 5 MiB for avatar and 10 MiB for cover.
- Object keys are random and generated server-side. Upload the new object before committing the replacement. Serialize profile media writes with the account row lock. Delete the new object on rollback and the old unreferenced object only after commit. Missing obsolete objects are harmless. Log cleanup failures for operational reconciliation.
- Deactivation requires explicit confirmation and current password. In the same transaction, take the administrator advisory lock before the user row lock, recheck current session and status, deny last-admin deactivation, change status, revoke sessions, and write an audit event. Preserve stored records. Self-service reactivation is outside this phase.
- Backend profile agent owns `user/` except `ProfileImages.java`, `ProfileMediaController.java`, `AccountAuthorityLock.java` and `UserAccounts.java`, plus profile integration tests. Media agent owns `media/`, those two profile media files, media tests, Liquibase, Compose, Maven dependencies, environment template and proxy upload configuration. Frontend agent owns frontend except proxy settings. Coordinator owns auth, shared/account locking integration, documentation, Playwright and final verification.
