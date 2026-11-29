[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$StandaloneFull,

    [Parameter(Mandatory)]
    [string]$Image,

    [string]$Jar = (Join-Path $PSScriptRoot '..\build\libs\qupath-ci-analysis-0.1.0.jar'),

    [switch]$Install
)

$ErrorActionPreference = 'Stop'
$standalone = (Resolve-Path -LiteralPath $StandaloneFull).Path
$jarPath = (Resolve-Path -LiteralPath $Jar).Path
$env:CI_ANALYSIS_TEST_IMAGE = (Resolve-Path -LiteralPath $Image).Path
$runRoot = Join-Path (Split-Path -Parent $PSScriptRoot) '.work'
$work = New-Item -ItemType Directory -Force -Path (Join-Path $runRoot ("standalone-" + [guid]::NewGuid().ToString('N')))
$env:CI_ANALYSIS_TEST_WORK = $work.FullName
$env:CI_ANALYSIS_TEST_JAR = [IO.Path]::GetFileName($jarPath)
$env:QUPATH_BASE = $standalone
$python = Join-Path $standalone 'PythonEnvs\qupathenv'
$env:QUPATH_FULL_PYTHON = Join-Path $python 'python.exe'
$env:PATH = "$python;$python\Library\bin;$python\Scripts;$env:PATH"
$extensions = Join-Path $standalone 'QuPathExtensions\extensions'
if (-not (Test-Path -LiteralPath $env:QUPATH_FULL_PYTHON -PathType Leaf)) { throw 'Standalone Full Python was not found.' }
$installed = Join-Path $extensions $env:CI_ANALYSIS_TEST_JAR
if ($Install) {
    $other = Get-ChildItem -LiteralPath $extensions -File -Filter 'qupath-ci-analysis-*.jar' |
        Where-Object { $_.Name -ne $env:CI_ANALYSIS_TEST_JAR }
    if ($other) { throw 'The extension folder contains another CI Analysis version. Keep one version before testing.' }
    Copy-Item -LiteralPath $jarPath -Destination $installed
}
if (-not (Test-Path -LiteralPath $installed -PathType Leaf) -or
    (Get-FileHash -LiteralPath $jarPath).Hash -ne (Get-FileHash -LiteralPath $installed).Hash) {
    throw 'Install the exact test JAR in the Standalone Full extension folder or pass -Install.'
}
$console = Join-Path $standalone 'QuPath-v0.7.0-Windows\QuPath-0.7.0 (console).exe'
$profile = '-Dqupath.prefs.name=io.github.qupath/ci-analysis-standalone-smoke'
$javaTmp = "-Djava.io.tmpdir=$($work.FullName)"
$env:TEMP = $work.FullName
$env:TMP = $work.FullName
$env:CI_ANALYSIS_TEST_STACK = Join-Path $work.FullName 'Test Z and T.ome.tif'
@'
import sys
import numpy as np
import tifffile

stack = np.zeros((2, 2, 192, 192), dtype=np.uint8)
for t in range(2):
    for z in range(2):
        stack[t, z] = 30 + 50 * t + 35 * z
tifffile.imwrite(sys.argv[1], stack, ome=True, metadata={"axes": "TZYX"}, photometric="minisblack")
'@ | & $env:QUPATH_FULL_PYTHON - $env:CI_ANALYSIS_TEST_STACK
if ($LASTEXITCODE -ne 0) { throw 'Could not generate the synthetic Z/T fixture.' }
$log = Join-Path $work.FullName 'standalone.log'
& $console -q $profile $javaTmp script (Join-Path $PSScriptRoot 'standalone-smoke.groovy') 2>&1 |
    Tee-Object -FilePath $log
if ($LASTEXITCODE -ne 0 -or -not (Select-String -LiteralPath $log -SimpleMatch 'CI_ANALYSIS_STANDALONE_SMOKE_OK' -Quiet)) {
    throw "Standalone Full smoke test failed. Log: $log"
}
Write-Output "Smoke test evidence: $($work.FullName)"
