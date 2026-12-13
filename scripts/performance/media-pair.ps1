param(
    [Parameter(Mandatory)]
    [ValidatePattern('^sha256:[0-9a-f]{64}$')]
    [string]$BaselineImage
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
Push-Location $repo
$compose = @('compose', '--env-file', '.local/phase20/compose.env', '-p', 'creatorhub-perf',
    '-f', 'compose.yaml', '-f', 'scripts/performance/compose.yaml')
$restart = @('up', '-d', '--no-deps', '--no-build', '--force-recreate', '--wait', '--wait-timeout', '60', 'backend')
$override = '.local/phase20/media-baseline.yaml'
try {
    $optimizedImage = & docker image inspect --format '{{.Id}}' creatorhub-perf-backend
    if ($optimizedImage -eq $BaselineImage) { throw 'Baseline and optimized image IDs must differ.' }
    & docker image tag $BaselineImage creatorhub-perf-backend:phase20-baseline
    @'
services:
  backend:
    image: creatorhub-perf-backend:phase20-baseline
'@ | Set-Content -LiteralPath $override

    foreach ($label in 'matched-optimized-1', 'matched-baseline', 'matched-optimized-2') {
        $files = if ($label -eq 'matched-baseline') { @('-f', $override) } else { @() }
        & docker @compose @files @restart
        $expectedImage = if ($label -eq 'matched-baseline') { $BaselineImage } else { $optimizedImage }
        $liveImage = & docker inspect --format '{{.Image}}' creatorhub-perf-backend-1
        if ($liveImage -ne $expectedImage) { throw "The benchmark backend is using the wrong image for $label." }
        Write-Output "$label $liveImage"
        $health = Invoke-RestMethod 'http://127.0.0.1:3500/api/health' -TimeoutSec 5
        if ($health.status -ne 'UP') { throw 'The benchmark frontend health check failed.' }
        & node scripts/performance/media.cjs "$label-warmup"
        & node scripts/performance/media.cjs $label
    }
}
finally {
    try {
        & docker @compose up -d --no-deps --no-build --wait --wait-timeout 60 backend
    } finally {
        Pop-Location
    }
}
