# Phase 05 creator contract

## Model and lifecycle

A creator is a separate profile with its own UUID, public slug, content, media and social links. The owner is the existing user account. Personal profile settings and media remain independent. Eligible accounts are effectively ACTIVE, including expired temporary restrictions. Restricted, pending and deactivated accounts cannot manage creator pages. Existing staff authorities remain separate.

Onboarding runs in a single transaction, taking the existing account-authority advisory lock and then the account row lock. Recheck account and session, create the DRAFT profile and categories, add CREATOR while preserving all current roles, and record CREATOR_ONBOARDED with the owner as actor and subject. Confirm the rules version `creator-guidelines-v1` and persist its acceptance timestamp. These project guidelines are not legal terms. Repeated onboarding returns 409. This narrow grant keeps the session and immediately takes effect through live authorization. The frontend refreshes current identity through `/auth/me`. Administrative role changes retain their existing policy.

An eligible owner with CREATOR may edit and preview their page. DRAFT and UNPUBLISHED pages are owner-only. Publish requires a valid name, slug, at least one active category, nonempty tagline and about text. Media is optional. PUBLISHED pages cannot be edited into an incomplete state. Unpublish retains content, media and follows. Publish again sets a new publication timestamp. A slug can change before first publication. It remains immutable thereafter, including after unpublishing. An account restriction hides a published page, discovery result and media until eligibility is restored, without altering publication status.

## HTTP contract

Routes below are under `/api/v1/creators` unless noted. Authenticated requests use bearer tokens. Unsafe methods require the existing same-origin CSRF header and cookie, including multipart uploads.

| Method and path | Request | Response |
|---|---|---|
| GET / | `q` 2–100 chars when supplied, `category` slug, `page` default 0, `size` default 20 and maximum 50, `sort` recent/name/followers | Page of CreatorSummary |
| GET /categories | | Category array |
| GET /{slug} | Case-insensitive slug | PublicCreator or concealed 404 |
| GET /media/{mediaId} | Bearer for owner preview | Current authorized JPEG or concealed 404 |
| GET /me/onboarding-status | Active authenticated user | `{state:'ELIGIBLE'|'COMPLETED',rulesVersion}` |
| POST /onboarding | `{slug,displayName,tagline,about?,categorySlugs,acceptRules:true,rulesVersion}` | 201 OwnerCreator |
| GET /me | CREATOR owner | OwnerCreator |
| PATCH /me | CreatorPatch, CREATOR owner | OwnerCreator |
| GET /me/overview | CREATOR owner | `{publicationStatus,publishedAt,followerCount,missingFields}` |
| POST /me/publish or /me/unpublish | CREATOR owner | OwnerCreator |
| POST /me/avatar or /me/cover | CREATOR owner, multipart part `file` | `{url}` |
| DELETE /me/avatar or /me/cover | CREATOR owner | 204 |
| PUT or DELETE /{slug}/follow | Active authenticated user | 204 |
| GET /api/v1/users/me/following | Active authenticated user, same page and size bounds | Page of CreatorSummary |

- Category fields are `id,slug,name,description`. Return active categories in seeded display order.
- CreatorSummary fields are `id,slug,displayName,tagline,avatarUrl,coverUrl,categories,followerCount,publishedAt`. PublicCreator adds `about,socialLinks,following` where `following` is false for guests. OwnerCreator adds `about,socialLinks,publicationStatus,missingFields,createdAt,updatedAt` to CreatorSummary and omits the viewer-specific follow flag. Unset media and unpublished timestamps may be null. `missingFields` is an array containing field names among `tagline,about,categorySlugs` that prevent publication.
- PATCH accepts `slug,displayName,tagline,about,categorySlugs,socialLinks`. An omitted key retains its value. Null or blank clears tagline or about in drafts and unpublished profiles. Empty array clears links. Reject unknown or duplicate keys and wrong types. Display name 1–80 chars, tagline at most 160 chars and about at most 3000 chars. Type is plain text. One to three distinct active category slugs.
- Normalize slugs to lowercase ASCII 3–50 chars using letters, digits and interior single hyphens. Reserve admin, moderation, support, creatorhub, system, api, dashboard, settings, studio, discover, search, me, media, onboarding, categories and slug-availability. The wizard reports conflicts from onboarding; no standalone availability probe.
- Independent social links use the same Phase 04 `{platform,url}` shape, HTTPS with host and no credentials, at most eight unique URLs and up to 2048 characters. Preserve order and never fetch submitted URLs.
- Page fields are `items,page,size,total`. Filter eligibility before paging. Sort by selected column followed by slug and UUID as needed. Count only effectively active followers for every view. Following is a free relationship. PUT and DELETE are idempotent for eligible relations. Self-follow is rejected. Hidden targets receive no new followers, but a known slug can still be unfollowed. The current user's following list omits unavailable pages without deleting the relationship.
- Use RFC 9457 with stable codes including `validation_failed`, `creator_not_found`, `creator_exists`, `creator_slug_unavailable`, `creator_slug_locked`, `creator_not_ready`, `creator_self_follow`, plus existing session, CSRF and media errors.
- Creator JSON requests are capped at 128 KiB. Oversized requests return 413 with `creator_input_too_large`. Duplicate publication or withdrawal returns the current page. Attempting to withdraw a page that has never been published returns 409.

## Persistence, media and work ownership

- Add `008-creator-profiles` with `creator_profiles`, `creator_categories`, `creator_category_assignments`, `creator_social_links` and `creator_follows`. These use columns named in the Phase 05 brief, with `avatar_media_id` and `cover_media_id` for current images. Creator IDs are UUIDs. Unique `user_id`, lowercase slug uniqueness, strict publication constraints, composite media ownership references, category/follow keys and supporting indexes. Seed the 14 requested categories. Extend the existing audit constraint for CREATOR_ONBOARDED. Preserve applied changesets and runtime data.
- Extend the existing image purposes with CREATOR_AVATAR and CREATOR_COVER. Reuse bounded decode, private object store, metadata, rollback compensation and after-commit cleanup. Lock the owner account during writes. Media queries require the current creator image reference and purpose match, active owner and PUBLISHED for public delivery; active authenticated owner may preview. Creator media path is `/api/v1/creators/media/{mediaId}`.
- Creator backend agent owns `creator/` except `CreatorMedia.java` and `CreatorMediaController.java`, and owns new creator backend tests except media tests. Database and media agent owns those two files, `media/`, migrations and media tests. Frontend agent owns frontend source and its unit tests. Coordinator owns shared integration and HTTP policy, documentation, Playwright and final verification.
