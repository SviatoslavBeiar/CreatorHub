param(
    [Parameter(Mandatory)][ValidateSet('before', 'after')][string]$Phase,
    [ValidatePattern('^[a-z0-9][a-z0-9-]*$')][string]$Run = 'deployment'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$directory = Join-Path $root ".local/phase20/qa/$Run"
$snapshot = Join-Path $directory "$Phase.txt"
$before = Join-Path $directory 'before.txt'
if (Test-Path -LiteralPath $snapshot) { throw 'This snapshot already exists. Supply a new run name.' }
if ($Phase -eq 'after' -and !(Test-Path -LiteralPath $before)) { throw 'Capture the before snapshot first.' }

foreach ($port in 3000, 8080) {
    $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/health" -TimeoutSec 5
    if ($health.status -ne 'UP') { throw "CreatorHub health check failed on port $port." }
}
$mailStatus = curl.exe --noproxy '*' --silent --show-error --max-time 5 --output NUL `
    --write-out '%{http_code}' 'http://127.0.0.1:8025/api/v1/info'
if ($LASTEXITCODE -ne 0 -or $mailStatus -ne '200') { throw 'Mailpit is unavailable.' }

$label = 'label=com.docker.compose.project=creatorhub-runtime'
$storage = docker ps --filter $label --filter 'label=com.docker.compose.service=storage' --format '{{.ID}}'
if ($LASTEXITCODE -ne 0 -or @($storage).Count -ne 1) { throw 'Expected one running runtime storage service.' }
$storageHealth = docker inspect --format '{{.State.Health.Status}}' $storage
if ($LASTEXITCODE -ne 0 -or $storageHealth -ne 'healthy') { throw 'The private storage health check failed.' }
$anonymousStatus = docker exec $storage sh -c 'curl --silent --show-error --max-time 5 --output /dev/null --write-out "%{http_code}" "http://127.0.0.1:8333/$S3_BUCKET?list-type=2"'
if ($LASTEXITCODE -ne 0 -or $anonymousStatus -ne '403') { throw 'The runtime bucket did not reject an anonymous list request.' }

$postgres = docker ps --filter $label --filter 'label=com.docker.compose.service=postgres' --format '{{.ID}}'
if ($LASTEXITCODE -ne 0 -or @($postgres).Count -ne 1) { throw 'Expected one running runtime PostgreSQL service.' }
$backend = docker ps --filter $label --filter 'label=com.docker.compose.service=backend' --format '{{.ID}}'
if ($LASTEXITCODE -ne 0 -or @($backend).Count -ne 1) { throw 'Expected one running runtime backend service.' }

# Compare effective application configuration and persistent mount bindings without printing their values.
$environment = docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' $backend |
    Where-Object { $_ -match '^(AWS_|CREATORHUB_|SPRING_|STRIPE_)' }
if ($LASTEXITCODE -ne 0 -or !$environment) { throw 'Could not verify runtime configuration.' }
$mounts = docker inspect --format '{{range .Mounts}}{{println .Destination .Name .Source}}{{end}}' $postgres $storage $backend
if ($LASTEXITCODE -ne 0 -or !$mounts) { throw 'Could not verify runtime mount bindings.' }
$hashAlgorithm = [Security.Cryptography.SHA256]::Create()
try {
    $runtimeSettings = (@($environment) + @($mounts) | Where-Object { $_ } | Sort-Object -CaseSensitive) -join "`n"
    $digest = $hashAlgorithm.ComputeHash([Text.Encoding]::UTF8.GetBytes($runtimeSettings))
    $settingsFingerprint = [BitConverter]::ToString($digest).Replace('-', '').ToLowerInvariant()
} finally {
    $hashAlgorithm.Dispose()
}

# Keep fingerprints and financial totals in the ignored local directory. Only return aggregate values from SQL.
$sql = @'
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '10s';
SET LOCAL TIME ZONE 'UTC';

