param(
  [string]$JebHome = $env:JEB_HOME,
  [switch]$Clean
)

$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$ConfigFile = Join-Path $RepoRoot "jebcli.properties"
if (-not $JebHome) {
  if (Test-Path $ConfigFile) {
    foreach ($line in Get-Content $ConfigFile) {
      if ($line -match '^jeb\.home=(.*)$') {
        $JebHome = $Matches[1].Replace('\:', ':').Replace('\\', '\')
        break
      }
    }
  }
}
if (-not $JebHome) {
  $JebHome = (Get-Location).Path
}

if (-not $JebHome -or -not (Test-Path (Join-Path $JebHome "bin\app\jeb.jar"))) {
  throw "JEB home not found. Pass -JebHome, set JEB_HOME, run tools\jebcli.ps1 config set jeb.home PATH, or run from a JEB directory; expected bin\app\jeb.jar."
}

$javac = Get-Command javac -ErrorAction SilentlyContinue
if (-not $javac) {
  throw "javac was not found. Install a JDK and ensure javac is on PATH."
}

$BuildDir = Join-Path $RepoRoot "build"
$ClassesDir = Join-Path $BuildDir "classes"
$DistDir = Join-Path $RepoRoot "dist"
$JarPath = Join-Path $DistDir "jebcli.jar"
$SourceList = Join-Path $BuildDir "sources.txt"
$JebJar = Join-Path $JebHome "bin\app\jeb.jar"

if ($Clean -and (Test-Path $BuildDir)) {
  Remove-Item -LiteralPath $BuildDir -Recurse -Force
}
if ($Clean -and (Test-Path $DistDir)) {
  Remove-Item -LiteralPath $DistDir -Recurse -Force
}

New-Item -ItemType Directory -Force -Path $ClassesDir | Out-Null
New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

Get-ChildItem -Path (Join-Path $RepoRoot "src") -Recurse -Filter *.java |
  ForEach-Object { $_.FullName } |
  Set-Content -Path $SourceList -Encoding ASCII

& $javac.Source -encoding UTF-8 -classpath $JebJar -d $ClassesDir "@$SourceList"
if ($LASTEXITCODE -ne 0) {
  exit $LASTEXITCODE
}

Push-Location $ClassesDir
try {
  & jar --create --file $JarPath --main-class com.cxv.jebcli.ApkDecompileCli .
  if ($LASTEXITCODE -ne 0) {
    exit $LASTEXITCODE
  }
}
finally {
  Pop-Location
}

Write-Host "Built $JarPath"
