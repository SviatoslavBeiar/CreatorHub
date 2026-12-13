param(
    [Parameter(Mandatory)]
    [ValidateSet('baseline', 'optimized')]
    [string]$Version
)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/auth.ps1"
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$output = Join-Path $repo ".local/phase20/$Version"
New-Item -ItemType Directory -Force -Path $output | Out-Null
$origin = 'http://127.0.0.1:3500'
$creators = "$origin/api/v1/creators"
$baselineFile = Join-Path $repo '.local/phase20/baseline/contracts.json'
$baseline = if ($Version -eq 'optimized') {
    Get-Content -Raw -LiteralPath $baselineFile | ConvertFrom-Json -AsHashtable
}
$endDate = if ($baseline -and $baseline['report-end']) {
    [datetime]::ParseExact($baseline['report-end'], 'yyyy-MM-dd', [Globalization.CultureInfo]::InvariantCulture)
} elseif ($baseline) {
    (Get-Item -LiteralPath $baselineFile).LastWriteTimeUtc.Date
} else {
    [datetime]::UtcNow.Date
}
$reportEnd = $endDate.ToString('yyyy-MM-dd')
$reportStart = $endDate.AddDays(-29).ToString('yyyy-MM-dd')
$range = "start=$reportStart&end=$reportEnd&timezone=UTC"
$category = (Invoke-RestMethod "$creators/categories" -TimeoutSec 5)[0].slug
$checks = [ordered]@{
    followers = 'sort=followers&size=20'
    'followers-page-2' = 'sort=followers&size=20&page=1'
    'followers-filtered' = "sort=followers&size=8&category=$category&q=perf-creator"
    'followers-selective' = 'sort=followers&q=perf-creator-0001'
    'followers-empty' = 'sort=followers&q=perf-creator-missing'
    recent = 'sort=recent&size=20'
    name = 'sort=name&size=20'
}

function Get-Digest([string]$Content) {
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($Content)))
}

$result = [ordered]@{}
foreach ($key in $checks.Keys) {
    $response = Invoke-WebRequest "${creators}?$($checks[$key])" -TimeoutSec 5
    $result[$key] = Get-Digest $response.Content
}
$headers = Get-PerfHeaders owner
$analytics = "$creators/me/analytics"
$report = Invoke-RestMethod "$analytics/overview?$range" -Headers $headers -TimeoutSec 5
$pln = $report.revenue | Where-Object currency -eq 'PLN'
if ($report.financialHistoryStatus -ne 'CURRENT' -or $pln.grossMinor -ne '3402500' -or
    $pln.platformFeesMinor -ne '340250' -or $pln.afterPlatformFeesMinor -ne '3062250' -or
    $pln.payments -ne 680 -or $pln.renewals -ne 510 -or $report.members.newPaidMembers -ne 170) {
    throw 'The analytics overview differs from the independent synthetic PLN totals.'
}
foreach ($kind in 'revenue', 'tiers', 'content') {
    $export = Invoke-WebRequest "$analytics/export?$range&report=$kind" -Headers $headers -TimeoutSec 5
    $result["csv-$kind"] = Get-Digest $export.Content
    if ($kind -eq 'revenue') {
        $rows = $export.Content | ConvertFrom-Csv | Where-Object currency -eq 'PLN'
        if (($rows | Measure-Object gross_minor -Sum).Sum -ne 3402500 -or
            ($rows | Measure-Object payments -Sum).Sum -ne 680) {
            throw 'The revenue CSV differs from the independent synthetic PLN totals.'
        }
    }
}

if ($Version -eq 'optimized') {
    foreach ($key in $result.Keys) {
        if ($baseline[$key] -ne $result[$key]) { throw "Response bytes changed for $key." }
    }
}
$result['report-end'] = $reportEnd
$result | ConvertTo-Json | Set-Content -LiteralPath "$output/contracts.json"
Write-Output "Verified seven discovery inputs, three CSVs and independent PLN analytics totals on $Version."
