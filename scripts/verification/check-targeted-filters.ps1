param([Parameter(Mandatory)][string]$Out)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
Import-Module (Join-Path $PSScriptRoot 'VerificationCore.psm1') -Force
$policy=Get-Content -LiteralPath (Join-Path $PSScriptRoot 'stage-policy.json') -Raw|ConvertFrom-Json
$cases=[Collections.Generic.List[object]]::new()
function Check([string]$Name,[string]$Json,[string]$Mode,[string]$ErrorCode,[string[]]$Expected) {
    try {
        $actual=@(Resolve-TargetedFilters (ConvertFrom-Json $Json) $Mode $policy.targetedFilters)
        if($ErrorCode){throw 'EXPECTED_REFUSAL_MISSING'}
        if(($actual|ConvertTo-Json -Compress) -cne ($Expected|ConvertTo-Json -Compress)){throw 'FILTER_VALUES_CHANGED'}
        $cases.Add(@{name=$Name;status='passed';filters=$actual})
    } catch {
        if(-not $ErrorCode -or $_.Exception.Message -cne $ErrorCode){throw}
        $cases.Add(@{name=$Name;status='passed';refusal=$ErrorCode})
    }
}
Check 'legacy targeted unchanged' '{}' 'targeted' '' $policy.targetedFilters
Check 'legacy full unchanged' '{}' 'full' '' $policy.targetedFilters
Check 'two explicit values' '{"targetedFilters":["com.datacube.agent.config.*","com.datacube.config.WindowsModelSecretProtectorTest"]}' 'targeted' '' @('com.datacube.agent.config.*','com.datacube.config.WindowsModelSecretProtectorTest')
Check 'empty' '{"targetedFilters":[]}' 'targeted' 'TARGETED_FILTERS_COUNT' @()
Check 'null' '{"targetedFilters":null}' 'targeted' 'TARGETED_FILTERS_COUNT' @()
Check 'scalar' '{"targetedFilters":"com.datacube.Test"}' 'targeted' 'TARGETED_FILTERS_COUNT' @()
Check 'duplicate' '{"targetedFilters":["com.datacube.Test","com.datacube.Test"]}' 'targeted' 'TARGETED_FILTER_DUPLICATE' @()
Check 'option injection' '{"targetedFilters":["--scan"]}' 'targeted' 'TARGETED_FILTER_SYNTAX' @()
Check 'non-string' '{"targetedFilters":[4]}' 'targeted' 'TARGETED_FILTER_SYNTAX' @()
Check 'wrong mode' '{"targetedFilters":["com.datacube.Test"]}' 'full' 'TARGETED_FILTERS_MODE' @()
$many=@{targetedFilters=@(1..33|ForEach-Object {"com.datacube.Test$_"})}|ConvertTo-Json -Compress
Check 'too many' $many 'targeted' 'TARGETED_FILTERS_COUNT' @()
@{schema='targeted-filter-check/v1';cases=@($cases);passed=$cases.Count}|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $Out -Encoding utf8NoBOM
Write-Output "TARGETED_FILTER_CHECKS=$($cases.Count)"
