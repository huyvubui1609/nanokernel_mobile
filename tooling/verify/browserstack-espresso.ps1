# Runs the :app instrumented suite on BrowserStack App Automate (Espresso) and downloads the evidence.
# Needs BROWSERSTACK_USERNAME / BROWSERSTACK_ACCESS_KEY in the environment. They never go on a command line: curl reads them from stdin.
# Usage: ./tooling/verify/browserstack-espresso.ps1 [-Devices @("Google Pixel 9-16.0")] [-NetworkProfile no-network] [-Out verification-out/phase4]
param(
    [string[]]$Devices = @(
        "Samsung Galaxy S20-10.0",
        "Motorola Moto G71 5G-11.0",
        "Google Pixel 7-13.0",
        "Samsung Galaxy S24-14.0",
        "Google Pixel 9-16.0"
    ),
    [string]$NetworkProfile = "",
    [string]$Class = "",
    [string]$Out = "verification-out/phase4/browserstack",
    [switch]$SkipBuild,
    [string]$BuildId = ""   # only download the evidence of an existing build
)
$ErrorActionPreference = "Stop"
$Devices = @($Devices | ForEach-Object { $_ -split "," } | ForEach-Object { $_.Trim() } | Where-Object { $_ })  # powershell -File passes one string
if (-not $env:BROWSERSTACK_USERNAME -or -not $env:BROWSERSTACK_ACCESS_KEY) { throw "Set BROWSERSTACK_USERNAME and BROWSERSTACK_ACCESS_KEY" }
$auth = @{ Authorization = "Basic " + [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("$($env:BROWSERSTACK_USERNAME):$($env:BROWSERSTACK_ACCESS_KEY)")) }
$api = "https://api-cloud.browserstack.com/app-automate/espresso/v2"

if (-not $SkipBuild -and -not $BuildId) { & ./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --console=plain -q; if ($LASTEXITCODE) { throw "build failed" } }

# curl takes the credential as a config line on stdin (-K -), so it is not in the process arguments that process
# listings and command-line audit logs record. -L without --location-trusted never forwards it to a redirect target.
$curlAuth = 'user = "' + ("$($env:BROWSERSTACK_USERNAME):$($env:BROWSERSTACK_ACCESS_KEY)" -replace '([\\"])', '\$1') + '"'
function Invoke-Curl { $curlAuth | & curl.exe -s -K - @args }
function Save-Url($url, $file) { Invoke-Curl -L -o $file $url }

function Upload($path, $endpoint) {
    $json = Invoke-Curl -X POST "$api/$endpoint" -F "file=@$path"
    $r = $json | ConvertFrom-Json
    if (-not ($r.app_url -or $r.test_suite_url)) { throw "upload failed: $json" }
    if ($r.app_url) { $r.app_url } else { $r.test_suite_url }
}
if ($BuildId) { $id = $BuildId } else {
$app = Upload "app/build/outputs/apk/debug/app-debug.apk" "app"
$suite = Upload "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk" "test-suite"
Write-Host "app $app, suite $suite"

$body = @{
    app = $app; testSuite = $suite; devices = $Devices
    project = "nanokernel-mobile"; buildName = "phase4" + $(if ($NetworkProfile) { "-$NetworkProfile" } else { "" })
    deviceLogs = $true; video = $true; sessionData = $true
    gpsLocation = "10.8020,106.7350"   # near the demo's Thao Dien store
}
if ($NetworkProfile) { $body.networkProfile = $NetworkProfile }
if ($Class) { $body.class = @($Class) }
$build = Invoke-RestMethod -Method Post -Uri "$api/build" -Headers $auth -ContentType "application/json" -Body ($body | ConvertTo-Json -Depth 5)
if ($build.message -ne "Success") { throw "build start failed: $($build | ConvertTo-Json)" }
$id = $build.build_id
Write-Host "build $id"
}

do {
    Start-Sleep 30
    $status = Invoke-RestMethod -Uri "$api/builds/$id" -Headers $auth
    Write-Host "status $($status.status)"
} while ($status.status -in @("queued", "running"))

$dir = Join-Path $Out $id
New-Item -ItemType Directory -Force $dir | Out-Null
$status | ConvertTo-Json -Depth 10 | Set-Content (Join-Path $dir "build.json") -Encoding utf8
foreach ($device in $status.devices) {
    foreach ($session in $device.sessions) {
        $sdir = Join-Path $dir (($device.device + "-" + $device.os_version) -replace '[^A-Za-z0-9.-]', '_')
        New-Item -ItemType Directory -Force $sdir | Out-Null
        $detail = Invoke-RestMethod -Uri "$api/builds/$id/sessions/$($session.id)" -Headers $auth
        $detail | ConvertTo-Json -Depth 10 | Set-Content (Join-Path $sdir "session.json") -Encoding utf8
        $index = @()
        foreach ($tc in $detail.testcases.data) {
            foreach ($t in $tc.testcases) {
                $name = "$($tc.class)#$($t.name)" -replace '[^A-Za-z0-9#.-]', '_'
                # Every test's video URL serves the whole session recording; the #t=start,end fragment marks the test.
                if ($t.video) {
                    $index += "$name $($t.status) $($t.duration)s video $(($t.video -split '#')[1])"
                    $video = Join-Path $sdir "session.mp4"
                    if (-not (Test-Path $video)) { Save-Url (($t.video -split '#')[0]) $video }
                }
                if ($t.device_log) { Save-Url $t.device_log (Join-Path $sdir "$name.devicelog.txt") }
                if ($t.instrumentation_log) { Save-Url $t.instrumentation_log (Join-Path $sdir "$name.instrumentation.txt") }
            }
        }
        $index | Set-Content (Join-Path $sdir "tests.txt") -Encoding utf8
        $zip = Join-Path $sdir "session_data.zip"
        # sessionData: files the tests wrote to /sdcard/Download/assets/session_data (ShowcaseTest screenshots).
        Save-Url "$api/builds/$id/sessions/$($session.id)/assets" $zip
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $shots = Join-Path $sdir "screenshots"
        New-Item -ItemType Directory -Force $shots | Out-Null
        # BrowserStack sometimes has no session-data archive for a session; keep going so the other devices still download.
        try {
            foreach ($e in [IO.Compression.ZipFile]::OpenRead((Resolve-Path $zip)).Entries) {
                if ($e.Name) { [IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path (Resolve-Path $shots) $e.Name), $true) }
            }
        } catch { Write-Warning "no session data for $($device.device): $($_.Exception.InnerException.Message)" }
    }
}
Write-Host "evidence in $dir"
