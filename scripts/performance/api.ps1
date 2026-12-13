param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[a-z0-9][a-z0-9-]*$')]
    [string]$Label,
    [ValidateRange(1, 5)]
    [int]$Repetitions = 3,
    [ValidateRange(2, 20)]
    [int]$Seconds = 6,
    [string[]]$Only
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
. "$PSScriptRoot/auth.ps1"
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Push-Location $repo
try {
    $origin = 'http://127.0.0.1:3500'
    $base = '/api/v1'
    $creator = "$base/creators/perf-creator-0001"
    $post = "$creator/posts/perf-post-0001"
    $owner = "$base/creators/me/analytics"
    $viewer = "$base/users/me"
    $output = ".local/phase20/$Label/api"
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    $database = @('exec', 'creatorhub-perf-postgres-1', 'psql', '-X', '-q', '-v', 'ON_ERROR_STOP=1',
        '-U', 'creatorhub', '-d', 'creatorhub_perf')
    if ((& docker @database -Atc 'SELECT current_database()') -ne 'creatorhub_perf') {
        throw 'The benchmark PostgreSQL database was not found.'
    }

    $postId = (Invoke-RestMethod "$origin$post" -TimeoutSec 5).id
    $discussion = "$base/posts/$postId/comments"
    $thread = Invoke-RestMethod "$origin${discussion}?size=20" -TimeoutSec 5
    $root = $thread.items | Where-Object { $_.replyCount -gt 0 } | Select-Object -First 1
    if (!$root.id) { throw 'The synthetic discussion has no replies to measure.' }

    $cases = [ordered]@{
        'discovery-followers' = @("$base/creators?sort=followers&size=20", '')
        'discovery-recent' = @("$base/creators?sort=recent&size=20", '')
        'storefront' = @($creator, '')
        'creator-posts' = @("$creator/posts?size=20", '')
        'tiers' = @("$creator/tiers", '')
        'post-detail' = @($post, '')
        'comments' = @("${discussion}?size=20", '')
        'replies' = @("$discussion/$($root.id)/replies?size=20", '')
        'feed' = @("$base/feed/following?size=20", 'viewer')
        'saved' = @("$viewer/bookmarks?size=20", 'viewer')
        'notifications' = @("$viewer/notifications?size=20", 'viewer')
        'subscriber-history' = @("$viewer/memberships?size=20", 'viewer')
        'payment-history' = @("$viewer/payments?size=20", 'viewer')
        'analytics-overview' = @("$owner/overview?days=30&timezone=UTC", 'owner')
        'analytics-export' = @("$owner/export?days=30&timezone=UTC&report=revenue", 'owner')
        'admin-users' = @("$base/admin/users?size=20", 'admin')
    }
    $names = if ($Only) { $Only } else { @($cases.Keys) }
    $sessions = @{}
    foreach ($name in $names) {
        if (!$cases.Contains($name)) { throw "Unknown workload: $name" }
        $role = $cases[$name][1]
        if ($role -and !$sessions.ContainsKey($role)) {
            $sessions[$role] = Get-PerfHeaders $role
        }
    }

    if ($names -contains 'discovery-followers') {
        $env:PERF_API_PATH = $cases['discovery-followers'][0]
        $env:PERF_BEARER = $null
        $env:PERF_DURATION = '12s'
        & k6 run --quiet scripts/performance/api.js *> "$output/warmup.log"
    }
    $sql = @'
SELECT calls, round(total_exec_time::numeric, 4) AS execution_ms,
  regexp_replace(query, '[[:space:]]+', ' ', 'g') AS query
FROM pg_stat_statements
WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
  AND query !~* 'pg_stat_statements|^[[:space:]]*(with candidate as|begin|commit|rollback|set )'
ORDER BY total_exec_time DESC
'@
    $probes = 12
    foreach ($name in $names) {
        $path, $role = $cases[$name]
        $headers = if ($role) { $sessions[$role] } else { @{} }

        # Warm the endpoint before counting a fixed number of sequential requests.
        Invoke-WebRequest "$origin$path" -Headers $headers -TimeoutSec 5 | Out-Null
        & docker @database -Atc 'SELECT pg_stat_statements_reset()' | Out-Null
        for ($i = 0; $i -lt $probes; $i++) {
            $response = Invoke-WebRequest "$origin$path" -Headers $headers -TimeoutSec 5
        }
        $rows = & docker @database --csv -c $sql
        $rows | Set-Content -LiteralPath "$output/$name.sql.csv"
        $statements = $rows | ConvertFrom-Csv
        [pscustomobject]@{
            Requests = $probes
            QueryCount = ($statements | Measure-Object -Property calls -Sum).Sum
            DatabaseExecutionMs = ($statements | Measure-Object -Property execution_ms -Sum).Sum
            PayloadBytes = $response.RawContentLength
        } | ConvertTo-Json | Set-Content -LiteralPath "$output/$name.probe.json"

        $env:PERF_API_PATH = $path
        $env:PERF_BEARER = if ($role) { $headers.Authorization.Substring('Bearer '.Length) } else { $null }
        $env:PERF_DURATION = "${Seconds}s"
        for ($run = 1; $run -le $Repetitions; $run++) {
            Write-Output "Measuring $name ($run of $Repetitions)"
            $k6Args = @('run', '--quiet', '--summary-export', "$output/$name.$run.json", 'scripts/performance/api.js')
            & k6 @k6Args *> "$output/$name.$run.log"
        }
    }
}
finally {
    foreach ($name in 'PERF_API_PATH', 'PERF_BEARER', 'PERF_DURATION') {
        Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
    }
    Pop-Location
}
