<#
.SYNOPSIS
  Fails if an APK holds anything that must not be public. publish.ps1 runs it before every release.

The private values are read from this computer (server address, SSH login, user name, signing passwords), so
none of them is written in the repository.
#>
param(
    [Parameter(Mandatory)][string]$Apk,
    [string]$SigningProps = (Join-Path $HOME 'android-dev\keys\platelog-signing.properties')
)
$ErrorActionPreference = 'Stop'

$private = @($env:USERNAME)
$gradleProps = Join-Path $HOME '.gradle\gradle.properties'
if (Test-Path $gradleProps) {
    Get-Content $gradleProps | Where-Object { $_ -match '^\s*platelogServerUrl\s*=\s*https://([^/:\s]+)' } | ForEach-Object {
        $private += $Matches[1]
        $private += ($Matches[1] -split '\.', 2)[1]   # the network's domain
    }
}
$ssh = [Environment]::GetEnvironmentVariable('PLATELOG_SSH', 'User')
if (-not $ssh) { $ssh = $env:PLATELOG_SSH }
if ($ssh) { $private += $ssh; $private += ($ssh -split '@')[-1] }
if (Test-Path $SigningProps) {
    Get-Content $SigningProps | Where-Object { $_ -match '^\w*Password=(.+)$' } | ForEach-Object { $private += $Matches[1] }
}
$patterns = @($private | Where-Object { $_ -and $_.Length -ge 4 } | Sort-Object -Unique | ForEach-Object { [regex]::Escape($_) })
# Keys and tokens of any owner.
$patterns += 'AIza[0-9A-Za-z_-]{35}', 'AQ\.Ab[0-9A-Za-z_-]{30,}', 'gh[pousr]_[A-Za-z0-9]{30,}', 'sk-ant-[A-Za-z0-9_-]{20,}',
    '-----BEGIN [A-Z ]*PRIVATE KEY', '\b100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}\b', '[a-z0-9-]+\.ts\.net'
# The one placeholder address the app shows as a hint.
$allowed = @('your-host')
$regex = New-Object Text.RegularExpressions.Regex (($patterns -join '|'), 'IgnoreCase')

Add-Type -AssemblyName System.IO.Compression.FileSystem
$latin1 = [Text.Encoding]::GetEncoding(28591)
$zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path $Apk))
$found = @()
try {
    foreach ($entry in $zip.Entries) {
        $buffer = New-Object IO.MemoryStream
        $stream = $entry.Open(); $stream.CopyTo($buffer); $stream.Dispose()
        $bytes = $buffer.ToArray()
        foreach ($text in $latin1.GetString($bytes), [Text.Encoding]::Unicode.GetString($bytes)) {
            foreach ($m in $regex.Matches($text)) {
                if ($allowed -notcontains $m.Value) { $found += $entry.FullName }
            }
        }
    }
} finally { $zip.Dispose() }

if ($found) {
    # File names only: the matched values are private and must not end up in a log.
    Write-Host "PRIVATE DATA in: $(($found | Sort-Object -Unique) -join ', ')"
    exit 1
}
Write-Host "Checked $($regex.ToString().Split('|').Count) patterns: nothing private in $(Split-Path -Leaf $Apk)."
exit 0
