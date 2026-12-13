\set ON_ERROR_STOP on
\pset pager off
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';

DO $$
BEGIN
    IF current_database() <> 'creatorhub_perf' THEN
        RAISE EXCEPTION 'Run these plans only against the isolated creatorhub_perf database';
    END IF;
END
$$;

-- Mirrors CreatorDiscovery.list's baseline follower-count page. The filtered case
-- adds the same slug, display name and tagline substring predicate as the application.
PREPARE creator_discovery_baseline(timestamptz, text, integer, bigint) AS
SELECT c.id, c.slug, c.display_name, c.tagline, c.about, c.avatar_media_id, c.cover_media_id, c.publication_status,
    c.published_at, c.created_at, c.updated_at,
    (SELECT count(*) FROM creator_follows f JOIN users follower ON follower.id = f.follower_user_id
     WHERE (follower.status = 'ACTIVE' OR (follower.status = 'SUSPENDED' AND follower.suspended_until <= $1))
       AND f.creator_id = c.id) AS follower_count
FROM creator_profiles c JOIN users u ON u.id = c.user_id
WHERE c.publication_status = 'PUBLISHED'
    AND (u.status = 'ACTIVE' OR (u.status = 'SUSPENDED' AND u.suspended_until <= $1))
    AND ($2 IS NULL OR (
        strpos(lower(c.slug), lower($2 COLLATE pg_catalog."C")) > 0
        OR strpos(lower(c.display_name COLLATE pg_catalog.pg_unicode_fast), lower($2 COLLATE pg_catalog.pg_unicode_fast)) > 0
        OR strpos(lower(c.tagline COLLATE pg_catalog.pg_unicode_fast), lower($2 COLLATE pg_catalog.pg_unicode_fast)) > 0))
ORDER BY follower_count DESC, c.slug, c.id LIMIT $3 OFFSET $4;

-- Candidate: scope matching creator IDs before counting, then load profile details for the page.
PREPARE creator_discovery_candidate(timestamptz, text, integer, bigint) AS
WITH candidates AS MATERIALIZED (
    SELECT c.id, c.slug
    FROM creator_profiles c JOIN users u ON u.id = c.user_id
    WHERE c.publication_status = 'PUBLISHED'
        AND (u.status = 'ACTIVE' OR (u.status = 'SUSPENDED' AND u.suspended_until <= $1))
        AND ($2 IS NULL OR (
            strpos(lower(c.slug), lower($2 COLLATE pg_catalog."C")) > 0
            OR strpos(lower(c.display_name COLLATE pg_catalog.pg_unicode_fast), lower($2 COLLATE pg_catalog.pg_unicode_fast)) > 0
            OR strpos(lower(c.tagline COLLATE pg_catalog.pg_unicode_fast), lower($2 COLLATE pg_catalog.pg_unicode_fast)) > 0))
), follower_totals AS (
    SELECT f.creator_id, count(*) AS follower_count
    FROM creator_follows f JOIN users follower ON follower.id = f.follower_user_id
    WHERE f.creator_id = ANY(ARRAY(SELECT id FROM candidates))
        AND (follower.status = 'ACTIVE' OR (follower.status = 'SUSPENDED' AND follower.suspended_until <= $1))
    GROUP BY f.creator_id
), page AS (
    SELECT c.id, c.slug, coalesce(f.follower_count, 0) AS follower_count
    FROM candidates c LEFT JOIN follower_totals f ON f.creator_id = c.id
    ORDER BY follower_count DESC, c.slug, c.id LIMIT $3 OFFSET $4
)
SELECT c.id, c.slug, c.display_name, c.tagline, c.about, c.avatar_media_id, c.cover_media_id, c.publication_status,
    c.published_at, c.created_at, c.updated_at, p.follower_count
FROM page p JOIN creator_profiles c ON c.id = p.id
ORDER BY p.follower_count DESC, p.slug, p.id;

