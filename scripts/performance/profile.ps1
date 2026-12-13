param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[a-z0-9][a-z0-9-]*$')]
    [string]$Label
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Push-Location $repo
$compose = @('compose', '--env-file', '.local/phase20/compose.env', '-p', 'creatorhub-perf',
    '-f', 'compose.yaml', '-f', 'scripts/performance/compose.yaml')
$output = ".local/phase20/$Label/jfr"
$workload = $null
try {
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    & docker @compose -f scripts/performance/jfr.yaml up -d --no-deps --wait --wait-timeout 60 backend
    $workload = Start-Job -ArgumentList $repo, $output -ScriptBlock {
        param($repo, $output)
        Set-Location -LiteralPath $repo
        $ErrorActionPreference = 'Stop'
        $PSNativeCommandUseErrorActionPreference = $true
        $env:PERF_API_PATH = '/api/v1/creators?sort=followers&size=20'
        $env:PERF_DURATION = '25s'
        $env:PERF_BEARER = $null
        & k6 run --quiet scripts/performance/api.js *> "$output/workload.log"
    }
    & "$PSScriptRoot/resources.ps1" -Label "$Label-loaded" -Samples 8
    Wait-Job -Job $workload -Timeout 45 | Out-Null
    if ($workload.State -ne 'Completed') { throw 'The JFR workload did not complete successfully.' }
    Receive-Job -Job $workload
    $running = & docker exec creatorhub-perf-backend-1 sh -c 'test -s /tmp/phase20.jfr && echo ready || echo recording'
    if ($running -ne 'ready') { Start-Sleep -Seconds 15 }
    & docker cp creatorhub-perf-backend-1:/tmp/phase20.jfr "$output/backend.jfr"
    & docker exec creatorhub-perf-backend-1 env -u JAVA_TOOL_OPTIONS jfr summary /tmp/phase20.jfr |
        Set-Content -LiteralPath "$output/summary.txt"
    & docker exec creatorhub-perf-backend-1 env -u JAVA_TOOL_OPTIONS jfr print --events jdk.GCHeapSummary,jdk.GarbageCollection /tmp/phase20.jfr |
        Set-Content -LiteralPath "$output/heap-and-gc.txt"
}
finally {
    try {
        if ($workload) { Remove-Job -Job $workload -Force }
        & docker @compose up -d --no-deps --wait --wait-timeout 60 backend
    }
    finally {
        Pop-Location
    }
}
