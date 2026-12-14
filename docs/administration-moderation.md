# Administration and moderation

Signed-in users can report a readable user profile, published creator storefront, fully accessible published post, or visible comment or reply. Reports use a structured category and an optional plain-text explanation of up to 1,000 characters. User reports accept the public username and resolve the stable account ID internally. Locked teasers do not grant eligibility to report the protected post or its discussion. Target lookups use the public profile and creator predicates and the current post audience decision. Staff receive a target reference and report text. Case review does not grant access to private bodies, attachments or media.

Each user can submit one report per unresolved case for a target. Reports about the same target join an open case. Private report history shows only that user's report, its status and a generic outcome. A report never changes visibility by itself. Staff must give a reason of 10–500 characters when resolving, dismissing or restoring content.

| Operation | Active member or creator | Moderator | Administrator |
| --- | --- | --- | --- |
| Submit and view reports | Own reports | Own reports | Own reports |
| Review and claim cases | | Permitted targets, claim for self | Permitted targets, assign staff |
| Resolve or dismiss cases | | Permitted targets | Permitted targets |
| Hide or restore posts and comments | | Permitted targets | Permitted targets |
| Restrict or restore storefront visibility | | | Permitted targets |
| Operational and financial overview | | | Read only |

Moderator case access excludes staff targets and direct account reports about creators. Staff cannot review cases about their own resources. Existing account restrictions, staff self-administration rules and last-administrator protections remain in the account administration workflow. Staff actions serialize on the case row and require current authorization. Assignment starts review. Resolution and dismissal close the case. Restoration records a follow-up action for a restriction made by the case.

Platform visibility is independent of creator publication and comment moderation. Restoring a platform restriction clears only its flag. Drafts, unpublished posts, creator-hidden comments and audiences keep their existing rules. The same visibility decisions protect public discovery, following feeds, saved posts, discussions, notification links and post attachment delivery. Owner Studio editing retains its usual ownership requirements.

The transactional outbox sends generic private report outcomes to reporters and content visibility updates to the affected owner. Reporter notifications link to private report history. Owner updates carry no reporter identity, staff notes or content. Audit events record the actor, case and relevant state changes without duplicating report text or private evidence.

The admin overview uses effective account status, currently public creators and posts, qualifying paid memberships and current open and in-review case counts. Recently resolved cases count resolutions over the preceding 30 days. Financial reports group verified ordinary collections by payment date and currency. They exclude Test Clock evidence. Gross less recorded platform fees describes collections after those fees. Unavailable fee or membership evidence is shown explicitly. These read-only reports use persisted records and preserve existing billing, subscription and entitlement behavior.

## Verification

Maven passed all 230 distinct backend checks across the full run and a targeted rerun. The first run identified two stale migration expectations and a user-profile privacy regression. The four affected classes passed all 45 targeted checks after the fixes, including fresh and populated schema coverage, Hibernate validation, report isolation and concurrent staff decisions. Maven packaged the production JAR. All 164 frontend tests passed alongside type checking, lint, formatting and the Vite production build.

All 18 Playwright journeys passed in 5.6 minutes using Chrome, fresh PostgreSQL, private storage, Mailpit and the fake Stripe fixture. The moderation journey covered private reports, staff assignment, post restriction and restoration, owner notifications, the administrator workspaces and a non-administrator permission boundary. It exercised the staff workspaces in light mode and the moderation queue in dark mode at 390 px. The isolated production Compose stack also upgraded the retained Phase 20 fixture database and passed same-origin health.

Moderation workspaces and the financial overview load on demand. The production landing entry was 527.23 kB uncompressed with a 159.48 kB Vite gzip estimate. The Phase 20 entry was 523.04 kB uncompressed. The estimate describes the built asset. Served transfer bytes and browser loading metrics were outside this focused comparison.

## Focused performance comparison

The Phase 20 and Phase 16 production images ran consecutively on the same host, through the same isolated Compose frontend origin and against the same seeded database. The fixture has 600 creators, 67,882 follows and 4,912 posts. Stripe was disabled. For each endpoint, `scripts/performance/api.ps1` ran three four-second passes at three virtual users and sampled SQL over 12 sequential requests. The runner warmed follower-ranked discovery for 12 seconds before each version's measurements. To reproduce, run the script with `-Repetitions 3 -Seconds 4 -Only @('discovery-followers','discovery-recent','feed')` with a distinct `-Label` for each version, rebuilding and upgrading the isolated stack between versions. Pass the labels to `node scripts/performance/api-summary.cjs` for summary statistics.

| Endpoint | P50, ms | P95, ms (run range) | P99, ms | Requests/s | SQL calls/request | SQL ms/request |
| --- | ---: | --- | ---: | ---: | ---: | ---: |
| Discovery by followers | 29.38 → 26.71 | 46.04 → 35.22 (43.49–84.48 → 34.80–37.72) | 60.33 → 41.06 | 95.39 → 108.47 | 4 → 4 | 31.18 → 22.35 |
| Discovery by recency | 9.36 → 9.17 | 35.14 → 16.92 (22.59–92.91 → 13.40–19.67) | 83.61 → 25.44 | 204.51 → 288.48 | 4 → 4 | 3.72 → 5.35 |
| Following feed | 7.89 → 7.66 | 13.45 → 13.53 (10.51–18.40 → 11.91–18.10) | 21.88 → 19.50 | 339.61 → 348.98 | 9 → 9 | 1.01 → 1.91 |

The table gives medians of run-level HTTP metrics and mean statement execution time per request for the separate SQL samples. All 16,316 timed requests succeeded, and payload sizes matched. The comparison detected no HTTP latency regression. Discovery baseline tail latency varied considerably, so the results do not establish that the new predicates improved discovery. Recency and feed SQL samples spent more time in PostgreSQL, with no increase in statement count and no corresponding HTTP slowdown in these runs.

## Persistent runtime

On 2026-12-14, the tested production images were deployed to `creatorhub-runtime` with the existing PostgreSQL, private storage and Mailpit containers. The first Compose wait timed out. The backend subsequently reported healthy with both migrations applied, then the frontend rollout completed. The frontend and direct API health checks passed. PostgreSQL and the private object store were healthy, anonymous bucket listing returned 403, and Mailpit was available. The runtime remains running.

The before-and-after checks matched for retained application record fingerprints, including accounts, roles, session identities, content, media metadata, notifications, audit history, subscriptions and recorded Stripe events. Financial aggregates matched separately by currency and environment. The existing configuration and mount bindings matched. The migration ledger contains both expected changesets, and the new reports and cases tables are empty. Runtime verification created no moderation cases or Stripe transactions.

The live read-only browser check used an existing administrator session on 2026-12-14. The dashboard rendered account, creator, post, paid membership and moderation counts alongside recent activity. The moderation queue rendered its filters and the expected empty state. The financial overview displayed separate PLN and USD sections. Staff navigation opened the dashboard, case queue, financial overview, user management and audit logs, where existing events rendered. An ordinary creator session was denied administration access. Consequential moderation actions were exercised only with isolated fixtures. Phase 16 passed.
