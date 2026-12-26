<#
.SYNOPSIS
  Build a signed public release and publish it to GitHub Releases, so apps on that update channel offer it.

.EXAMPLE
  .\scripts\publish.ps1 -VersionName 0.4 -Notes "Photo logging"

Needs the release signing key (docs/ANDROID.md) and the GitHub CLI signed in with access to the repository
(default: the repository of this checkout, so a fork publishes to its own channel). It raises versionCode by one,
runs the unit tests, builds the APK without any server address, verifies the signature, checks the APK for private
data and creates the release with the APK and latest.json. It does not commit: commit the version bump.
#>
param(
    [Parameter(Mandatory)][string]$VersionName,
    [Parameter(Mandatory)][string]$Notes,
    [string]$Repo,
    [string]$ToolsDir = (Join-Path $HOME 'android-dev'),
    [string]$SigningProps = (Join-Path $HOME 'android-dev\keys\platelog-signing.properties'),
    [switch]$NoUpload
)

$ErrorActionPreference = 'Stop'
$androidDir = Split-Path -Parent $PSScriptRoot
$gradleFile = Join-Path $androidDir 'app\build.gradle.kts'

if ($VersionName -notmatch '^[0-9]+(\.[0-9]+){1,2}$') { throw "VersionName must look like 1.2 or 1.2.3" }
if (-not (Test-Path $SigningProps)) { throw "Signing properties not found: $SigningProps" }
if (-not $NoUpload -and -not $Repo) {
    $Repo = gh repo view --json nameWithOwner --jq .nameWithOwner
    if ($LASTEXITCODE -ne 0) { throw 'Could not tell which GitHub repository to publish to; pass -Repo owner/name.' }
}

$env:JAVA_HOME = Join-Path $ToolsDir 'jdk17'
$env:ANDROID_HOME = Join-Path $ToolsDir 'sdk'
$env:PLATELOG_SIGNING = $SigningProps

# 1. Raise the version.
$text = Get-Content $gradleFile -Raw
if ($text -notmatch 'versionCode = (\d+)') { throw 'versionCode not found in app/build.gradle.kts' }
$oldCode = [int]$Matches[1]
$newCode = $oldCode + 1
$text = $text -replace 'versionCode = \d+', "versionCode = $newCode" -replace 'versionName = "[^"]*"', "versionName = `"$VersionName`""
$utf8 = New-Object System.Text.UTF8Encoding($false)   # no byte-order mark (Windows PowerShell adds one with -Encoding utf8)
[IO.File]::WriteAllText($gradleFile, $text, $utf8)
Write-Host "Version $oldCode -> $newCode ($VersionName)"

# 2. Test and build.
Push-Location $androidDir
try {
    # Gradle writes harmless warnings to stderr (for example about the Kotlin daemon); only its exit code matters.
    $ErrorActionPreference = 'Continue'
    & .\gradlew.bat testDebugUnitTest assembleRelease -PplatelogServerUrl= --no-daemon --console=plain 2>&1 | Out-Host
    $gradleExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($gradleExit -ne 0) { throw 'Gradle failed; the version bump in app/build.gradle.kts is still in place.' }
} finally { Pop-Location }

$apk = Join-Path $androidDir 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $apk)) { throw 'The release APK was not produced (is the signing key configured?).' }

# 3. Check that it is really signed.
$apksigner = Get-ChildItem (Join-Path $env:ANDROID_HOME 'build-tools') -Recurse -Filter apksigner.bat | Sort-Object FullName | Select-Object -Last 1
& $apksigner.FullName verify --print-certs $apk | Select-String 'certificate SHA-256 digest'
if ($LASTEXITCODE -ne 0) { throw 'apksigner could not verify the APK.' }

# 4. Nothing private may go out.
& (Join-Path $PSScriptRoot 'check-apk.ps1') -Apk $apk -SigningProps $SigningProps
if ($LASTEXITCODE -ne 0) { throw 'The APK holds private data; not published.' }

# 5. Stage the two files.
$stage = Join-Path $env:TEMP "kalculator-release-$newCode"
Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory $stage | Out-Null
$staged = Join-Path $stage 'kalculator.apk'
Copy-Item $apk $staged
$latest = @{
    version_code = $newCode; version_name = $VersionName; notes = $Notes
    size = (Get-Item $staged).Length; sha256 = (Get-FileHash $staged -Algorithm SHA256).Hash.ToLower()
} | ConvertTo-Json
[IO.File]::WriteAllText((Join-Path $stage 'latest.json'), $latest, $utf8)
Write-Host "Staged in $stage"

if ($NoUpload) { Write-Host 'Not uploading (-NoUpload).'; return }

# 6. One release with both files; the app always reads the newest release.
gh release create "v$VersionName" $staged (Join-Path $stage 'latest.json') --repo $Repo --title "Kalculator $VersionName" --notes $Notes --latest
if ($LASTEXITCODE -ne 0) { throw 'Creating the GitHub release failed.' }
Write-Host "Published $VersionName ($newCode) to $Repo. Apps on that channel see it at their next check."
Write-Host 'Remember to commit the version bump in app/build.gradle.kts.'
