param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[a-z0-9][a-z0-9-]*$')]
    [string]$Label,
    [ValidateRange(1, 25)]
    [int]$Samples = 8
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$output = Join-Path $repo ".local/phase20/$Label/resources"
New-Item -ItemType Directory -Force -Path $output | Out-Null
$containers = @('backend', 'frontend', 'postgres', 'storage', 'mailpit') |
    ForEach-Object { "creatorhub-perf-$_-1" }
$connectionSql = @'
SELECT application_name, state, count(*)
FROM pg_stat_activity
WHERE datname = 'creatorhub_perf' AND pid <> pg_backend_pid()
GROUP BY application_name, state
ORDER BY application_name, state
'@
Set-Content -LiteralPath "$output/postgres-connections.txt" -Value 'sample|application|state|connections'

$stats = for ($sample = 1; $sample -le $Samples; $sample++) {
    & docker stats --no-stream --format '{{json .}}' @containers |
        ConvertFrom-Json |
        Select-Object @{ Name = 'Sample'; Expression = { $sample } }, Name, CPUPerc, MemUsage, PIDs
    & docker exec creatorhub-perf-postgres-1 psql -X -At -U creatorhub -d creatorhub_perf -c $connectionSql |
        ForEach-Object { "$sample|$_" } |
        Add-Content -LiteralPath "$output/postgres-connections.txt"
}
$stats | Export-Csv -LiteralPath "$output/docker-stats.csv"
& docker inspect --format '{{.Name}} {{.Image}}' @containers |
    Set-Content -LiteralPath "$output/container-image-ids.txt"
& docker logs creatorhub-perf-backend-1 2>&1 |
    Select-String 'Started CreatorHubApplication|HikariPool-1 - Start completed|Pause Young|Pause Full' |
    ForEach-Object { $_.ToString() } |
    Set-Content -LiteralPath "$output/backend-startup.txt"
