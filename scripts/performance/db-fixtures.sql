\set ON_ERROR_STOP on
BEGIN;

DO $$
BEGIN
    IF current_database() <> 'creatorhub_perf' THEN
        RAISE EXCEPTION 'Performance fixtures require the isolated creatorhub_perf database';
    END IF;
    IF EXISTS (SELECT 1 FROM users) THEN
        RAISE EXCEPTION 'Performance fixtures require an empty migrated database';
    END IF;
END
$$;

CREATE TEMP TABLE perf_accounts ON COMMIT DROP AS
SELECT n, md5('perf-user-' || n)::uuid AS id,
    CASE n WHEN 1 THEN 'perf_owner' WHEN 601 THEN 'perf_viewer' WHEN 4601 THEN 'perf_admin'
        ELSE 'perf_user_' || n END AS username
FROM generate_series(1, 4601) AS n;

INSERT INTO users (id, username, email, password_hash, status, suspended_until, created_at, updated_at)
SELECT id, username, username || '@example.test',
    CASE WHEN n IN (1, 601, 4601) THEN
        '{argon2}$argon2id$v=19$m=19456,t=2,p=1$fbdqKl8UFWmUKsHBIACmSA$VnpjRJnmWK1711RSZOtzSwALAXkaa7he5f7SEy2tBuw'
        ELSE '$argon2id$synthetic_performance_fixture' END,
    CASE WHEN n % 31 = 0 THEN 'BANNED' WHEN n % 29 = 0 THEN 'SUSPENDED' ELSE 'ACTIVE' END,
    CASE WHEN n % 31 <> 0 AND n % 29 = 0 THEN
        now() + CASE WHEN n % 2 = 0 THEN interval '1 day' ELSE interval '-1 day' END END,
    now() - interval '100 days', now() - interval '100 days'
FROM perf_accounts;

INSERT INTO user_profiles (user_id, display_name, visibility)
SELECT id, 'Performance member ' || n, CASE WHEN n % 3 = 0 THEN 'PRIVATE' ELSE 'PUBLIC' END
FROM perf_accounts;

INSERT INTO user_roles (user_id, role_id)
SELECT a.id, r.id FROM perf_accounts a CROSS JOIN roles r
WHERE r.name = 'USER' OR r.name = 'CREATOR' AND a.n <= 600 OR r.name = 'ADMIN' AND a.n = 4601;

CREATE TEMP TABLE perf_creators ON COMMIT DROP AS
SELECT n, md5('perf-creator-' || n)::uuid AS id, id AS user_id
FROM perf_accounts WHERE n <= 600;

INSERT INTO creator_profiles (id, user_id, slug, display_name, tagline, about, publication_status,
    onboarding_rules_version, onboarding_accepted_at, published_at, created_at, updated_at)
SELECT id, user_id, 'perf-creator-' || lpad(n::text, 4, '0'), 'Performance creator ' || lpad(n::text, 4, '0'),
    'Synthetic creator discovery fixture', 'Sample writing about the creative process.',
    CASE WHEN n % 53 = 0 THEN 'UNPUBLISHED' ELSE 'PUBLISHED' END, 'perf-fixtures', now() - interval '90 days',
    now() - interval '1 minute' * n, now() - interval '90 days', now()
FROM perf_creators;

INSERT INTO creator_category_assignments (creator_id, category_id)
SELECT c.id, d.id FROM perf_creators c JOIN creator_categories d ON d.sort_order = (c.n - 1) % 14;

INSERT INTO creator_follows (follower_user_id, creator_id, created_at)
SELECT a.id, c.id, now() - interval '1 hour' * ((a.n + f.step) % 1000)
FROM perf_accounts a CROSS JOIN generate_series(0, 15) AS f(step)
JOIN perf_creators c ON c.n = 1 + ((a.n - 601) * 7 + f.step * 19) % 600
WHERE a.n BETWEEN 601 AND 4600;

