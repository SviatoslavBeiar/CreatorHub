function Get-PerfHeaders {
    param([ValidateSet('owner', 'viewer', 'admin')][string]$Role)

    $origin = 'http://127.0.0.1:3500'
    $csrf = Invoke-RestMethod "$origin/api/v1/auth/csrf" -SessionVariable session -TimeoutSec 5
    $payload = @{
        email = "perf_${Role}@example.test"
        password = 'CreatorHubPerfLocal-20!'
    } | ConvertTo-Json -Compress
    $loginRequest = @{
        Uri = "$origin/api/v1/auth/login"
        WebSession = $session
        Method = 'Post'
        Headers = @{ Origin = $origin; 'X-XSRF-TOKEN' = $csrf.token }
        ContentType = 'application/json'
        Body = $payload
        TimeoutSec = 5
    }
    $login = Invoke-RestMethod @loginRequest
    if (!$login.accessToken) { throw "Synthetic login did not return a token for $Role." }
    @{ Authorization = "Bearer $($login.accessToken)" }
}
