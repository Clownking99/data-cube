# Offline checks. The only native child is PowerShell returning a test exit code.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. "$PSScriptRoot/ReleaseDefender.ps1"

function Assert-Blocked([string]$Label, [scriptblock]$Action, [string]$Reason) {
    try { & $Action }
    catch {
        if ($_.Exception.Message -notmatch $Reason) { throw }
        Write-Host "PASS blocked: $Label"
        return
    }
    throw "Expected the release to be blocked: $Label"
}

foreach ($exitCode in 2, 5) {
    Assert-Blocked "native exit $exitCode" {
        Invoke-DefenderCommand (Join-Path $PSHOME 'pwsh.exe') @('-NoProfile', '-NonInteractive', '-Command', "exit $exitCode")
    } "exit $exitCode"
}

$root = [IO.Directory]::CreateTempSubdirectory('DataCube Defender ').FullName
$tag = 'v1.2.3'
$installer = Join-Path $root "DataCube-$tag-win64-setup.exe"
$portable = Join-Path $root "DataCube-$tag-win64-portable.zip"
$launcher = Join-Path $root 'DataCube.exe'
$files = @($installer, $portable, $launcher)
try {
    foreach ($file in $files) { Set-Content -LiteralPath $file -Value "test fixture $file" }
    $statusFixture = [pscustomobject]@{
        AMEngineVersion = '1.2.3.4'
        AntivirusSignatureVersion = '2.3.4.5'
        AntivirusSignatureLastUpdated = [DateTime]::UtcNow
    }
    $calls = [Collections.Generic.List[string]]::new()
    $scenario = 'clean'
    function Get-ReleaseDefenderBinary { 'mock' }
    function Get-ReleaseDefenderStatus { $statusFixture }
    function Invoke-DefenderCommand([string]$Scanner, [string[]]$Arguments) {
        if ($Scanner -ne 'mock') { throw 'Unexpected scanner' }
        if ($Arguments[0] -eq '-SignatureUpdate') {
            if ($scenario -eq 'update') { throw 'Update failed' }
            $calls.Add($Arguments -join ' ')
            return
        }
        $path = $Arguments[4]
        if (($Arguments -join ' ') -ne "-Scan -ScanType 3 -File $path -DisableRemediation") {
            throw 'Expected the archive-inclusive, report-only custom scan'
        }
        $calls.Add($path)
        if ($scenario -eq 'empty') { return }
        'Scan starting...'
        'Scan finished.'
        switch ($scenario) {
            'skipped' { "Scanning $path was skipped."; return }
            'detected' { "Scanning $path found 1 threats."; return }
            'wrong-target' { 'Scanning another-file found no threats.'; return }
            'mixed' { 'Scan was skipped.' }
            'change' { if ($path -eq $root) { Add-Content -LiteralPath $installer -Value 'changed' } }
        }
        "Scanning $path found no threats."
    }

    function Invoke-Fixture { Invoke-ReleaseDefender -Tag $tag -Root $root -Image $root }
    $receipt = Invoke-Fixture
    if (($calls -join '|') -ne ((@('-SignatureUpdate -MMPC') + $files + $root) -join '|')) {
        throw "Unexpected update or scan order: $calls"
    }
    Assert-ReleaseDigests $tag $root $receipt.SetupHash $receipt.PortableHash
    Write-Host 'PASS verified all four targets and both upload hashes'
    foreach ($scenario in 'skipped', 'detected', 'empty', 'mixed', 'wrong-target') {
        Assert-Blocked "zero exit, $scenario" { Invoke-Fixture } 'ambiguous'
    }
    $scenario = 'update'
    Assert-Blocked 'failed update' { Invoke-Fixture } 'Update failed'
    $scenario = 'clean'
    $statusFixture.AntivirusSignatureLastUpdated = [DateTime]::UtcNow.AddDays(-2)
    Assert-Blocked 'stale definitions' { Invoke-Fixture } 'stale'
    $statusFixture.AntivirusSignatureLastUpdated = [DateTime]::UtcNow
    $scenario = 'change'
    Assert-Blocked 'installer changed during scan' { Invoke-Fixture } 'changed'
    $changed = Get-ReleaseDigests $tag $root
    Add-Content -LiteralPath $portable -Value 'changed'
    Assert-Blocked 'ZIP changed before upload' {
        Assert-ReleaseDigests $tag $root $changed['setup.exe'] $changed['portable.zip']
    } 'changed'
    Assert-Blocked 'missing scan receipt' { Assert-ReleaseDigests $tag $root '' '' } 'missing'
    Assert-Blocked 'invalid version' { Get-ReleaseDigests '../other' $root } 'Invalid'
    Clear-Content -LiteralPath $installer
    Assert-Blocked 'empty setup' { Get-ReleaseDigests $tag $root } 'empty'
    Remove-Item -LiteralPath $installer
    Assert-Blocked 'missing setup' { Get-ReleaseDigests $tag $root } 'path|exist|find'
} finally {
    foreach ($file in $files) {
        if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file }
    }
    [IO.Directory]::Delete($root, $false)
}
exit 0