INSERT INTO creator_follows (follower_user_id, creator_id, created_at)
SELECT a.id, c.id, now() - interval '1 hour' * (a.n % 1000)
FROM perf_accounts a JOIN perf_creators c ON c.n = 1 + a.n % 12
WHERE a.n BETWEEN 601 AND 4600
ON CONFLICT DO NOTHING;

-- Give the benchmark viewer a few varied accounts in their feed, including the featured creator.
INSERT INTO creator_follows (follower_user_id, creator_id, created_at)
SELECT a.id, c.id, now() - interval '1 day' FROM perf_accounts a CROSS JOIN perf_creators c
WHERE a.n = 601 AND c.n IN (1, 2, 3) ON CONFLICT DO NOTHING;

INSERT INTO creator_membership_settings (creator_id, currency)
SELECT id, CASE WHEN n % 2 = 1 THEN 'PLN' ELSE 'USD' END FROM perf_creators;

INSERT INTO membership_tiers (id, creator_id, name, description, status, sort_order, first_published_at, created_at, updated_at)
SELECT md5('perf-tier-' || c.n || '-' || t.n)::uuid, c.id, 'Performance tier ' || t.n, 'Synthetic catalog offer',
    'PUBLISHED', t.n - 1, now() - interval '80 days', now() - interval '85 days', now()
FROM perf_creators c CROSS JOIN generate_series(1, 3) AS t(n);

INSERT INTO tier_prices (id, tier_id, creator_id, billing_interval, amount_minor, currency, version_number)
SELECT md5('perf-price-' || t.id || '-' || offer.billing_interval)::uuid, t.id, t.creator_id,
    offer.billing_interval, (t.sort_order + 1) * offer.amount_minor, m.currency, 1
FROM membership_tiers t JOIN creator_membership_settings m USING (creator_id)
CROSS JOIN (VALUES ('MONTHLY', 2500), ('YEARLY', 25000)) offer(billing_interval, amount_minor);

INSERT INTO tier_benefits (tier_id, description, sort_order)
SELECT id, 'Synthetic benefit for benchmark navigation', 0 FROM membership_tiers;

CREATE TEMP TABLE perf_posts ON COMMIT DROP AS
SELECT c.n AS creator_number, p.n AS post_number, c.id AS creator_id, md5('perf-post-' || c.n || '-' || p.n)::uuid AS id,
    now() - interval '6 hours' * ((c.n + p.n * 7) % 240) AS published_at
FROM perf_creators c CROSS JOIN LATERAL generate_series(1, CASE WHEN c.n = 1 THEN 120 ELSE 8 END) AS p(n);

INSERT INTO posts (id, creator_id, slug, title, teaser, content, status, audience, created_at, first_published_at, published_at, updated_at)
SELECT id, creator_id, 'perf-post-' || lpad(post_number::text, 4, '0'), 'Performance post ' || post_number,
    'Synthetic teaser for the CreatorHub benchmark.',
    '[{"type":"paragraph","spans":[{"text":"This synthetic post is used to measure CreatorHub page rendering and public discovery."}]}]'::jsonb,
    'PUBLISHED', CASE WHEN post_number % 4 = 2 THEN 'FOLLOWERS_ONLY'
        WHEN post_number % 4 = 3 THEN 'MEMBERS_ONLY' WHEN post_number % 4 = 0 THEN 'SELECTED_TIERS' ELSE 'PUBLIC' END,
    published_at, published_at, published_at, published_at
FROM perf_posts;

INSERT INTO post_tiers (post_id, tier_id, creator_id)
SELECT id, md5('perf-tier-' || creator_number || '-1')::uuid, creator_id FROM perf_posts WHERE post_number % 4 = 0;

INSERT INTO post_tags (post_id, tag, sort_order)
SELECT id, 'benchmark', 0 FROM perf_posts;

CREATE TEMP TABLE perf_roots ON COMMIT DROP AS
SELECT p.id AS post_id, r.n, md5('perf-root-' || p.id || '-' || r.n)::uuid AS id, p.published_at + interval '1 minute' * r.n AS created_at
FROM perf_posts p CROSS JOIN LATERAL generate_series(1, CASE
    WHEN p.creator_number = 1 AND p.post_number = 1 THEN 320 WHEN p.creator_number = 1 THEN 22 ELSE 2 END) AS r(n);