WITH retained(domain, value) AS (
    SELECT 'users', jsonb_build_array(id, status) FROM users
    UNION ALL SELECT 'databasechangelog', jsonb_build_array(id, author, filename, md5sum) FROM databasechangelog
    UNION ALL SELECT 'user_profiles', to_jsonb(p) FROM user_profiles p
    UNION ALL SELECT 'user_roles', to_jsonb(r) FROM user_roles r
    UNION ALL SELECT 'creator_profiles', to_jsonb(c) FROM creator_profiles c
    UNION ALL SELECT 'creator_follows', to_jsonb(f) FROM creator_follows f
    UNION ALL SELECT 'membership_tiers', to_jsonb(t) FROM membership_tiers t
    UNION ALL SELECT 'tier_prices', to_jsonb(p) FROM tier_prices p
    UNION ALL SELECT 'posts', to_jsonb(p) FROM posts p
    UNION ALL SELECT 'comments', to_jsonb(c) FROM comments c
    UNION ALL SELECT 'post_bookmarks', to_jsonb(b) FROM post_bookmarks b
    UNION ALL SELECT 'post_likes', to_jsonb(l) FROM post_likes l
    UNION ALL SELECT 'comment_likes', to_jsonb(l) FROM comment_likes l
    UNION ALL SELECT 'media_assets', to_jsonb(m) FROM media_assets m
    UNION ALL SELECT 'post_media', to_jsonb(m) FROM post_media m
    UNION ALL SELECT 'notifications', to_jsonb(n) FROM notifications n
    UNION ALL SELECT 'notification_preferences', to_jsonb(n) FROM notification_preferences n
    UNION ALL SELECT 'outbox_events', jsonb_build_array(id, kind, dedup_key) FROM outbox_events
    UNION ALL SELECT 'checkout_sessions', to_jsonb(c) FROM checkout_sessions c
    UNION ALL SELECT 'stripe_subscriptions', to_jsonb(s) - ARRAY[
        'last_synced_at', 'lifecycle_synced_at', 'lifecycle_attempted_at', 'lifecycle_attempt_id'
    ] FROM stripe_subscriptions s
    UNION ALL SELECT 'stripe_invoices', to_jsonb(i) - 'last_synced_at' FROM stripe_invoices i
    UNION ALL SELECT 'stripe_paid_periods', to_jsonb(p) - 'verified_at' FROM stripe_paid_periods p
    UNION ALL SELECT 'stripe_initial_payments', to_jsonb(p) FROM stripe_initial_payments p
    UNION ALL SELECT 'stripe_recurring_payments', to_jsonb(p) FROM stripe_recurring_payments p
), fingerprints AS (
    SELECT domain, md5(value::text) AS fingerprint FROM retained
)
SELECT domain, count(*), md5(string_agg(fingerprint, '' ORDER BY fingerprint))
FROM fingerprints GROUP BY domain ORDER BY domain;

WITH payments(source, environment, currency, amount, fee) AS (
    SELECT 'initial', environment, currency, amount_minor, application_fee_minor FROM stripe_initial_payments
    UNION ALL
    SELECT 'recurring', environment, currency, amount_minor, application_fee_minor FROM stripe_recurring_payments
)
SELECT source, environment, currency, count(*), sum(amount), sum(fee), count(*) FILTER (WHERE fee IS NULL)
FROM payments GROUP BY source, environment, currency ORDER BY source, environment, currency;

SELECT 'expected_creator_pairs', count(*)
FROM creator_profiles c JOIN users u ON u.id = c.user_id
WHERE (u.username, c.slug) IN (('vova123', 'awfawf'), ('popa123', 'bobik'));
COMMIT;
'@
$lines = $sql | docker exec -i $postgres sh -c 'exec psql -qXAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
if ($LASTEXITCODE -ne 0 -or !$lines) { throw 'The read-only runtime invariant query failed.' }
$lines = @("runtime_settings|$settingsFingerprint") + $lines
New-Item -ItemType Directory -Force -Path $directory | Out-Null
Set-Content -LiteralPath $snapshot -Value $lines -Encoding utf8
if ($lines -notcontains 'expected_creator_pairs|2') { throw 'One or both expected creator records are missing.' }

if ($Phase -eq 'after') {
    if (Compare-Object -ReferenceObject (Get-Content -LiteralPath $before) -DifferenceObject $lines -CaseSensitive) {
        throw 'Pre/post runtime invariants differ. Inspect the ignored snapshots for details.'
    }
    Write-Output 'Pre/post data fingerprints, currency-separated financial totals, runtime configuration and mounts match.'
} else {
    Write-Output 'Recorded the read-only runtime fingerprint and financial baseline.'
}
Write-Output 'Healthy frontend origin, backend, PostgreSQL, private storage and Mailpit.'
