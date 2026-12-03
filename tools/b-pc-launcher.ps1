<#
.SYNOPSIS
    Builds the PC launcher (pc-launcher/): basara_disc.dll (the disc reader, runtime/disc, with llvm-mingw and
    zstd's decoder), then SB3UtageLauncher.exe as one self-contained win-x64 file.

.DESCRIPTION
    Output: <Out>\SB3UtageLauncher.exe (default pc-launcher\out). Put it beside SB3Utage.exe (or a build's
    WiiCompiled.exe) and start it from there; --game-exe PATH and --data-dir PATH point it elsewhere for tests.
    -Check also builds the checks (pc-launcher\tests\Launcher.Check) into <Out>\check and runs the unit ones.

    Toolchain: .NET SDK 8 (third_party\dotnet), llvm-mingw and zstd (third_party\llvm-mingw, third_party\deps\zstd),
    taken from this checkout's third_party, or from -ThirdParty. The first publish restores the .NET 8 win-x64
    runtime packs from nuget.org (about 60 MB, kept in %USERPROFILE%\.nuget\packages); later ones are offline.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pc-launcher.ps1 -Check
#>
[CmdletBinding()]
param(
    [string]$Out = '',
    [string]$ThirdParty = '',
    [ValidateSet('Release', 'Debug')][string]$Configuration = 'Release',
    [switch]$Check,
    [switch]$NoPublish
)

Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'

$repo = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$launcher = Join-Path $repo 'pc-launcher'
if (-not $Out) { $Out = Join-Path $launcher 'out' }
if (-not $ThirdParty) {
    $ThirdParty = Join-Path $repo 'third_party'
    if (-not (Test-Path (Join-Path $ThirdParty 'dotnet\dotnet.exe'))) { $ThirdParty = 'F:\basara_work\U3Wii-Android\third_party' }
}
$dotnet = Join-Path $ThirdParty 'dotnet\dotnet.exe'
$llvm = Join-Path $ThirdParty 'llvm-mingw\bin'
$zstd = Join-Path $ThirdParty 'deps\zstd\lib'
foreach ($need in @($dotnet, (Join-Path $llvm 'clang++.exe'), (Join-Path $zstd 'zstd.h'))) {
    if (-not (Test-Path -LiteralPath $need)) { throw "missing: $need (see -ThirdParty)" }
}

# A native tool's stderr must not end the script (Windows PowerShell 5.1).
function Invoke-Tool([string]$Exe, [string[]]$Arguments) {
    $ErrorActionPreference = 'Continue'
    & $Exe @Arguments
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($code -ne 0) { throw "$(Split-Path -Leaf $Exe) failed ($code)" }
}

# --- basara_disc.dll ------------------------------------------------------------------------------------
$native = Join-Path $launcher 'obj\native'
New-Item -ItemType Directory -Force -Path $native | Out-Null
$zstdSources = @('common\debug.c', 'common\entropy_common.c', 'common\error_private.c', 'common\fse_decompress.c',
                 'common\xxhash.c', 'common\zstd_common.c', 'decompress\huf_decompress.c', 'decompress\zstd_ddict.c',
                 'decompress\zstd_decompress.c', 'decompress\zstd_decompress_block.c')
$objects = @()
foreach ($source in $zstdSources) {
    $path = Join-Path $zstd $source
    $object = Join-Path $native ('zstd_' + [IO.Path]::GetFileNameWithoutExtension($source) + '.o')
    if (-not (Test-Path $object) -or (Get-Item $object).LastWriteTime -lt (Get-Item $path).LastWriteTime) {
        Invoke-Tool (Join-Path $llvm 'clang.exe') @('-c', '-O2', '-DZSTD_DISABLE_ASM=1', '-DZSTD_LEGACY_SUPPORT=0',
            "-I$zstd", "-I$zstd\common", $path, '-o', $object)
    }
    $objects += $object
}
$dll = Join-Path $native 'basara_disc.dll'
Write-Host 'basara_disc.dll: runtime/disc/disc_extract.cpp + pc-launcher/native/basara_disc_c.cpp'
# -static: libc++ and libunwind inside, so the DLL needs nothing but Windows' own (UCRT) DLLs.
Invoke-Tool (Join-Path $llvm 'clang++.exe') (@('-std=c++20', '-O2', '-shared', '-static', '-s', "-I$zstd",
    (Join-Path $launcher 'native\basara_disc_c.cpp'), (Join-Path $repo 'runtime\disc\disc_extract.cpp')) + $objects +
    @('-o', $dll))
$imports = (& (Join-Path $llvm 'llvm-objdump.exe') -p $dll | Select-String -CaseSensitive 'DLL Name:\s*(\S+)' |
    ForEach-Object { $_.Matches[0].Groups[1].Value }) -join ', '
Write-Host "  imports: $imports"
if ($imports -match 'libc\+\+|libunwind|libwinpthread|libgcc') { throw "basara_disc.dll needs a MinGW DLL: $imports" }

# --- the launcher ---------------------------------------------------------------------------------------
$env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
$env:DOTNET_NOLOGO = '1'
$env:DOTNET_SKIP_FIRST_TIME_EXPERIENCE = '1'
# One build at a time and no build servers left behind: this PC is short on memory.
$common = @('-nodeReuse:false', '-p:UseSharedCompilation=false', '-maxcpucount:1', "-p:NativeDll=$dll", '-v:minimal')
if (-not $NoPublish) {
    Invoke-Tool $dotnet (@('publish', (Join-Path $launcher 'src\Launcher\Launcher.csproj'), '-c', $Configuration,
        '-r', 'win-x64', '--self-contained', '-p:PublishSingleFile=true', '-o', $Out) + $common)
    $exe = Join-Path $Out 'SB3UtageLauncher.exe'
    $left = @(Get-ChildItem -LiteralPath $Out -File | Where-Object { $_.Name -notin 'SB3UtageLauncher.exe', 'SB3UtageLauncher.pdb', 'SB3Utage.Launcher.Core.pdb' })
    if ($left.Count -gt 0) { Write-Warning "beside the exe (not inside it): $($left.Name -join ', ')" }
    Write-Host ("launcher: {0} ({1:N1} MB)" -f $exe, ((Get-Item $exe).Length / 1MB))
}
if ($Check) {
    $checkOut = Join-Path $Out 'check'
    Invoke-Tool $dotnet (@('build', (Join-Path $launcher 'tests\Launcher.Check\Launcher.Check.csproj'), '-c', $Configuration,
        '-o', $checkOut) + $common)
    Invoke-Tool (Join-Path $checkOut 'Launcher.Check.exe') @('unit')
}
& $dotnet build-server shutdown 2>$null | Out-Null
