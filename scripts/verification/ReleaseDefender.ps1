# Shared by the Windows release job and its offline contract tests (PowerShell 7).
# This file does not run a scan or change machine preferences when dot-sourced.

function Get-ReleaseDefenderStatus {
    $status = Get-CimInstance -Namespace 'root/Microsoft/Windows/Defender' -ClassName MSFT_MpComputerStatus -ErrorAction Stop
    if (-not $status.AMServiceEnabled -or -not $status.AntivirusEnabled) {
        throw 'Microsoft Defender Antivirus is unavailable on this runner.'
    }
    return $status
}

function Get-ReleaseDefenderBinary {
    $platform = Join-Path ([Environment]::GetFolderPath('CommonApplicationData')) 'Microsoft/Windows Defender/Platform'
    $program = Join-Path ([Environment]::GetFolderPath('ProgramFiles')) 'Windows Defender/MpCmdRun.exe'
    $version = (Get-ReleaseDefenderStatus).AMProductVersion
    $paths = @((Join-Path $platform "$version-0/MpCmdRun.exe"), (Join-Path $platform 'CurrentVersion/MpCmdRun.exe'), $program)
    foreach ($path in $paths) {
        if (Test-Path -LiteralPath $path -PathType Leaf) {
            $signature = Get-AuthenticodeSignature -LiteralPath $path -ErrorAction Stop
            if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch '^CN=Microsoft (Windows( Publisher)?|Corporation),') {
                throw "Untrusted Defender command-line tool at $path"
            }
            return $path
        }
    }
    throw 'Microsoft Defender MpCmdRun.exe was not found.'
}

function Invoke-DefenderCommand([string]$Scanner, [string[]]$Arguments) {
    $PSNativeCommandUseErrorActionPreference = $false
    $output = @(& $Scanner @Arguments 2>&1)
    $code = $LASTEXITCODE
    foreach ($line in $output) { Write-Host "Defender | $line" }
    if ($code -ne 0) { throw "Defender $($Arguments[0]) failed or reported a threat (exit $code)." }
    return $output
}

function Assert-DefenderIntelligence($Status) {
    if ([version]$Status.AMEngineVersion -le [version]'0.0.0.0' -or
        [version]$Status.AntivirusSignatureVersion -le [version]'0.0.0.0' -or
        -not $Status.AntivirusSignatureLastUpdated) {
        throw 'Missing Defender engine or security intelligence.'
    }
    $age = [DateTime]::UtcNow - $Status.AntivirusSignatureLastUpdated.ToUniversalTime()
    if ($age.TotalHours -gt 24 -or $age.TotalMinutes -lt -15) {
        throw "Defender security intelligence is stale or has an invalid timestamp ($age)."
    }
}

function Get-ReleaseDigests([string]$Tag, [string]$Root) {
    if ($Tag -cnotmatch '^v[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Invalid release tag.' }
    $digests = [ordered]@{}
    foreach ($suffix in 'setup.exe', 'portable.zip') {
        $name = "DataCube-$Tag-win64-$suffix"
        $file = Get-Item -LiteralPath (Join-Path $Root $name) -ErrorAction Stop
        if ($file.PSIsContainer -or $file.Length -eq 0 -or ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Missing, linked or empty release file: $name"
        }
        $digests[$suffix] = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256 -ErrorAction Stop).Hash
    }
    return $digests
}

function Assert-ReleaseDigests([string]$Tag, [string]$Root, [string]$SetupHash, [string]$PortableHash) {
    $current = Get-ReleaseDigests -Tag $Tag -Root $Root
    if ($current['setup.exe'] -ne $SetupHash -or $current['portable.zip'] -ne $PortableHash) {
        throw 'Release files changed after hashing or the Defender scan receipt is missing.'
    }
}

function Invoke-DefenderTarget([string]$Scanner, [string]$Target) {
    # A custom, report-only scan includes archives and ignores path exclusions. This is
    # scoped to this invocation. The hosted image may exclude entire runner volumes.
    $lines = @(Invoke-DefenderCommand $Scanner @('-Scan', '-ScanType', '3', '-File', $Target, '-DisableRemediation'))
    # MpCmdRun can also exit 0 for skipped or remediated files. Only accept the
    # positive, target-specific result from the English Windows runner.
    $result = @($lines | ForEach-Object { "$_".Trim() } | Where-Object { $_ })
    if ($result.Count -ne 3 -or $result[0] -ne 'Scan starting...' -or $result[1] -ne 'Scan finished.' -or
        $result[2] -ne "Scanning $Target found no threats.") {
        throw "Missing or ambiguous clean scan result for $Target"
    }
}

function Invoke-ReleaseDefender([string]$Tag, [string]$Root, [string]$Image) {
    $ErrorActionPreference = 'Stop'
    $digests = Get-ReleaseDigests -Tag $Tag -Root $Root
    $launcher = Get-Item -LiteralPath (Join-Path $Image 'DataCube.exe')
    if ($launcher.PSIsContainer -or $launcher.Length -eq 0) { throw 'Missing or empty application launcher.' }

    $scanner = Get-ReleaseDefenderBinary
    $null = Invoke-DefenderCommand $scanner @('-SignatureUpdate', '-MMPC')
    $status = Get-ReleaseDefenderStatus
    Assert-DefenderIntelligence $status
    $scanner = Get-ReleaseDefenderBinary
    Write-Host "Defender engine $($status.AMEngineVersion), intelligence $($status.AntivirusSignatureVersion) ($($status.AntivirusSignatureLastUpdated.ToUniversalTime().ToString('o')))"

    foreach ($suffix in $digests.Keys) {
        $file = Get-Item -LiteralPath (Join-Path $Root "DataCube-$Tag-win64-$suffix")
        Write-Host "SHA256 $($digests[$suffix])  $($file.Name)"
        Invoke-DefenderTarget $scanner $file.FullName
    }
    Invoke-DefenderTarget $scanner $launcher.FullName
    Invoke-DefenderTarget $scanner $launcher.DirectoryName
    Assert-ReleaseDigests $Tag $Root $digests['setup.exe'] $digests['portable.zip']
    return [pscustomobject]@{
        SetupHash = $digests['setup.exe']
        PortableHash = $digests['portable.zip']
        Engine = $status.AMEngineVersion
        Intelligence = $status.AntivirusSignatureVersion
    }
}
