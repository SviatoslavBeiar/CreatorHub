param(
    [ValidatePattern('^[0-9a-f]{7,40}$')]
    [string]$Baseline = 'd803270'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$sourcePath = 'backend/src/main/java/com/creatorhub/analytics/AnalyticsFinance.java'
$baselineSource = (& git -C $repository show "${Baseline}:${sourcePath}") -join "`n"
$currentSource = Get-Content -Raw (Join-Path $repository $sourcePath)

function Read-QueryBlock($source, $pattern) {
    $match = [regex]::Match($source, $pattern, [System.Text.RegularExpressions.RegexOptions]::Singleline)
    if (!$match.Success) { throw 'Expected CreatorHub analytics query block was not found.' }
    $match.Groups[1].Value.Trim()
}

function Read-CollectionPrefix($source) {
    if ($source -match 'String PAYMENT_EVIDENCE =') {
        $memberships = Read-QueryBlock $source 'String MEMBERSHIPS = """(.*?)"""'
        $predicate = Read-QueryBlock $source 'String OWNED_MEMBERSHIPS = MEMBERSHIPS \+ "(.*?)";'
        $facts = Read-QueryBlock $source 'String PAYMENT_EVIDENCE = """(.*?)"""'
        $creator = Read-QueryBlock $source 'String COLLECTIONS = PAYMENT_EVIDENCE.formatted\(OWNED_MEMBERSHIPS\) \+ """(.*?)"""'
        return "$($facts.Replace('%s', "$memberships $predicate")) $creator"
    }
    $owned = Read-QueryBlock $source 'String OWNED_MEMBERSHIPS = """(.*?)"""'
    (Read-QueryBlock $source 'String COLLECTIONS = """(.*?)"""').Replace('%s', $owned)
}

function Bind-Statement($query) {
    $bindings = [ordered]@{
        creator = "md5('perf-creator-1')::uuid"
        platform = "'acct_PerfSynthetic'"
        lower = "(date_trunc('day',now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' - interval '29 days')"
        upper = "(date_trunc('day',now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' + interval '1 day')"
        at = 'now()'
        zone = "'UTC'"
        startDate = "((now() AT TIME ZONE 'UTC')::date - 29)"
        bucketDays = '1'
    }
    foreach ($parameter in $bindings.Keys) {
        $query = $query.Replace(":$parameter", $bindings[$parameter])
    }
    $query
}

$baselinePrefix = Read-CollectionPrefix $baselineSource
$baselineTotals = Read-QueryBlock $baselineSource 'List<CollectionTotal> collections.*?bindings\(COLLECTIONS \+ """(.*?)"""'
$baselineAvailability = Read-QueryBlock $baselineSource 'boolean incompleteCollections.*?bindings\(COLLECTIONS \+ """(.*?)"""'
$currentPrefix = Read-CollectionPrefix $currentSource
$currentTotals = Read-QueryBlock $currentSource 'CollectionSnapshot collections.*?bindings\(COLLECTIONS \+ """(.*?)"""'

$totals = Bind-Statement "$baselinePrefix $baselineTotals"
$availability = Bind-Statement "$baselinePrefix $baselineAvailability"
$combined = Bind-Statement "$currentPrefix $currentTotals"
$queries = @'
\set ON_ERROR_STOP on
\pset pager off
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
DO $$ BEGIN
    IF current_database() <> 'creatorhub_perf' THEN RAISE EXCEPTION 'Isolated benchmark database required'; END IF;
END $$;
'@
$plan = @($queries, '\o /dev/null', "$totals;", "$availability;", "$combined;", '\o')
for ($run = 1; $run -le 3; $run++) {
    $plan += "\echo Analytics collections: baseline $run"
    $plan += "EXPLAIN (ANALYZE, BUFFERS) $totals;"
    $plan += "\echo Analytics availability: baseline $run"
    $plan += "EXPLAIN (ANALYZE, BUFFERS) $availability;"
    $plan += "\echo Analytics collections and availability: current $run"
    $plan += "EXPLAIN (ANALYZE, BUFFERS) $combined;"
}
$plan += 'ROLLBACK;'

($plan -join "`n") | docker exec -i creatorhub-perf-postgres-1 psql -X -U creatorhub -d creatorhub_perf
