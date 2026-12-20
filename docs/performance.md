# Phase 20 performance

**Status: PASSED.** Isolated regression and performance checks passed, and the optimized persistent runtime completed live verification.

## Portfolio summary

The paired local HTTP benchmark completed 210,054 requests with zero errors across 96 timed runs. Follower discovery median-run P95 fell from 384.19 to 26.77 ms (93.0%), and throughput rose from 8.67 to 135.74 requests/s (15.7×). The admin directory reduced SQL statements from 9 to 5 per request (44.4%), and the feed and analytics overview also reduced statement counts. Initial JavaScript transfer fell from 576,413 to 186,196 bytes, and throttled mobile landing LCP from 4,936 to 2,648 ms. Feed and analytics HTTP latency varied despite fewer SQL calls. These figures describe the Phase 20 local measurements on synthetic data. Later Phase 16 verification added a focused paired discovery/feed comparison of 16,316 requests with no errors and preserved statement counts. [Phase 16 comparison](administration-moderation.md#focused-performance-comparison)

The comparison starts at `d8032708b4c418a38ac1c7658c2c33d4f6cda08b`, the merge of Phase 17. GitHub CI passed backend, frontend and Compose at that commit. [GitHub Actions run 49031290092](https://github.com/SviatoslavBeiar/CreatorHub/actions/runs/49031290092)

## Measurement conditions

The host was Windows 11 Home with an Intel Core i5-13420H, 12 logical CPUs and 15.73 GiB RAM. Docker Desktop Engine 28.0.1 exposed 12 CPUs and 7.62 GiB to Linux containers. Tests used Compose 2.33.1, PostgreSQL 18, Java 25, Node 26.13.1 and k6 1.0.0-rc1. The existing persistent stack and unrelated local containers remained running. Benchmark workloads used only the isolated project and ran one at a time.

The first successful isolated start took 18.20 seconds from `compose up` to container readiness. The preceding image build took 3.17 seconds with cached layers. Initial Docker image sizes were 437 MB for the backend, 163 MB for the frontend, 458 MB for PostgreSQL, 820 MB for object storage and 36.3 MB for Mailpit. The initial start includes provisioning PostgreSQL and object storage on fresh volumes.

The fixture contained 4,601 users, 600 creators, 67,882 follows, 4,912 posts, 1,800 tiers, 3,600 price versions, 24,224 comments and replies, 58,944 post likes, 136 bookmarks and 34 notifications before adding media. It also included 800 confirmed synthetic subscriptions, 800 initial receipts and 600 renewal receipts across two currency scopes. The payments were recorded directly in the isolated database.

## Reproduce the benchmark

Use Java 25, PowerShell 7.4 or newer, Docker Compose, Node.js 26 and k6. Install the locked Playwright dependencies in `e2e/` and use the same Chrome binary for each browser run. Keep both versions on the same host and allow each workload to finish before starting the next. Save the first run's results before building the comparison version.

For a new baseline, use a separate checkout at `d803270` with a copy of `scripts/performance/`. Reuse the same isolated project name, volumes, environment file, synthetic signing keys and media credentials when you switch to the optimized checkout. Copy the ignored results into the same local result directory before generating a comparison. The credentials generated here are for the isolated fixtures.

From the repository root, start the isolated project and load the fixtures once, in order.

```powershell
./scripts/performance/stack.ps1 up
$psql = @('exec', '-i', 'creatorhub-perf-postgres-1', 'psql', '-X', '-v', 'ON_ERROR_STOP=1',
    '-U', 'creatorhub', '-d', 'creatorhub_perf')
Get-Content -Raw scripts/performance/db-fixtures.sql | docker @psql
Get-Content -Raw scripts/performance/db-finance-fixtures.sql | docker @psql
```

The stack uses frontend port 3500, backend port 8580, PostgreSQL port 57432, Mailpit ports 8525 and 1525, and media port 39000 on loopback. It uses separate database and object storage volumes, generated signing keys and storage credentials. The Stripe gateway, Checkout and scheduled Stripe reconciliation are disabled. The objects and payment evidence are synthetic. If the two Compose subnets are in use, set `PERF_DEFAULT_SUBNET` and `PERF_STORAGE_SUBNET` to unused private subnets.

Use the same Compose project and populated volumes for the comparison. Run the scripts with a new label such as `optimized` after rebuilding with `stack.ps1 up`. `stack.ps1 stop` stops the benchmark containers and keeps the fixture volumes.

```powershell
./scripts/performance/api.ps1 -Label baseline -Repetitions 3 -Seconds 4
./scripts/performance/contracts.ps1 -Version baseline
./scripts/performance/resources.ps1 -Label baseline
./scripts/performance/profile.ps1 -Label baseline
node scripts/performance/media.cjs baseline
node scripts/performance/api-summary.cjs baseline optimized
```

The API script warms the follower-ranked discovery endpoint for 12 seconds, probes each endpoint once, then samples SQL statements over 12 sequential successful requests per endpoint. It excludes transaction begin, commit, rollback, setup `SET` commands, statistics queries and idle notification worker claims. The count includes the JDBC isolation-level read. Three k6 virtual users issue GET requests through the Nginx frontend. Synthetic accounts authenticate outside the timed windows. k6 requires zero failed responses. Tables report the median of the three run-level metrics, with P95 ranges for the changed paths. The JVM profile records a separate instrumented startup and discovery workload with eight Docker Stats samples.

Run `contracts.ps1 -Version optimized` after rebuilding. It compares seven discovery responses and three CSV exports against baseline bytes, and checks the PLN overview and revenue CSV against independent SQL totals from the fixture. The remaining USD totals come from a separate synthetic creator's payment evidence. Exact current MRR and ARR behavior is covered in the isolated billing and analytics suites with the test-only Stripe adapter.

Run `Get-Content -Raw scripts/performance/db-plans.sql | docker @psql` to reproduce the discovery plans. The plan script runs read-only and compares broad and selective requests. Run `./scripts/performance/db-analytics-plans.ps1` from the optimized checkout to extract and compare the baseline and optimized analytics statements.

For browser measurements, use Chrome 159 or record the version you run. Create `.local/phase20-browser/fixture.json` with the synthetic values from the fixture script.

```json
{
  "creatorSlug": "perf-creator-0001",
  "creatorName": "Performance creator 0001",
  "postSlug": "perf-post-0001",
  "postTitle": "Performance post 1",
  "email": "perf_owner@example.test",
  "password": "CreatorHubPerfLocal-20!"
}
```

```powershell
$env:CREATORHUB_PERF_BROWSER_FIXTURE = '.local/phase20-browser/fixture.json'
node scripts/performance/browser.cjs > .local/phase20-browser/baseline.json
```

Chrome ran one warm-up and five measured navigations per route and profile, each with a fresh browser context. Desktop was 1440 × 900 and unthrottled. Mobile was 390 × 844 at DPR 2, with 4× CPU throttling, 80 ms simulated latency and a 200 kB/s download rate. Measurements include contentful paint, route readiness, JavaScript transfer and unexpected browser or API errors.

Raw API metrics, SQL statements, JFR recordings, container samples and media results go under the ignored `.local/phase20/` directory. Browser results go under `.local/phase20-browser/`. Keep persistent runtime records and traffic out of the samples.

## Bottlenecks found in the baseline

- Follower-ranked discovery ran a correlated follower count for each published, eligible creator before it applied pagination. PostgreSQL executed the subplan 560 times, with around 101,000 shared-buffer hits. The median baseline plan took 368.32 ms across three repetitions. Recent sorting and direct creator-page reads have different query shapes and retain their own measurements.
- The authenticated feed used 15 SQL statements per request. Eight loaded the account, profile, role assignments and role records during JWT admission and the feed's separate transaction check. This included private account fields that authorization never used. The eight statements consumed about 0.22 ms of database execution per request on this host. Their cost also includes application-side materialization and database round trips.
- The production landing page fetched 576,413 bytes of JavaScript and 54,623 bytes of CSS without compression even when Chrome requested gzip. Parts of settings, staff and Studio came through the eager route tree. The baseline landing LCP was 596 ms on desktop and 4,936 ms on throttled mobile across five runs. This fixture has no external font or network dependency.

## Database plan comparisons

| PostgreSQL plan | Baseline execution | Candidate execution | Improvement |
| --- | ---: | ---: | ---: |
| Broad discovery sorted by followers | 358.97 ms | 19.40 ms | 94.6% lower |
| Exact slug, custom plan | 10.53 ms | 1.92 ms | 81.8% lower |
| Exact slug, generic plan | 11.18 ms | 2.07 ms | 81.5% lower |
| Discovery sorted by recency | 12.69 ms | 2.83 ms | 77.7% lower |
| Revenue aggregation and incomplete-evidence check | 15.37 ms | 9.11 ms | 40.7% lower |

These are paired `EXPLAIN (ANALYZE, BUFFERS)` results from the synthetic PostgreSQL database. The broad, recent and finance comparisons use the median of three alternating trials. The exact-slug figures are single probes for each plan-cache mode.

The final analytics query reproduced the improvement in a separate run. Its median was 15.17 ms versus 23.77 ms for the two baseline statements. The three paired baselines ranged from 19.30 to 27.54 ms, and the final candidate ranged from 11.36 to 16.06 ms.

The adopted discovery query aggregates eligible follows over the matching creator IDs using the existing follow index. Recency and name ordering select the requested page first. The broad plan reduced shared-buffer hits from around 101,000 to 1,155. The first aggregate candidate still scanned the 67,882-row follows table for a single matching creator and used around 1,560 buffer hits. The indexed version kept exact-slug execution near 2 ms. Eligibility still evaluates current account state, and ties still use slug and creator ID.

Authorization projects current roles for an effectively active account. The feed's transaction checks effective account status with a targeted query and retains the independent live session check. This removes account, password hash and profile hydration from those paths.

Analytics merges the collection aggregate and incomplete-evidence check so the shared invoice and payment facts are read once. The date range, recorded fees, deduplication rules, currency scopes and availability checks use the same financial evidence as before.

## Production bundle and compression

| Asset metric | Baseline | Optimized | Change |
| --- | ---: | ---: | ---: |
| Entry JavaScript, uncompressed | 576,413 B | 523,037 B | 9.3% smaller |
| Entry JavaScript, bytes sent with gzip accepted | 576,413 B | 186,196 B | 67.7% smaller |
| Entry CSS, uncompressed | 54,623 B | 50,574 B | 7.4% smaller |
| Entry CSS, bytes sent with gzip accepted | 54,623 B | 13,999 B | 74.4% smaller |
| All production JavaScript files | 711,897 B (15 files) | 719,065 B (27 files) | 1.0% larger |

Secondary workspace routes use React Router's lazy route loading. The code for those routes transfers when visited, with a small increase in total JavaScript across the complete build. Static JavaScript and CSS responses vary by `Accept-Encoding`. The same-origin discovery API returned 8,557 bytes with and without gzip requested during the frontend-only comparison. The Nginx compression rule applies to static assets.

## Cold Chrome navigation

| Route | Desktop LCP, baseline → optimized | Mobile LCP, baseline → optimized | Mobile ready, baseline → optimized | JavaScript transferred, baseline → optimized |
| --- | ---: | ---: | ---: | ---: |
| Landing | 596 → 516 ms | 4,936 → 2,648 ms | 4,282 → 2,889 ms | 576,413 → 186,196 B |
| Creator discovery | 456 → 436 ms | 4,224 → 2,324 ms | 4,994 → 3,084 ms | 576,413 → 186,196 B |
| Storefront | 584 → 496 ms | 5,532 → 3,284 ms | 5,787 → 3,654 ms | 576,413 → 186,196 B |
| Post | 548 → 476 ms | 5,944 → 3,452 ms | 6,592 → 3,945 ms | 602,611 → 196,106 B |
| Feed | 480 → 480 ms | 5,992 → 3,328 ms | 5,832 → 3,388 ms | 602,611 → 196,106 B |
| Studio | 416 → 420 ms | 6,092 → 3,700 ms | 6,393 → 3,757 ms | 576,413 → 191,152 B |
| Analytics | 568 → 544 ms | 5,704 → 3,076 ms | 6,492 → 3,415 ms | 599,222 → 199,058 B |
| Notifications | 532 → 520 ms | 5,376 → 3,240 ms | 5,449 → 3,308 ms | 580,699 → 187,890 B |

These are medians of five cold navigations per route and profile. Both browser versions used the original backend image to isolate the frontend changes. Analytics uses the populated finance fixture in both versions. The initial landing mobile LCP ranged from 4,656 to 5,252 ms. The targeted baseline rerun ranged from 4,532 to 5,240 ms. The optimized range was 2,376 to 3,000 ms. The 80 original, 30 populated baseline follow-up and 80 optimized recorded navigations had zero unexpected HTTP and page errors. One earlier baseline warm-up aborted a discovery request and timed out. The unchanged-image retry completed the targeted run.

The median mobile document load event moved from 3,691 to 1,932 ms for landing, 3,755 to 1,863 ms for discovery and 4,421 to 2,137 ms for analytics. Desktop document load medians moved from 384 to 270 ms, 302 to 284 ms and 390 to 325 ms respectively. Studio requests four JavaScript files on a cold deep link after splitting, compared with one before. The public landing page still requests one.

| Median cumulative layout shift | Desktop baseline → optimized | Mobile baseline → optimized |
| --- | ---: | ---: |
| Landing | 0 → 0 | 0 → 0 |
| Creator discovery | 0.08317 → 0 | 0.07043 → 0.07043 |
| Analytics | 0 → 0 | 0.01650 → 0.01650 |

Desktop discovery ranged from 0 to 0.08317 in both versions. The median shift there varied across runs. Paired layout measurements cover the three routes in the targeted follow-up. The other routes' original baseline preceded layout instrumentation.

## Same-origin API comparison

Each cell shows baseline → optimized. The 48 measured runs per version returned zero errors across 101,097 baseline and 108,957 optimized requests.

| Workload | Average (ms) | P50 (ms) | P95 (ms) | P99 (ms) | Requests/s | Statements/request | SQL ms/request |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| admin-users | 4.65 → 4.77 | 4.50 → 4.61 | 6.31 → 6.31 | 8.28 → 8.03 | 632.36 → 603.06 | 9 → 5 | 0.643 → 0.774 |
| analytics-export | 43.59 → 41.47 | 42.76 → 40.68 | 51.90 → 48.75 | 56.21 → 56.38 | 68.53 → 71.63 | 16 → 11 | 33.217 → 29.178 |
| analytics-overview | 42.08 → 42.79 | 40.65 → 41.77 | 48.21 → 50.25 | 66.76 → 59.86 | 71.11 → 69.58 | 16 → 11 | 41.458 → 38.968 |
| comments | 4.28 → 4.83 | 3.97 → 4.56 | 6.61 → 6.86 | 9.31 → 9.90 | 688.29 → 598.31 | 5 → 5 | 2.329 → 2.098 |
| creator-posts | 3.83 → 4.15 | 3.62 → 3.84 | 5.38 → 6.59 | 8.52 → 10.72 | 750.67 → 697.82 | 6 → 6 | 0.295 → 0.265 |
| discovery-followers | 343.11 → 21.83 | 343.27 → 21.14 | 384.19 → 26.77 | 413.45 → 29.48 | 8.67 → 135.74 | 4 → 4 | 282.573 → 14.382 |
| discovery-recent | 23.50 → 7.01 | 22.44 → 6.79 | 35.53 → 8.86 | 44.24 → 11.30 | 126.28 → 415.44 | 4 → 4 | 13.061 → 2.892 |
| feed | 6.99 → 7.98 | 6.86 → 7.74 | 9.15 → 10.47 | 12.38 → 13.31 | 423.15 → 368.21 | 15 → 9 | 1.428 → 0.841 |
| notifications | 5.52 → 5.10 | 5.22 → 4.86 | 8.24 → 7.21 | 10.77 → 9.60 | 533.49 → 566.53 | 14 → 8 | 0.469 → 0.512 |
| payment-history | 3.47 → 3.54 | 3.29 → 3.33 | 4.41 → 4.57 | 5.68 → 6.05 | 844.17 → 807.32 | 7 → 4 | 0.295 → 0.321 |
| post-detail | 3.79 → 3.05 | 3.46 → 2.88 | 5.80 → 4.35 | 9.10 → 5.59 | 760.82 → 945.34 | 6 → 6 | 0.097 → 0.095 |
| replies | 3.29 → 4.37 | 3.16 → 4.23 | 4.43 → 5.64 | 7.04 → 9.06 | 888.37 → 659.65 | 5 → 5 | 0.129 → 0.167 |
| saved | 5.78 → 5.52 | 5.49 → 5.37 | 7.86 → 7.15 | 10.41 → 10.37 | 511.09 → 529.33 | 17 → 11 | 0.497 → 0.432 |
| storefront | 4.48 → 3.46 | 4.37 → 3.31 | 6.33 → 4.64 | 8.04 → 6.18 | 647.77 → 833.41 | 4 → 4 | 0.996 → 0.601 |
| subscriber-history | 3.51 → 3.73 | 3.28 → 3.59 | 4.81 → 4.89 | 6.77 → 7.44 | 832.51 → 770.75 | 7 → 4 | 0.338 → 0.293 |
| tiers | 3.71 → 2.88 | 3.29 → 2.77 | 6.95 → 4.04 | 12.57 → 5.14 | 768.80 → 993.37 | 5 → 5 | 0.157 → 0.155 |

Follower-ranked discovery reduced median P95 by 93.0% and sustained 15.7× as many requests per second with three virtual users. The P95 ranges across the three runs were 371.38–519.42 ms before and 26.40–28.10 ms after. Recency discovery P95 ranged from 27.09–38.77 ms before and 8.20–9.25 ms after. Both changes kept their four statements per request. Sequential PostgreSQL execution for follower-ranked discovery fell from 282.57 to 14.38 ms per request.

The feed used six fewer statements and its sequential SQL execution fell from 1.43 to 0.84 ms per request. Its median P95 rose from 9.15 to 10.47 ms and its baseline and optimized P95 ranges overlapped. Analytics overview used five fewer statements and its sequential SQL execution fell from 41.46 to 38.97 ms per request. Its median P95 moved from 48.21 to 50.25 ms, with overlapping ranges of 47.41–55.93 and 47.48–55.73 ms. The CSV export P95 moved from 51.90 to 48.75 ms, also with overlapping ranges. Short runs of unchanged paths varied in both directions. The SQL timings and HTTP timings come from separate samples.

## JVM and Docker

| Metric | Baseline | Optimized |
| --- | ---: | ---: |
| Backend median CPU | 14.11% | 62.37% |
| PostgreSQL median CPU | 288.68% | 243.43% |
| Nginx median CPU | 0.45% | 3.91% |
| Object storage median CPU | 0.33% | 0.41% |
| Mailpit median CPU | 0.00% | 0.00% |
| Backend median memory | 408.85 MiB | 448.15 MiB |
| PostgreSQL median memory | 227.15 MiB | 200.40 MiB |
| Nginx median memory | 14.55 MiB | 12.25 MiB |
| Object storage median memory | 143.10 MiB | 129.30 MiB |
| Mailpit median memory | 15.80 MiB | 15.81 MiB |
| Peak heap at JFR GC sample points | 88.49 MiB | 104.20 MiB |
| Last heap sample after GC | 52.84 MiB | 54.35 MiB |
| Garbage collection events in 40 seconds | 26 | 39 |
| Spring-reported uninstrumented startup | 7.30 s | 7.62 s |

Docker Stats medians use eight samples during a separate discovery run with JFR enabled. The workload used the same three virtual users and completed 11.16 versus 134.27 requests per second. CPU and memory reflect the higher completed workload as well as startup residency. Fixed-throughput CPU and memory remain unmeasured. PostgreSQL samples showed a five-connection Hikari pool with two or three active connections during the measured window. The JFR recordings covered startup and active requests. Java execution samples were spread across methods. The evidence supports keeping the existing pool, heap and GC configuration.

The optimized Compose build took 14.54 seconds and the populated upgrade reached readiness in 14.77 seconds. The baseline image build used cached layers and the baseline startup initialized fresh volumes. Those two wall-clock pairs describe different work. Both backend images reported 437 MB and both frontend images reported 163 MB at Docker's displayed precision. The populated PostgreSQL 18.7 instance reported 20 Liquibase entries.

## Private media measurements

The runner used one serial client, ten warm-ups and 40 measured reads per operation per trial. It reused a 524,332-byte WAV and a 728-byte image thumbnail. The byte range was 4,096 bytes. Both versions returned the expected bytes and privacy responses with zero errors.

| Operation | Baseline P50 / P95 (ms), trials 1 and 2 | Optimized P50 / P95 (ms), trials 1 and 2 |
| --- | ---: | ---: |
| Audio HEAD | 5.88 / 7.15, 3.79 / 4.33 | 12.29 / 15.21, 9.41 / 10.84 |
| Full audio | 13.07 / 17.02, 8.77 / 10.82 | 19.81 / 27.33, 17.42 / 25.39 |
| Audio Range | 7.25 / 8.83, 5.74 / 8.06 | 12.04 / 15.90, 10.82 / 14.54 |
| Image thumbnail | 7.09 / 11.34, 5.45 / 6.33 | 10.74 / 12.21, 8.91 / 10.62 |

The initial baseline media trials used a long-running backend. The optimized trials started shortly after the profiling script restored the regular backend. The matched follow-up restarted the backend before each trial, kept the same frontend, volumes, environment and client, verified the running backend image ID, and ran one complete unrecorded warm-up trial before each measured trial. Trial order was optimized, baseline, optimized. Use `media-pair.ps1 -BaselineImage <image-id>` with the original backend image ID from `baseline/resources/container-image-ids.txt`.

| Operation | Baseline P50 / P95 (ms) | Optimized P50 / P95 (ms), bracket trials |
| --- | ---: | ---: |
| Audio HEAD | 10.34 / 14.36 | 8.25 / 10.63, 8.90 / 10.81 |
| Full audio | 30.31 / 78.70 | 12.79 / 22.27, 19.85 / 28.26 |
| Audio Range | 10.05 / 11.04 | 8.21 / 9.05, 10.16 / 15.37 |
| Image thumbnail | 9.96 / 13.22 | 8.19 / 11.52, 9.83 / 12.97 |

The broad slowdown from the first trials did not recur. Audio Range was slightly slower in one optimized trial and faster in the other. The full audio baseline tail illustrates the variability of this local end-to-end probe. All measured trials preserved bytes, privacy and HTTP status with zero errors. Media delivery code remains unchanged.

## Scope and limitations

- Discovery still counts eligible followers for every creator that matches follower ordering before applying pagination. The candidate ID set is materialized so the existing index can restrict the scan. Offset pagination and the public API are unchanged. The plans did not justify another index or a migration.
- Analytics shares one materialized set of payment facts for the two operations. The isolated provider is disabled, so current recurring metrics and entitlement behavior are exercised by the deterministic adapter tests. The load test represents its seeded history and offers a limited view of larger financial histories that might spill work to disk.
- The application retained its existing cache, polling, notification and reconciliation settings. The sampled workload provided no basis for tuning those settings or adding a service. JFR, PostgreSQL, Chrome and Docker evidence comes from this local comparison. External clients, CDN behavior, sustained load, Lighthouse and field Core Web Vitals were outside the measured runs.

## Isolated verification

- Maven verification passed 222 tests, including 175 using PostgreSQL Testcontainers, with zero failures, errors or skips. This included migration, billing, authentication, entitlement and object storage coverage. The production JAR built. Maven ran from an isolated backend source copy whose 252 source, resource and wrapper file hashes matched the working tree. Surefire reported a fork exit timeout during shutdown after the tests, then Maven packaged successfully and exited successfully.
- TypeScript, ESLint, Prettier and the production frontend build passed. Vitest finished with 158 passed across 16 files and zero skips. Earlier concurrent attempts timed out on workers or assertions. The Studio navigation test now waits for its lazy route without changing the existing assertions. The Windows build emitted the same entry asset as the benchmark image. Vite still reports the entry above its 500 kB advisory threshold.
- The fresh standalone Java and Vite browser harness passed migrations, Hibernate validation and same-origin health. The isolated production images also started against the populated fixture database, whose 20 Liquibase entries are intact. The patch adds no migration.
- All 17 distinct Playwright journeys passed on isolated stacks. The first run passed 15 and recorded two failures in publish requests immediately after creator onboarding. The two targeted reruns on a fresh stack kept the assertions, added failure diagnostics, and passed. The passing journeys cover discovery, following feed, protected media and playback, analytics and CSVs, account switching, notifications, staff access, responsive layouts and both themes. Billing used the test-only Stripe adapter.

## Persistent runtime verification

The verified isolated backend and frontend images were promoted to `creatorhub-runtime` by image ID. Compose recreated only those two services, preserving each service's original environment file list. Both the frontend-origin API and direct backend health reported `UP`. PostgreSQL, authenticated private object storage and Mailpit were healthy. Anonymous listing of the storage bucket returned HTTP 403.

The read-only pre/post comparison matched fingerprints for 23 populated data groups, three currency-separated payment totals, the application environment and persistent mounts. Both expected creator records remained present. The 20 Liquibase entries matched. The deployment retained the existing database and media volumes. It used the existing Stripe configuration without initiating a transaction.

Live Chrome passed follower-ranked discovery, both storefronts, all four monthly and annual offers, the guest paywall, both retained subscriptions, premium images and discussion, and subscriber notifications and preferences. Following Feed returned the expected empty state for both retained subscriber accounts. The isolated posts journey exercised a populated feed. Guest and subscriber analytics access was denied as expected.

The existing signed-in administrator opened Administration, the populated user management table, the audit event list and the moderation workspace on the deployed frontend. Read-only staff checks passed.

An existing creator owner opened Creator Studio Analytics on the deployed frontend and loaded the 30-day PLN report. Revenue, members and audience, membership tiers, content engagement and recent activity rendered. All three CSVs downloaded and parsed with their expected headers. Revenue contained 30 consecutive daily buckets, membership tiers contained one PLN row and content engagement contained one post row with numeric counters. The revenue and tier exports reconciled exactly for gross collections and payment counts. The frontend-origin and direct backend health checks still reported `UP` afterward.

Run `scripts/performance/runtime-check.ps1 -Phase before` and `-Phase after` to capture another paired runtime snapshot with a new `-Run` label. The ignored snapshot omits secret values and uses hashes for row groups and configuration.
