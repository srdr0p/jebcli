param(
  [string]$Apk,
  [string]$Out,
  [string]$JebHome = $env:JEB_HOME,
  [Parameter(ValueFromRemainingArguments = $true)]
  [string[]]$CliArgs
)

$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$ConfigFile = Join-Path $RepoRoot "jebcli.properties"
$OriginalCwd = (Get-Location).Path
$JarPath = Join-Path $RepoRoot "dist\jebcli.jar"

if (-not $JebHome) {
  foreach ($i in 0..($CliArgs.Count - 1)) {
    if ($CliArgs[$i] -eq "--jeb-home" -and $i + 1 -lt $CliArgs.Count) {
      $JebHome = $CliArgs[$i + 1]
      break
    }
  }
}
if (-not $JebHome) {
  if (Test-Path $ConfigFile) {
    $configured = & java -classpath $JarPath com.cxv.jebcli.ConfigCli --config $ConfigFile --cwd $OriginalCwd config get jeb.home 2>$null
    if ($LASTEXITCODE -eq 0 -and $configured) {
      $JebHome = $configured[0]
    }
  }
}
if (-not $JebHome) {
  $JebHome = $OriginalCwd
}

if (-not (Test-Path $JarPath)) {
  throw "CLI jar not found at $JarPath. Run tools\build.ps1 first."
}

$Java = Join-Path $JebHome "bin\runtime\bin\java.exe"
if (-not (Test-Path $Java)) {
  $javaCmd = Get-Command java -ErrorAction SilentlyContinue
  if (-not $javaCmd) {
    throw "java was not found. Use the JEB runtime or install a JDK/JRE."
  }
  $Java = $javaCmd.Source
}

$ForwardArgs = @()
if ($Apk -eq "config") {
  $ForwardArgs += @($Apk)
  if ($Out) {
    $ForwardArgs += @($Out)
  }
}
elseif ($Apk) {
  $ForwardArgs += @("--apk", $Apk)
}
if ($Out -and $Apk -ne "config") {
  $ForwardArgs += @("--out", $Out)
}
if ($CliArgs) {
  $ForwardArgs += $CliArgs
}

if ($ForwardArgs.Count -gt 0 -and $ForwardArgs[0] -eq "config") {
  & $Java -classpath $JarPath com.cxv.jebcli.ConfigCli --config $ConfigFile --cwd $OriginalCwd @ForwardArgs
  exit $LASTEXITCODE
}

if (-not (Test-Path (Join-Path $JebHome "bin\app\jeb.jar"))) {
  throw "JEB home not found. Pass -JebHome, set JEB_HOME, run config set jeb.home, or run from a JEB directory; expected bin\app\jeb.jar."
}

$Classpath = "$JarPath;$JebHome\bin\app\jeb.jar"
Push-Location $JebHome
try {
  & $Java -classpath $Classpath com.cxv.jebcli.ApkDecompileCli --config $ConfigFile --jeb-home $JebHome --cwd $OriginalCwd @ForwardArgs
  exit $LASTEXITCODE
}
finally {
  Pop-Location
}
