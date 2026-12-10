[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$StandaloneFull,

    [Parameter(Mandatory)]
    [string]$Image,

    [string]$Jar,

    [string]$ProjectFile,

    [switch]$Install,

    [switch]$Isolated
)

$ErrorActionPreference = 'Stop'
$standalone = (Resolve-Path -LiteralPath $StandaloneFull).Path
if (-not $Jar) {
    $version = (Get-Content -LiteralPath (Join-Path $PSScriptRoot '..\version.txt') -Raw).Trim()
    $Jar = Join-Path $PSScriptRoot "..\build\libs\qupath-ci-analysis-$version.jar"
}
$jarPath = (Resolve-Path -LiteralPath $Jar).Path
$env:CI_ANALYSIS_TEST_IMAGE = (Resolve-Path -LiteralPath $Image).Path
$runRoot = Join-Path (Split-Path -Parent $PSScriptRoot) '.work'
$work = New-Item -ItemType Directory -Force -Path (Join-Path $runRoot ("standalone-" + [guid]::NewGuid().ToString('N')))
$env:CI_ANALYSIS_TEST_WORK = $work.FullName
$env:CI_ANALYSIS_TEST_JAR = [IO.Path]::GetFileName($jarPath)
$env:CI_ANALYSIS_OUTPUT_EXAMPLE = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\examples\ci-analysis-output-test.py')).Path
$env:CI_ANALYSIS_SMOKE_PROJECT_COPY = $null
if ($ProjectFile) {
    $project = Get-Item -LiteralPath (Resolve-Path -LiteralPath $ProjectFile).Path
    $entry = (Get-Content -Raw -LiteralPath $project.FullName | ConvertFrom-Json).images | Select-Object -First 1
    $entryId = [string]$entry.entryID
    if ($entryId -notmatch '^\d+$') { throw 'The project must have a first image entry.' }
    $projectCopy = New-Item -ItemType Directory -Path (Join-Path $work.FullName 'Supplied Project')
    $dataCopy = New-Item -ItemType Directory -Path (Join-Path $projectCopy.FullName 'data')
    $scriptsCopy = New-Item -ItemType Directory -Path (Join-Path $projectCopy.FullName 'pythonscripts')
    Copy-Item -LiteralPath $project.FullName -Destination $projectCopy.FullName
    Copy-Item -LiteralPath (Join-Path $project.DirectoryName "data\$entryId") -Destination $dataCopy.FullName -Recurse
    Copy-Item -LiteralPath (Join-Path $project.DirectoryName 'pythonscripts\annotation-mean-intensity.py') -Destination $scriptsCopy.FullName
    $env:CI_ANALYSIS_SMOKE_PROJECT_COPY = Join-Path $projectCopy.FullName $project.Name
}
$env:QUPATH_BASE = $standalone
$python = Join-Path $standalone 'PythonEnvs\qupathenv'
$env:QUPATH_FULL_PYTHON = Join-Path $python 'python.exe'
$rscript = Join-Path $standalone 'REnvs\qupath-r\bin\Rscript.exe'
$env:CI_ANALYSIS_TEST_RSCRIPT = if (Test-Path -LiteralPath $rscript -PathType Leaf) { $rscript } else { $null }
# Test discovery when QuPath was launched without the dedicated R override.
$env:QUPATH_FULL_RSCRIPT = $null
$env:PATH = "$python;$python\Library\bin;$python\Scripts;$env:PATH"
$userPath = Join-Path $standalone 'QuPathExtensions'
$extensions = Join-Path $userPath 'extensions'
if (-not (Test-Path -LiteralPath $env:QUPATH_FULL_PYTHON -PathType Leaf)) { throw 'Standalone Full Python was not found.' }
if ($Isolated) {
    $userPath = Join-Path $work.FullName 'QuPathExtensions'
    $testExtensions = New-Item -ItemType Directory -Force -Path (Join-Path $userPath 'extensions')
    Get-ChildItem -LiteralPath $extensions -File -Filter 'qupath-ci-*.jar' |
        Where-Object { $_.Name -notlike 'qupath-ci-analysis-*.jar' } |
        Copy-Item -Destination $testExtensions.FullName
    $extensions = $testExtensions.FullName
}
$env:CI_ANALYSIS_TEST_USER_PATH = $userPath
$installed = Join-Path $extensions $env:CI_ANALYSIS_TEST_JAR
if ($Isolated -or $Install) {
    $other = Get-ChildItem -LiteralPath $extensions -File -Filter 'qupath-ci-analysis-*.jar' |
        Where-Object { $_.Name -ne $env:CI_ANALYSIS_TEST_JAR }
    if ($other) { throw 'The extension folder contains another CI Analysis version. Keep one version before testing.' }
    Copy-Item -LiteralPath $jarPath -Destination $installed
}
if (-not (Test-Path -LiteralPath $installed -PathType Leaf) -or
    (Get-FileHash -LiteralPath $jarPath).Hash -ne (Get-FileHash -LiteralPath $installed).Hash) {
    throw 'Install the exact test JAR in the Standalone Full extension folder or pass -Install.'
}
$console = Join-Path $standalone 'QuPath-v0.7.1-Windows\QuPath-0.7.1 (console).exe'
if (!(Test-Path -LiteralPath $console)) { $console = Join-Path $standalone 'QuPath-v0.7.0-Windows\QuPath-0.7.0 (console).exe' }
$profile = "-Dqupath.prefs.name=io.github.qupath/ci-analysis-$($work.Name)"
$javaTmp = "-Djava.io.tmpdir=$($work.FullName)"
$env:CI_ANALYSIS_TEST_MCP = Join-Path $work.FullName 'MCP Session'
$mcpFolder = "-Dqupath.cianalysis.mcpDirectory=$($env:CI_ANALYSIS_TEST_MCP)"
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
& $console -q $profile $javaTmp $mcpFolder script (Join-Path $PSScriptRoot 'standalone-smoke.groovy') 2>&1 |
    Tee-Object -FilePath $log
if ($LASTEXITCODE -ne 0 -or -not (Select-String -LiteralPath $log -SimpleMatch 'CI_ANALYSIS_STANDALONE_SMOKE_OK' -Quiet)) {
    throw "Standalone Full smoke test failed. Log: $log"
}
Write-Output "Smoke test evidence: $($work.FullName)"
