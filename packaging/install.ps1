# install.ps1 — install Boa into %USERPROFILE%\.ki\boa on Windows.
#
# Run from inside the unpacked distribution:
#     Expand-Archive boa.zip; cd boa; .\install.ps1

$ErrorActionPreference = "Stop"

$KiHome = if ($env:KI_HOME) { $env:KI_HOME } else { Join-Path $env:USERPROFILE ".ki" }
$Dest   = Join-Path $KiHome "boa"
$SrcDir = Split-Path -Parent $MyInvocation.MyCommand.Path

Write-Host "Installing Boa into $Dest ..."
New-Item -ItemType Directory -Force -Path $Dest | Out-Null
Copy-Item -Recurse -Force (Join-Path $SrcDir "bin") $Dest
Copy-Item -Recurse -Force (Join-Path $SrcDir "lib") $Dest
$VersionFile = Join-Path $SrcDir "VERSION"
if (Test-Path $VersionFile) { Copy-Item -Force $VersionFile $Dest }

$BinDir = Join-Path $Dest "bin"
$Version = if (Test-Path (Join-Path $Dest "VERSION")) { Get-Content (Join-Path $Dest "VERSION") } else { "dev" }
Write-Host "Boa $Version installed."
Write-Host ""

# Add the bin dir to the user PATH if it isn't already there.
$UserPath = [Environment]::GetEnvironmentVariable("Path", "User")
if ($UserPath -notlike "*$BinDir*") {
    [Environment]::SetEnvironmentVariable("Path", "$BinDir;$UserPath", "User")
    Write-Host "Added $BinDir to your user PATH."
    Write-Host "Open a new terminal, then run:  boar"
} else {
    Write-Host "Ready. Open a new terminal and run:  boar"
}
