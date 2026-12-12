param(
    [Parameter(Mandatory)][string]$EnvironmentFile,
    [Parameter(Mandatory)][ValidatePattern('^creatorhub-e2e-[a-z0-9][a-z0-9-]*$')][string]$Project,
    [switch]$Checkout,
    [ValidatePattern('^[a-z-]+\.spec\.cjs$')][string[]]$TestFiles
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$local = (Resolve-Path (Join-Path $root '.local')).Path
$environmentPath = (Resolve-Path -LiteralPath $EnvironmentFile).Path
if ((Split-Path $environmentPath -Parent) -ne $local -or
    (Split-Path $environmentPath -Leaf) -eq 'runtime.env') {
    throw 'Choose an isolated Compose environment file directly inside .local.'
}
if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to the Java 25 JDK.' }

function Read-Vars([string]$path) {
    $values = @{}
    foreach ($line in Get-Content -LiteralPath $path) {
        if ($line -match '^\s*([A-Z][A-Z0-9_]*)=(.*)$') {
            $values[$Matches[1]] = $Matches[2].Trim().Trim('"').Trim("'")
        }
    }
    return $values
}

function Await-Health([string]$url) {
    foreach ($attempt in 1..60) {
        try {
            if ((Invoke-RestMethod -Uri $url -TimeoutSec 2).status -eq 'UP') { return }
        } catch {
            Start-Sleep -Seconds 1
        }
    }
    throw "Readiness timed out for $url. See backend/target/stripe-browser-*.log."
}

$values = Read-Vars $environmentPath
$required = @{POSTGRES_PORT = '55432'; MAILPIT_WEB_PORT = '8325'
    CREATORHUB_MEDIA_PORT = '19000'; FRONTEND_PORT = '3300'; BACKEND_PORT = '8380'}
foreach ($key in $required.Keys) {
    if ($values[$key] -ne $required[$key]) { throw "Set isolated test port $key to $($required[$key])." }
    Set-Item "Env:$key" $required[$key]
}
$smtpPort = 0
if (![int]::TryParse($values.MAILPIT_SMTP_PORT, [ref]$smtpPort) -or $smtpPort -lt 1026 -or $smtpPort -gt 65535 -or
    [string]$smtpPort -in $required.Values -or $smtpPort -eq 8489) {
    throw 'Set MAILPIT_SMTP_PORT to an available high port reserved for the isolated harness.'
}
$env:MAILPIT_SMTP_PORT = [string]$smtpPort
if (!$values.POSTGRES_PASSWORD) { throw 'Set a dedicated PostgreSQL password in the isolated environment file.' }
if ($values.CREATORHUB_MEDIA_ENV_FILE -notmatch '^\.local[/\\][A-Za-z0-9-]+\.env$' -or
    $values.CREATORHUB_MEDIA_ENV_FILE -match '[/\\]media\.env$' -or
    $values.AUTH_KEY_DIRECTORY -notmatch '^\.?[/\\]?\.local[/\\][A-Za-z0-9-]+-keys$') {
    throw 'Set dedicated local object-storage credentials and an isolated JWT keys directory.'
}

$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
$env:Path = "$(Join-Path $env:JAVA_HOME 'bin');$env:Path"
$db = if ($values.POSTGRES_DB) { $values.POSTGRES_DB } else { 'creatorhub' }
$dbUser = if ($values.POSTGRES_USER) { $values.POSTGRES_USER } else { 'creatorhub' }
if ($db -notmatch '^[A-Za-z0-9_]+$') { throw 'Use an alphanumeric isolated PostgreSQL database name.' }
$env:POSTGRES_DB = $db
$env:POSTGRES_USER = $dbUser
$env:POSTGRES_PASSWORD = $values.POSTGRES_PASSWORD
$env:CREATORHUB_MEDIA_ENV_FILE = $values.CREATORHUB_MEDIA_ENV_FILE
$env:AUTH_KEY_DIRECTORY = $values.AUTH_KEY_DIRECTORY
$env:CREATORHUB_MEDIA_BUCKET = if ($values.CREATORHUB_MEDIA_BUCKET) { $values.CREATORHUB_MEDIA_BUCKET } else { 'creatorhub-profile-media' }
$env:STRIPE_ENABLED = 'false'
$backend = $null
$frontend = $null
$infrastructureStarted = $false

Push-Location $root
try {
    $compose = @('compose', '--env-file', $environmentPath, '-p', $Project)
    if (docker @compose ps --services --status running) { throw 'Choose a fresh isolated project name.' }
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the isolated Compose project.' }

    $backendDirectory = Join-Path $root 'backend'
    $deps = Join-Path $backendDirectory 'target/stripe-browser-classpath.txt'
    Push-Location $backendDirectory
    try {
        .\mvnw.cmd --batch-mode test-compile dependency:build-classpath "-Dmdep.outputFile=$deps" '-DincludeScope=test'
        if ($LASTEXITCODE -ne 0) { throw 'Could not compile the test-only Stripe harness.' }
    } finally { Pop-Location }

    docker @compose build backend
    if ($LASTEXITCODE -ne 0) { throw 'Could not build the isolated administrator bootstrap image.' }
    $infrastructureStarted = $true
    docker @compose up -d --wait postgres mailpit storage
    if ($LASTEXITCODE -ne 0) { throw 'Could not start the isolated test infrastructure.' }

    $storage = Read-Vars $values.CREATORHUB_MEDIA_ENV_FILE
    $env:AWS_ACCESS_KEY_ID = $storage.AWS_ACCESS_KEY_ID
    $env:AWS_SECRET_ACCESS_KEY = $storage.AWS_SECRET_ACCESS_KEY
    $env:SPRING_DATASOURCE_URL = "jdbc:postgresql://127.0.0.1:55432/$db"
    $env:SPRING_DATASOURCE_USERNAME = $dbUser
    $env:SPRING_DATASOURCE_PASSWORD = $values.POSTGRES_PASSWORD
    $env:SPRING_PROFILES_ACTIVE = 'dev'
    $env:SERVER_ADDRESS = '127.0.0.1'
    $env:SERVER_PORT = '8380'
    $keys = (Resolve-Path -LiteralPath $values.AUTH_KEY_DIRECTORY).Path.Replace('\', '/')
    $env:CREATORHUB_AUTH_PRIVATE_KEY = "file:$keys/private.pem"
    $env:CREATORHUB_AUTH_PUBLIC_KEY = "file:$keys/public.pem"
    $env:CREATORHUB_AUTH_FRONTEND_URL = 'http://127.0.0.1:3300'
    $env:CREATORHUB_MEDIA_ENDPOINT = 'http://127.0.0.1:19000'
    $env:SPRING_MAIL_HOST = '127.0.0.1'
    $env:SPRING_MAIL_PORT = [string]$smtpPort
    $env:API_PROXY_TARGET = 'http://127.0.0.1:8380'
    $env:STRIPE_ENABLED = 'true'
    $env:STRIPE_MODE = 'sandbox'
    $env:STRIPE_PLATFORM_ACCOUNT_ID = 'acct_BrowserPlatform'
    $env:STRIPE_PLATFORM_COUNTRY = 'PL'
    $env:STRIPE_SUPPORTED_COUNTRIES = 'PL'
    $env:STRIPE_CONNECT_RETURN_URL = "$env:CREATORHUB_AUTH_FRONTEND_URL/studio/monetization/return"
    $env:STRIPE_CONNECT_REFRESH_URL = "$env:CREATORHUB_AUTH_FRONTEND_URL/studio/monetization/refresh"
    $env:STRIPE_CONNECT_REFRESH_INTERVAL = '1ms'
    $env:STRIPE_SECRET_KEY = 'sk_test_' + [guid]::NewGuid().ToString('N')
    $env:STRIPE_CONNECT_WEBHOOK_SECRET = 'whsec_' + [guid]::NewGuid().ToString('N')
    $env:STRIPE_CHECKOUT_ENABLED = if ($Checkout) { 'true' } else { 'false' }
    if ($Checkout) {
        $env:STRIPE_PLATFORM_WEBHOOK_SECRET = 'whsec_' + [guid]::NewGuid().ToString('N')
    } else {
        Remove-Item Env:STRIPE_PLATFORM_WEBHOOK_SECRET -ErrorAction SilentlyContinue
    }
    $env:CREATORHUB_E2E_STRIPE_CONTROL_TOKEN = [guid]::NewGuid().ToString('N')
    $env:CREATORHUB_E2E_BOOTSTRAP_PROJECT = $Project
    $env:CREATORHUB_E2E_ENV_FILE = $environmentPath
    $env:CREATORHUB_E2E_URL = 'http://127.0.0.1:3300'
    $env:CREATORHUB_E2E_MAILPIT = 'http://127.0.0.1:8325'

    $classpath = ('target/classes;target/test-classes;' + (Get-Content -LiteralPath $deps -Raw).Trim()).Replace('\', '/')
    $argsFile = Join-Path $backendDirectory 'target/stripe-browser.args'
    Set-Content -LiteralPath $argsFile -Encoding ascii -Value @(
        '-classpath', ('"' + $classpath + '"'), 'com.creatorhub.billing.StripeBrowserHarness'
    )
    $backend = Start-Process -FilePath $java -ArgumentList ('"@' + $argsFile + '"') -WorkingDirectory $backendDirectory `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput 'backend/target/stripe-browser-backend.log' `
        -RedirectStandardError 'backend/target/stripe-browser-backend-error.log'
    Await-Health 'http://127.0.0.1:8380/api/health'

    $node = (Get-Command node.exe).Source
    $frontend = Start-Process -FilePath $node -WorkingDirectory (Join-Path $root 'frontend') -WindowStyle Hidden `
        -PassThru -ArgumentList 'node_modules/vite/bin/vite.js --host 127.0.0.1 --port 3300 --strictPort' `
        -RedirectStandardOutput 'backend/target/stripe-browser-frontend.log' `
        -RedirectStandardError 'backend/target/stripe-browser-frontend-error.log'
    Await-Health 'http://127.0.0.1:3300/api/health'

    if ($TestFiles) { npm.cmd --prefix e2e test -- @TestFiles }
    elseif ($Checkout) { npm.cmd --prefix e2e test -- checkout.spec.cjs }
    else { npm.cmd --prefix e2e test }
    if ($LASTEXITCODE -ne 0) { throw 'The isolated browser suite failed.' }
} finally {
    foreach ($process in @($frontend, $backend)) {
        if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id }
    }
    if ($infrastructureStarted) { docker @compose stop postgres mailpit storage }
    Pop-Location
}
