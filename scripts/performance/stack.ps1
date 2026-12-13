param(
    [ValidateSet('up', 'status', 'stop')]
    [string]$Action = 'up'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$previous = @{}
Push-Location $repo
try {
    $scratch = '.local/phase20'
    $envFile = "$scratch/compose.env"
    $compose = @('compose', '--env-file', $envFile, '-p', 'creatorhub-perf',
        '-f', 'compose.yaml', '-f', 'scripts/performance/compose.yaml')

    if ($Action -eq 'up') {
        New-Item -ItemType Directory -Force -Path $scratch | Out-Null
        $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java' } else { 'java' }
        & $java scripts/GenerateDevAuthKeys.java "$scratch/auth-keys"
        & $java scripts/GenerateDevMediaCredentials.java '.local/phase20-media.env'
        if (!(Test-Path -LiteralPath $envFile)) {
            $password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
            @"
POSTGRES_PASSWORD=$password
POSTGRES_DB=creatorhub_perf
FRONTEND_PORT=3500
BACKEND_PORT=8580
POSTGRES_PORT=57432
MAILPIT_WEB_PORT=8525
MAILPIT_SMTP_PORT=1525
CREATORHUB_MEDIA_PORT=39000
CREATORHUB_MEDIA_ENV_FILE=.local/phase20-media.env
AUTH_KEY_DIRECTORY=./.local/phase20/auth-keys
SPRING_PROFILES_ACTIVE=dev
CREATORHUB_AUTH_FRONTEND_URL=http://127.0.0.1:3500
STRIPE_ENABLED=false
STRIPE_PLATFORM_ACCOUNT_ID=acct_PerfSynthetic
STRIPE_CHECKOUT_ENABLED=false
STRIPE_RECONCILIATION_ENABLED=false
"@ | Set-Content -LiteralPath $envFile -Encoding ascii
        }

        # Compose gives inherited variables precedence over --env-file.
        foreach ($name in @(
            'POSTGRES_USER', 'POSTGRES_PASSWORD', 'POSTGRES_DB', 'FRONTEND_PORT', 'BACKEND_PORT',
            'POSTGRES_PORT', 'MAILPIT_WEB_PORT', 'MAILPIT_SMTP_PORT', 'CREATORHUB_MEDIA_PORT',
            'CREATORHUB_MEDIA_ENV_FILE', 'AUTH_KEY_DIRECTORY', 'CREATORHUB_BACKEND_USER',
            'CREATORHUB_MEDIA_BUCKET', 'SPRING_PROFILES_ACTIVE', 'SPRING_MAIL_HOST', 'SPRING_MAIL_PORT',
            'SPRING_MAIL_USERNAME', 'SPRING_MAIL_PASSWORD', 'CREATORHUB_SMTP_AUTH',
            'CREATORHUB_SMTP_STARTTLS', 'CREATORHUB_AUTH_FRONTEND_URL'
        ) + @(Get-ChildItem Env:STRIPE_* | Select-Object -ExpandProperty Name)) {
            $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
            Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
        }
        if ($IsLinux) {
            $env:CREATORHUB_BACKEND_USER = '{0}:{1}' -f (id -u), (id -g)
        }
        & docker @compose config --quiet
        $clock = [Diagnostics.Stopwatch]::StartNew()
        & docker @compose build
        $buildSeconds = $clock.Elapsed.TotalSeconds
        $clock.Restart()
        & docker @compose up -d --wait --wait-timeout 180
        $upSeconds = $clock.Elapsed.TotalSeconds
        & docker @compose exec -T postgres psql -v ON_ERROR_STOP=1 -U creatorhub -d creatorhub_perf -c 'CREATE EXTENSION IF NOT EXISTS pg_stat_statements'
        foreach ($port in 3500, 8580) {
            $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/health" -TimeoutSec 10
            if ($health.status -ne 'UP') { throw "Health check failed on port $port" }
        }
        [pscustomobject]@{ BuildSeconds = $buildSeconds; ComposeUpSeconds = $upSeconds } |
            ConvertTo-Json
    } elseif ($Action -eq 'status') {
        & docker @compose ps
    } else {
        & docker @compose stop
    }
}
finally {
    foreach ($name in $previous.Keys) {
        if ($null -eq $previous[$name]) {
            Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
        } else {
            [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
        }
    }
    Pop-Location
}