INSERT INTO comments (id, post_id, author_id, body, created_at, pinned)
SELECT r.id, r.post_id, a.id, 'Synthetic discussion root ' || r.n, r.created_at, r.n = 1
FROM perf_roots r JOIN perf_accounts a ON a.n = 601 + r.n % 4000;

INSERT INTO comments (id, post_id, author_id, parent_id, body, created_at)
SELECT md5('perf-reply-' || r.id || '-' || reply.n)::uuid, r.post_id, a.id, r.id,
    'Synthetic threaded reply ' || reply.n, r.created_at + interval '1 second' * reply.n
FROM perf_roots r CROSS JOIN generate_series(1, 2) AS reply(n)
JOIN perf_accounts a ON a.n = 661 + (r.n + reply.n) % 3000
WHERE r.n % 3 = 1;

INSERT INTO post_likes (post_id, user_id, created_at)
SELECT p.id, a.id, p.published_at + interval '10 minutes'
FROM perf_posts p CROSS JOIN generate_series(1, 12) AS fan(n)
JOIN perf_accounts a ON a.n = 601 + (p.creator_number + p.post_number * 17 + fan.n) % 4000;

INSERT INTO comment_likes (comment_id, user_id)
SELECT c.id, a.id FROM perf_roots c CROSS JOIN generate_series(1, 3) AS fan(n)
JOIN perf_accounts a ON a.n = 601 + (c.n + fan.n * 17) % 4000 WHERE c.n % 4 = 1;

INSERT INTO post_bookmarks (post_id, user_id, saved_at)
SELECT p.id, a.id, p.published_at + interval '10 minutes'
FROM perf_posts p JOIN perf_accounts a ON a.n = 601 WHERE p.creator_number IN (1, 2, 3);

INSERT INTO outbox_events (id, kind, schema_version, resource_id, actor_id, related_id, recipient_id, dedup_key,
    occurred_at, state, next_attempt_at, completed_at)
SELECT md5('perf-event-' || p.id)::uuid, 'POST_PUBLISHED', 1, p.id, c.user_id, c.id, a.id, 'perf-event-' || p.id,
    p.published_at, 'COMPLETED', p.published_at, p.published_at
FROM perf_posts p JOIN perf_creators c ON c.n = p.creator_number JOIN perf_accounts a ON a.n = 601
WHERE p.creator_number IN (1, 2, 3) AND p.post_number % 4 = 1;

INSERT INTO notifications (id, recipient_id, event_id, category, created_at, read_at)
SELECT md5('perf-notification-' || id)::uuid, recipient_id, id, 'CONTENT', occurred_at,
    CASE WHEN extract(hour from occurred_at)::int % 2 = 0 THEN occurred_at END
FROM outbox_events;

ANALYZE users, user_roles, user_profiles, creator_profiles, creator_follows, creator_category_assignments, posts,
    post_tags, post_tiers, membership_tiers, tier_prices, tier_benefits, comments, comment_likes, post_likes,
    post_bookmarks, outbox_events, notifications;

COMMIT;

SELECT 'users' AS fixture, count(*) FROM users UNION ALL
SELECT 'creators', count(*) FROM creator_profiles UNION ALL
SELECT 'follows', count(*) FROM creator_follows UNION ALL
SELECT 'posts', count(*) FROM posts UNION ALL
SELECT 'tiers', count(*) FROM membership_tiers UNION ALL
SELECT 'prices', count(*) FROM tier_prices UNION ALL
SELECT 'comments_and_replies', count(*) FROM comments UNION ALL
SELECT 'likes', count(*) FROM post_likes UNION ALL
SELECT 'bookmarks', count(*) FROM post_bookmarks UNION ALL
SELECT 'notifications', count(*) FROM notifications;