-- Repeat the broad comparison and keep buffer counts and plan nodes in the raw output.
-- Short SELECT warm-up is identical for both plans. EXECUTE is parameterized with the
-- same timestamp and query where relevant. These are PostgreSQL execution times.
SET LOCAL plan_cache_mode = force_custom_plan;
SELECT now() AS observed_at \gset
\o /dev/null
EXECUTE creator_discovery_baseline(:'observed_at', NULL, 20, 0);
EXECUTE creator_discovery_candidate(:'observed_at', NULL, 20, 0);
\o
\echo Creator discovery: broad baseline 1
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_baseline(:'observed_at', NULL, 20, 0);
\echo Creator discovery: broad candidate 1
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_candidate(:'observed_at', NULL, 20, 0);
\echo Creator discovery: broad candidate 2
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_candidate(:'observed_at', NULL, 20, 0);
\echo Creator discovery: broad baseline 2
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_baseline(:'observed_at', NULL, 20, 0);
\echo Creator discovery: broad baseline 3
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_baseline(:'observed_at', NULL, 20, 0);
\echo Creator discovery: broad candidate 3
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_candidate(:'observed_at', NULL, 20, 0);
\echo Creator discovery: exact slug baseline
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_baseline(:'observed_at', 'perf-creator-0001', 20, 0);
\echo Creator discovery: exact slug candidate
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_candidate(:'observed_at', 'perf-creator-0001', 20, 0);
SET LOCAL plan_cache_mode = force_generic_plan;
\echo Creator discovery: exact slug generic baseline
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_baseline(:'observed_at', 'perf-creator-0001', 20, 0);
\echo Creator discovery: exact slug generic candidate
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_discovery_candidate(:'observed_at', 'perf-creator-0001', 20, 0);

PREPARE creator_recent_baseline(timestamptz, integer, bigint) AS
SELECT c.id, c.slug, c.display_name, c.tagline, c.about, c.avatar_media_id, c.cover_media_id, c.publication_status,
    c.published_at, c.created_at, c.updated_at,
    (SELECT count(*) FROM creator_follows f JOIN users follower ON follower.id = f.follower_user_id
     WHERE (follower.status = 'ACTIVE' OR (follower.status = 'SUSPENDED' AND follower.suspended_until <= $1))
       AND f.creator_id = c.id) AS follower_count
FROM creator_profiles c JOIN users u ON u.id = c.user_id
WHERE c.publication_status = 'PUBLISHED'
    AND (u.status = 'ACTIVE' OR (u.status = 'SUSPENDED' AND u.suspended_until <= $1))
ORDER BY c.published_at DESC, c.slug, c.id LIMIT $2 OFFSET $3;

PREPARE creator_recent_candidate(timestamptz, integer, bigint) AS
WITH page AS MATERIALIZED (
    SELECT c.id, c.slug, c.published_at AS sort_key
    FROM creator_profiles c JOIN users u ON u.id = c.user_id
    WHERE c.publication_status = 'PUBLISHED'
        AND (u.status = 'ACTIVE' OR (u.status = 'SUSPENDED' AND u.suspended_until <= $1))
    ORDER BY sort_key DESC, c.slug, c.id LIMIT $2 OFFSET $3
), follower_totals AS (
    SELECT f.creator_id, count(*) AS follower_count
    FROM creator_follows f JOIN users follower ON follower.id = f.follower_user_id
    WHERE f.creator_id = ANY(ARRAY(SELECT id FROM page))
        AND (follower.status = 'ACTIVE' OR (follower.status = 'SUSPENDED' AND follower.suspended_until <= $1))
    GROUP BY f.creator_id
)
SELECT c.id, c.slug, c.display_name, c.tagline, c.about, c.avatar_media_id, c.cover_media_id, c.publication_status,
    c.published_at, c.created_at, c.updated_at, coalesce(f.follower_count, 0) AS follower_count
FROM page p JOIN creator_profiles c ON c.id = p.id LEFT JOIN follower_totals f ON f.creator_id = p.id
ORDER BY p.sort_key DESC, p.slug, p.id;

SET LOCAL plan_cache_mode = force_custom_plan;
SELECT now() AS observed_at \gset
\o /dev/null
EXECUTE creator_recent_baseline(:'observed_at', 20, 0);
EXECUTE creator_recent_candidate(:'observed_at', 20, 0);
\o
\echo Creator recent: baseline 1
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_recent_baseline(:'observed_at', 20, 0);
\echo Creator recent: candidate 1
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_recent_candidate(:'observed_at', 20, 0);
\echo Creator recent: candidate 2
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_recent_candidate(:'observed_at', 20, 0);
\echo Creator recent: baseline 2
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_recent_baseline(:'observed_at', 20, 0);
\echo Creator recent: baseline 3
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_recent_baseline(:'observed_at', 20, 0);
\echo Creator recent: candidate 3
EXPLAIN (ANALYZE, BUFFERS) EXECUTE creator_recent_candidate(:'observed_at', 20, 0);
ROLLBACK;
