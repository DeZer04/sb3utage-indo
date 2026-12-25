<#
.SYNOPSIS
    Assembles the SB3Utage Windows release folder and zip from a Windows build's output folder.
    Local only: it never uploads, tags or publishes anything. The readme\ templates and the out\ folder are
    in the release folder: SB3U_PC_RELEASE_DIR, or pc_release beside the repo. -ReadmeDir and -OutDir name
    each of them alone.

.DESCRIPTION
    Copies an explicit allowlist of files into <OutDir>\SB3Utage-<Version>-windows-x64\ and zips that
    folder's contents as <OutDir>\sb3utage-<Version>-windows-x64.zip (lower-case, like the Android asset
    sb3utage-<version>-android-arm64.apk), with a .sha256 beside it. The files sit at the top of the zip,
    recomplauncher.json beside SB3Utage.exe, where RecompLauncher reads it; -TopFolder puts them in a
    SB3Utage-<Version>-windows-x64\ folder inside the zip instead, as pc-v1.0.8 had them.

    Shipped:
      SB3Utage.exe            the build's WiiCompiled.exe, renamed (optionally with its DWARF stripped)
      SB3UtageLauncher.exe    "SB3Utage Launcher" (pc-launcher, tools\b-pc-launcher.ps1): the game file, the
                              translation patches, display settings, Play. One self-contained .NET 8 file
                              (nothing to install); it starts SB3Utage.exe with SB3UTAGE_DATA_DIR set.
                              SB3Utage.exe still runs alone. -Launcher names it (default: the launcher's
                              out\ build under RepoRoot).
      SDL3.dll webgpu_dawn.dll dxcompiler.dll dxil.dll libc++.dll libunwind.dll libpng16.dll libz.dll
      msvcp140.dll msvcp140_atomic_wait.dll vcruntime140.dll vcruntime140_1.dll
                              webgpu_dawn.dll and dxcompiler.dll are MSVC builds and need these; shipped
                              app-local unless -NoVcRuntime (then the player installs vc_redist.x64)
      dsp_coef.bin            Dolphin's free DSP ROM (SHA-256 checked)
      fonts\Roboto-Medium.ttf  the overlay's and the F9 menu's font (Apache-2.0; ImGui's pixel font without it)
      wii_bootstrap\shared2\wc24\...  Dolphin's first-run WC24 tree (hashes checked). REQUIRED: without it
                              a new install stops with "Unable to initialize managed NAND".
      initial_pipeline_cache.db  only with -PipelineSeed
      build-fingerprint.json  "SetupVersion" is what the log's first line names; "Version" is what the
                              launcher's update check compares with the releases
      README.txt BACA-DULU.txt LICENSE.txt THIRD-PARTY-NOTICES.md licenses\*  SHA256SUMS.txt
      recomplauncher.json     RecompLauncher's setup of the game (RepoRoot's, checked: format 1, this
                              project's repo, its start program shipped)
      portable.txt            only with -Portable (settings/saves in UserData beside the exe)

    Never shipped (and the staged folder is checked for them): game data (iso/rvz/wbfs/dol/rel/arc...),
    the "game" folder or junction, UserData, Config.toml, NAND, Cache, Logs, generated\ (test automation:
    vpad.txt, copydump.req), console logs, crash dumps, *.pdb, *.a, old exes, CMake/Ninja files.
    The staged folder must contain exactly the files this script put there, or it stops.

    It reads BuildDir and RepoRoot and writes only under OutDir, which may not be inside either.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\u-pc-package.ps1 `
        -BuildDir generated\win-build -Version 1.0.9 -StripDebug -KeepUnstripped
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$BuildDir,
    [Parameter(Mandatory = $true)][ValidatePattern('^\d+\.\d+\.\d+(\.\d+)?(-[0-9A-Za-z.]+)?$')][string]$Version,
    [string]$OutDir = '',  # default: out in the release folder (never inside the repo)
    # The source tree the build came from: LICENSE, THIRD-PARTY-NOTICES.md, runtime\assets, licenses.
    # Default: the checkout this script is in.
    [string]$RepoRoot = '',
    [string]$ReadmeDir = '',  # default: readme in the release folder (README.txt, BACA-DULU.txt)
    [string]$ExeName = 'SB3Utage.exe',
    # SB3Utage Launcher's single-file build (default: <RepoRoot>\pc-launcher\out\SB3UtageLauncher.exe).
    [string]$Launcher = '',
    # Where the four MSVC runtime DLLs come from. Prefer the Visual Studio redist folder
    # (VC\Redist\MSVC\<ver>\x64\Microsoft.VC143.CRT); System32 holds the installed redist's copies.
    [string]$VcRuntimeDir = (Join-Path $env:SystemRoot 'System32'),
    [switch]$NoVcRuntime,
    [string]$LlvmMingw = '',
    # Drop the DWARF sections (-gline-tables-only builds: ~380 MB -> ~130 MB). The COFF symbol table
    # stays, so the crash log still names functions.
    [switch]$StripDebug,
    # With -StripDebug: keep the unstripped exe in <OutDir>\symbols\<Version>\ (not in the zip).
    [switch]$KeepUnstripped,
    [switch]$Portable,
    # Where the README says settings, saves and logs are (non-portable). Documents\SB3Utage needs the
    # pc/release branch; a build without it keeps Documents\BasaraSaveData.
    [string]$DataDir = 'Documents\SB3Utage',
    [string]$PipelineSeed = '',
    [string]$Commit = '',
    [switch]$NoZip,
    # The zip's files inside one SB3Utage-<Version>-windows-x64\ folder (pc-v1.0.8's layout), not at its top.
    [switch]$TopFolder,
    # Replace an existing staged folder / zip of the same version in OutDir.
    [switch]$Force,
    # More texts at the top of the zip, {VERSION}/{DATADIR} filled in like README.txt (the PGO recorder build's
    # BACA-DULU-PGO.txt).
    [string[]]$ExtraText = @()
)

Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'

function Get-FullPath([string]$Path) { return [IO.Path]::GetFullPath($Path).TrimEnd('\') }
function Test-Inside([string]$Child, [string]$Parent) {
    $c = (Get-FullPath $Child) + '\'
    $p = (Get-FullPath $Parent) + '\'
    return $c.StartsWith($p, [StringComparison]::OrdinalIgnoreCase)
}
function Get-Sha256([string]$Path) { return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }
function Assert-File([string]$Path, [string]$What) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "$What is missing: $Path" }
}
# PE machine of an image: 0x8664 is x64.
function Get-PeMachine([string]$Path) {
    $bytes = New-Object byte[] 4096
    $stream = [IO.File]::OpenRead($Path)
    try { [void]$stream.Read($bytes, 0, $bytes.Length) } finally { $stream.Dispose() }
    $peOffset = [BitConverter]::ToInt32($bytes, 0x3C)
    if ($peOffset -lt 0 -or $peOffset -gt 4000) { throw "not a PE image: $Path" }
    if ($bytes[$peOffset] -ne 0x50 -or $bytes[$peOffset + 1] -ne 0x45) { throw "not a PE image: $Path" }
    return [BitConverter]::ToUInt16($bytes, $peOffset + 4)
}

# Windows PowerShell 5.1 leaves $PSScriptRoot empty in parameter defaults: resolved here.
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $RepoRoot) { $RepoRoot = Split-Path -Parent $scriptDir }
$releaseDir = if ($env:SB3U_PC_RELEASE_DIR) { $env:SB3U_PC_RELEASE_DIR } else { Join-Path (Split-Path -Parent (Get-FullPath $RepoRoot)) 'pc_release' }
if (-not $OutDir) { $OutDir = Join-Path $releaseDir 'out' }
if (-not $ReadmeDir) { $ReadmeDir = Join-Path $releaseDir 'readme' }
$BuildDir = Get-FullPath $BuildDir
$OutDir = Get-FullPath $OutDir
$RepoRoot = Get-FullPath $RepoRoot
$ReadmeDir = Get-FullPath $ReadmeDir
if (-not $LlvmMingw) { $LlvmMingw = Join-Path $RepoRoot 'third_party\llvm-mingw' }
if (-not $Launcher) { $Launcher = Join-Path $RepoRoot 'pc-launcher\out\SB3UtageLauncher.exe' }
$Launcher = Get-FullPath $Launcher
if (Test-Inside $OutDir $BuildDir) { throw "OutDir must not be inside BuildDir: $OutDir" }
if (Test-Inside $OutDir $RepoRoot) { throw "OutDir must not be inside RepoRoot: $OutDir" }
if (-not (Test-Path -LiteralPath $BuildDir -PathType Container)) { throw "BuildDir not found: $BuildDir" }

$name = "SB3Utage-$Version-windows-x64"
$stage = Join-Path $OutDir $name
$zip = Join-Path $OutDir ("sb3utage-$Version-windows-x64.zip")
foreach ($existing in @($stage, $zip, "$zip.sha256")) {
    if (Test-Path -LiteralPath $existing) {
        if (-not $Force) { throw "$existing exists; pass -Force to replace it" }
        Remove-Item -LiteralPath $existing -Recurse -Force
    }
}
New-Item -ItemType Directory -Force -Path $stage | Out-Null

# Every file placed in $stage, relative; the final check allows nothing else.
$placed = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
function Add-StagedFile([string]$Source, [string]$Relative) {
    $target = Join-Path $stage $Relative
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $target) | Out-Null
    Copy-Item -LiteralPath $Source -Destination $target -Force
    [void]$placed.Add($Relative)
}
function Add-StagedText([string]$Relative, [string]$Text) {
    $target = Join-Path $stage $Relative
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $target) | Out-Null
    [IO.File]::WriteAllText($target, $Text, (New-Object Text.UTF8Encoding($false)))
    [void]$placed.Add($Relative)
}

# --- the program -------------------------------------------------------------------------------
$exeSource = Join-Path $BuildDir 'WiiCompiled.exe'
if (-not (Test-Path -LiteralPath $exeSource)) { $exeSource = Join-Path $BuildDir $ExeName }
Assert-File $exeSource 'The game executable (WiiCompiled.exe)'
if ((Get-PeMachine $exeSource) -ne 0x8664) { throw "not an x64 executable: $exeSource" }
$exeSha = Get-Sha256 $exeSource
Add-StagedFile $exeSource $ExeName
Write-Host ("exe: {0} ({1:N0} MB, sha256 {2})" -f $exeSource, ((Get-Item -LiteralPath $exeSource).Length / 1MB), $exeSha)

$dlls = @('SDL3.dll', 'webgpu_dawn.dll', 'dxcompiler.dll', 'dxil.dll', 'libc++.dll', 'libunwind.dll',
          'libpng16.dll', 'libz.dll')
foreach ($dll in $dlls) {
    $source = Join-Path $BuildDir $dll
    Assert-File $source "Runtime DLL $dll"
    if ((Get-PeMachine $source) -ne 0x8664) { throw "not an x64 DLL: $source" }
    Add-StagedFile $source $dll
}

$vcDlls = @('msvcp140.dll', 'msvcp140_atomic_wait.dll', 'vcruntime140.dll', 'vcruntime140_1.dll')
if (-not $NoVcRuntime) {
    foreach ($dll in $vcDlls) {
        $source = Join-Path $VcRuntimeDir $dll
        Assert-File $source "MSVC runtime $dll (see -VcRuntimeDir)"
        if ((Get-PeMachine $source) -ne 0x8664) { throw "not an x64 DLL: $source" }
        Add-StagedFile $source $dll
        Write-Host ("vc runtime: {0} {1}" -f $dll, (Get-Item -LiteralPath $source).VersionInfo.FileVersion)
    }
} else {
    Write-Warning 'No MSVC runtime shipped: players without the Visual C++ 2015-2022 x64 redistributable get "MSVCP140.dll was not found".'
}

# --- the launcher -------------------------------------------------------------------------------------
Assert-File $Launcher 'The launcher (build it with tools\b-pc-launcher.ps1, or pass -Launcher)'
if ((Get-PeMachine $Launcher) -ne 0x8664) { throw "not an x64 executable: $Launcher" }
$launcherInfo = (Get-Item -LiteralPath $Launcher).VersionInfo
if ($launcherInfo.ProductName -ne 'SB3Utage Launcher') { throw "not the SB3Utage launcher (ProductName '$($launcherInfo.ProductName)'): $Launcher" }
# One file: a framework-dependent build (an .dll and a runtimeconfig beside it) would not start on a player's PC.
if ((Get-Item -LiteralPath $Launcher).Length -lt 20MB) { throw "not the self-contained single-file launcher (too small): $Launcher" }
$launcherSha = Get-Sha256 $Launcher
Add-StagedFile $Launcher 'SB3UtageLauncher.exe'
Write-Host ("launcher: {0} ({1} {2}, {3:N0} MB, sha256 {4})" -f $Launcher, $launcherInfo.ProductName, $launcherInfo.ProductVersion,
    ((Get-Item -LiteralPath $Launcher).Length / 1MB), $launcherSha)

# --- data the runtime reads beside the exe ----------------------------------------------------------
$dsp = Join-Path $BuildDir 'dsp_coef.bin'
if (-not (Test-Path -LiteralPath $dsp)) { $dsp = Join-Path $RepoRoot 'runtime\assets\dsp\dsp_coef.bin' }
Assert-File $dsp 'dsp_coef.bin'
if ((Get-Sha256 $dsp) -ne 'd7741279c2e8ec5c5fb318f8fbdd6de6bf583520d288e836a5383233a4238179') {
    throw "dsp_coef.bin hash mismatch: $dsp"
}
Add-StagedFile $dsp 'dsp_coef.bin'

# The FPS overlay's and the in-game menu's (F9) font: ImGui finds fonts\Roboto-Medium.ttf from the working folder
# (the launcher and a double-click start the game in its own folder); without it the text is ImGui's small pixel font.
$fontDir = Join-Path $RepoRoot 'app\src\main\assets\fonts'
Assert-File (Join-Path $fontDir 'Roboto-Medium.ttf') 'Roboto-Medium.ttf'
Add-StagedFile (Join-Path $fontDir 'Roboto-Medium.ttf') 'fonts\Roboto-Medium.ttf'
Add-StagedFile (Join-Path $fontDir 'README.txt') 'fonts\README.txt'

# Dolphin's Data/Sys/Wii/shared2/wc24, byte-identical (THIRD-PARTY-NOTICES.md lists the hashes). A git
# checkout with autocrlf turns Readme.txt into CRLF; it is written back with LF.
$wc24 = [ordered]@{
    'shared2\wc24\misc.bin'           = '13dd5b6b2682defd3b23afd8e2983d00edc25bd4dc28a8389380dee0ec45a4a5'
    'shared2\wc24\nwc24dl.bin'        = '057b6f840c19b41ce080318bc7e717e2b910965ce72ab781a7e319017636c38e'
    'shared2\wc24\nwc24fl.bin'        = 'ed94af416c47ed3bc2c944ebcd1d734b8935d9697feb0f7039d8fea3ec514c18'
    'shared2\wc24\nwc24fls.bin'       = 'c3a4a5649d6ed2322a0de98d2258b96a6a1d3c0179854fd21e9835d529736822'
    'shared2\wc24\nwc24msg.cbk'       = '7afebf33eeb0035397cc74e15e892e700cd2903641d26562f5d46cfbb6171109'
    'shared2\wc24\nwc24msg.cfg'       = '7afebf33eeb0035397cc74e15e892e700cd2903641d26562f5d46cfbb6171109'
    'shared2\wc24\mbox\Readme.txt'    = 'e5a888912968050c6c1d46d1c364c324684e1d15aaa62cfe36cf7fce2c687b21'
    'shared2\wc24\mbox\wc24recv.ctl'  = 'efa39268e7071941e4fe429d49c86d73bee952df95d91d7909c478dd1bc9050a'
    'shared2\wc24\mbox\wc24recv.mbx'  = 'dd2ad8c9fb38884523459963bfaec5d5aeaa5fd20efcdc209764d461e690e435'
    'shared2\wc24\mbox\wc24send.ctl'  = '430c3795f1a0aeb198bf626a4a2ff6d123321d453807dd7b904dc3b74db35d13'
    'shared2\wc24\mbox\wc24send.mbx'  = 'c248dc031ce09f7be1e55956b6f173e79d6a47d913c22a16593c4687325692b7'
}
$wiiSource = Join-Path $BuildDir 'wii_bootstrap'
if (-not (Test-Path -LiteralPath (Join-Path $wiiSource 'shared2\wc24'))) {
    $wiiSource = Join-Path $RepoRoot 'runtime\assets\wii'
    Write-Host "wii_bootstrap: not in BuildDir, taken from $wiiSource"
}
foreach ($entry in $wc24.GetEnumerator()) {
    $source = Join-Path $wiiSource $entry.Key
    Assert-File $source 'Wii first-run file'
    $relative = Join-Path 'wii_bootstrap' $entry.Key
    Add-StagedFile $source $relative
    $target = Join-Path $stage $relative
    if ($entry.Key -like '*.txt') {
        $bytes = [IO.File]::ReadAllBytes($target)
        $text = [Text.Encoding]::ASCII.GetString($bytes).Replace("`r`n", "`n")
        [IO.File]::WriteAllBytes($target, [Text.Encoding]::ASCII.GetBytes($text))
    }
    if ((Get-Sha256 $target) -ne $entry.Value) { throw "hash mismatch (not Dolphin's file): $source" }
}

if ($PipelineSeed) {
    Assert-File $PipelineSeed 'Pipeline seed'
    Add-StagedFile $PipelineSeed 'initial_pipeline_cache.db'
    Write-Warning 'initial_pipeline_cache.db: the seed is made from phones; check it on a PC (Dawn D3D12) before release.'
}

# --- texts ----------------------------------------------------------------------------------------
$readmeDataDir = if ($Portable) { 'UserData (di folder SB3Utage ini / in this folder)' } else { $DataDir }
foreach ($readme in @('README.txt', 'BACA-DULU.txt')) {
    $source = Join-Path $ReadmeDir $readme
    Assert-File $source "README template $readme"
    $text = [IO.File]::ReadAllText($source).Replace('{VERSION}', $Version).Replace('{DATADIR}', $readmeDataDir)
    Add-StagedText $readme ($text -replace "(?<!`r)`n", "`r`n")
}
foreach ($extra in $ExtraText) {
    Assert-File $extra 'Extra text'
    $text = [IO.File]::ReadAllText($extra).Replace('{VERSION}', $Version).Replace('{DATADIR}', $readmeDataDir)
    Add-StagedText (Split-Path -Leaf $extra) ($text -replace "(?<!`r)`n", "`r`n")
}
Assert-File (Join-Path $RepoRoot 'LICENSE') 'LICENSE'
Add-StagedFile (Join-Path $RepoRoot 'LICENSE') 'LICENSE.txt'
Assert-File (Join-Path $RepoRoot 'THIRD-PARTY-NOTICES.md') 'THIRD-PARTY-NOTICES.md'
Add-StagedFile (Join-Path $RepoRoot 'THIRD-PARTY-NOTICES.md') 'THIRD-PARTY-NOTICES.md'

# The license texts of what this zip carries (backbone audit L3: MIT/BSD/Apache want their texts in a
# binary distribution). A missing one is a warning: fetch it before a real release.
$licenses = [ordered]@{
    'aurora.txt'              = 'aurora\LICENSE'
    'dawn-tint.txt'           = 'aurora\extern\tint\LICENSE'
    'SDL3.txt'                = 'third_party\deps\SDL\LICENSE.txt'
    'SDL3-hidapi.txt'         = 'third_party\deps\SDL\src\hidapi\LICENSE-bsd.txt'
    'libusb-LGPL-2.1.txt'     = 'third_party\deps\libusb\COPYING'
    'libpng.txt'              = 'third_party\deps\png\LICENSE'
    'zlib.txt'                = 'third_party\deps\zlib\LICENSE'
    'zstd.txt'                = 'third_party\deps\zstd\LICENSE'
    'freetype.txt'            = 'third_party\deps\freetype\LICENSE.TXT'
    'imgui.txt'               = 'third_party\deps\imgui\LICENSE.txt'
    'fmt.txt'                 = 'third_party\deps\fmt\LICENSE'
    'abseil.txt'              = 'third_party\deps\abseil-cpp\LICENSE'
    'xxhash.txt'              = 'third_party\deps\xxhash\LICENSE'
    'tracy.txt'               = 'third_party\deps\tracy\LICENSE'
    'cppwinrt.txt'            = 'third_party\deps\cppwinrt\LICENSE.txt'
    'cryptopp.txt'            = 'runtime\third_party\cryptopp\License.txt'
    'libco.txt'               = 'runtime\third_party\libco\LICENSE'
    'pugixml.md'              = 'runtime\third_party\pugixml\LICENSE.md'
    'toml11.txt'              = 'runtime\third_party\toml11\LICENSE'
    'llvm-libcxx-libunwind.txt' = 'third_party\llvm-mingw\LICENSE.TXT'
    'dotnet.txt'              = 'third_party\dotnet\LICENSE.txt'
    'mingw-w64-runtime.txt'   = 'third_party\llvm-mingw\x86_64-w64-mingw32\share\mingw32\COPYING.MinGW-w64-runtime.txt'
}
# The .NET runtime inside SB3UtageLauncher.exe: its own third-party notices, from the runtime pack the
# launcher was published with (NuGet cache), else the SDK's.
$dotnetNotices = @(Get-ChildItem -Path (Join-Path $env:USERPROFILE '.nuget\packages\microsoft.netcore.app.runtime.win-x64\*\THIRD-PARTY-NOTICES.TXT') -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Directory.Name -replace '-.*$', '') } | Select-Object -Last 1)
if ($dotnetNotices.Count -gt 0) {
    Add-StagedFile $dotnetNotices[0].FullName (Join-Path 'licenses' 'dotnet-third-party.txt')
} elseif (Test-Path -LiteralPath (Join-Path $RepoRoot 'third_party\dotnet\ThirdPartyNotices.txt')) {
    Add-StagedFile (Join-Path $RepoRoot 'third_party\dotnet\ThirdPartyNotices.txt') (Join-Path 'licenses' 'dotnet-third-party.txt')
} else {
    Write-Warning 'the .NET runtime third-party notices were not found: add licenses\dotnet-third-party.txt by hand'
}
foreach ($entry in $licenses.GetEnumerator()) {
    $source = Join-Path $RepoRoot $entry.Value
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        Add-StagedFile $source (Join-Path 'licenses' $entry.Key)
    } else {
        Write-Warning "license text not found, add it by hand: $($entry.Value)"
    }
}
$vcNote = if ($NoVcRuntime) { '(not shipped: install the Visual C++ 2015-2022 x64 redistributable)' } else {
    'Microsoft Visual C++ runtime (msvcp140.dll, msvcp140_atomic_wait.dll, vcruntime140.dll, vcruntime140_1.dll): Microsoft redistributable code, distributed app-local under the Visual Studio license terms for distributable code.' }
Add-StagedText 'licenses\BINARIES.txt' (@"
Binaries in this download and their licenses
============================================
SB3Utage.exe            SB3Utage (GPL-3.0, LICENSE.txt) with the components in THIRD-PARTY-NOTICES.md
                        statically linked (aurora, Dear ImGui, fmt, abseil, xxHash, FreeType, zstd,
                        SQLite, Crypto++, pugixml, toml11, libco, ...); texts in this folder.
SB3UtageLauncher.exe    SB3Utage Launcher (GPL-3.0, LICENSE.txt), a self-contained .NET 8 program:
                        the .NET runtime and Windows Forms (MIT, dotnet.txt, dotnet-third-party.txt), the
                        game's disc reader with zstd (zstd.txt) and libc++ (llvm-libcxx-libunwind.txt).
SDL3.dll                SDL 3 (zlib, SDL3.txt); contains libusb (LGPL-2.1-or-later, libusb-LGPL-2.1.txt),
                        whose source is at https://github.com/libusb/libusb. SDL3.dll can be replaced.
webgpu_dawn.dll         Dawn / Tint (BSD-3-Clause, dawn-tint.txt), with SPIRV-Tools (Apache-2.0).
dxcompiler.dll          DirectX Shader Compiler (University of Illinois/NCSA Open Source License,
                        https://github.com/microsoft/DirectXShaderCompiler/blob/main/LICENSE.TXT).
dxil.dll                Microsoft DXIL signing library, Microsoft redistributable.
libc++.dll libunwind.dll  LLVM (Apache-2.0 WITH LLVM-exception, llvm-libcxx-libunwind.txt).
libpng16.dll            libpng (PNG Reference Library License v2, libpng.txt).
libz.dll                zlib (zlib.txt).
$vcNote
dsp_coef.bin, wii_bootstrap\   Dolphin Emulator data (GPL-2.0-or-later), see THIRD-PARTY-NOTICES.md.
fonts\Roboto-Medium.ttf  Roboto by Google (Apache-2.0: the Apache License 2.0 text is in
                        llvm-libcxx-libunwind.txt, without the LLVM exception), unmodified.

Sengoku Basara, its characters and its logo belong to Capcom. This download contains no game data;
the program needs the player's own disc image.
"@ -replace "(?<!`r)`n", "`r`n")

if ($Portable) {
    # Must not start with the NSMBW release marker text, which the runtime ignores (runtime_config.h).
    Add-StagedText 'portable.txt' "SB3Utage portable: settings, saves and logs stay in the UserData folder beside SB3Utage.exe.`r`n"
}

# RecompLauncher's setup of the game (the repo's recomplauncher.json), beside the program at the top of the zip,
# where the launcher and recomplauncher.com read it. Checked, so a release never carries one that names another
# project or starts a program this zip doesn't have.
$manifestSource = Join-Path $RepoRoot 'recomplauncher.json'
Assert-File $manifestSource 'recomplauncher.json'
try { $manifest = [IO.File]::ReadAllText($manifestSource) | ConvertFrom-Json }
catch { throw "recomplauncher.json isn't valid JSON: $($_.Exception.Message)" }
$manifestKeys = @($manifest.PSObject.Properties.Name)
if ($manifestKeys -notcontains 'format' -or $manifest.format -ne 1) { throw 'recomplauncher.json: "format" must be 1' }
if ($manifestKeys -notcontains 'repo' -or $manifest.repo -ne 'DeZer04/sb3utage-indo') {
    throw 'recomplauncher.json: "repo" must be DeZer04/sb3utage-indo'
}
$programs = if ($manifestKeys -contains 'start') { @($manifest.start.program) } else { @() }
if (-not ($programs | Where-Object { $placed.Contains(([string]$_).Replace('/', '\')) })) {
    throw "recomplauncher.json starts '$($programs -join ', ')', which this zip doesn't have ($ExeName is the game)"
}
Add-StagedFile $manifestSource 'recomplauncher.json'
Write-Host "recomplauncher.json: starts $($programs -join ', ')"

if (-not $Commit) {
    $ErrorActionPreference = 'Continue'
    try { $Commit = "$(& git -C $RepoRoot rev-parse --short HEAD 2>$null)".Trim() } catch { $Commit = '' }
    $ErrorActionPreference = 'Stop'
    if ($Commit) { Write-Warning "Commit taken from RepoRoot's HEAD ($Commit); pass -Commit for the build's own." }
}

# --- strip -----------------------------------------------------------------------------------------
$stagedExe = Join-Path $stage $ExeName
if ($StripDebug) {
    $strip = @('llvm-strip.exe', 'x86_64-w64-mingw32-strip.exe') | ForEach-Object { Join-Path $LlvmMingw "bin\$_" } |
        Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if (-not $strip) { throw "llvm-strip not found under $LlvmMingw\bin" }
    if ($KeepUnstripped) {
        $symbols = Join-Path $OutDir "symbols\$Version"
        New-Item -ItemType Directory -Force -Path $symbols | Out-Null
        Copy-Item -LiteralPath $stagedExe -Destination (Join-Path $symbols "SB3Utage-$Version-unstripped.exe") -Force
    }
    $before = (Get-Item -LiteralPath $stagedExe).Length
    $ErrorActionPreference = 'Continue'  # a native tool's stderr must not end the script (PowerShell 5.1)
    & $strip --strip-debug $stagedExe
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($code -ne 0) { throw "strip failed ($code)" }
    Write-Host ("strip: {0:N0} MB -> {1:N0} MB" -f ($before / 1MB), ((Get-Item -LiteralPath $stagedExe).Length / 1MB))
}

$fingerprint = [ordered]@{
    SetupVersion = "SB3Utage $Version windows-x64"
    Product      = 'SB3Utage'
    Version      = $Version
    Platform     = 'windows-x64'
    Commit       = "$Commit"
    BuildExeSha256 = $exeSha
    LauncherVersion = "$($launcherInfo.ProductVersion)"
    LauncherSha256 = $launcherSha
    ShippedExeSha256 = (Get-Sha256 $stagedExe)
    Stripped     = [bool]$StripDebug
    Packaged     = (Get-Date).ToString('yyyy-MM-ddTHH:mm:ssK')
}
Add-StagedText 'build-fingerprint.json' (($fingerprint | ConvertTo-Json) + "`r`n")

# --- checks ----------------------------------------------------------------------------------------
# 1. Nothing but what was placed.
$stray = @(Get-ChildItem -LiteralPath $stage -Recurse -Force -File | ForEach-Object {
        $_.FullName.Substring($stage.Length + 1) } | Where-Object { -not $placed.Contains($_) })
if ($stray.Count -gt 0) { throw "unexpected files in the package: $($stray -join ', ')" }
# 2. No game data, user data or test leftovers, whatever their names (belt and braces).
$forbidden = '\.(iso|rvz|wbfs|wia|gcz|ciso|nkit|dol|rel|arc|szs|u8|brres|brlyt|thp|tpl|bnr|msbt|toml|log|dmp|pdb|a|lib|obj|ninja|cmake|patch)$'
$forbiddenNames = '^(vpad\.txt|copydump\.req|console.*\.txt|Config\.toml|setting\.txt|SYSCONF|.*\.old.*\.exe|WiiCompiled\.exe)$'
$bad = @(Get-ChildItem -LiteralPath $stage -Recurse -Force | Where-Object {
        $rel = $_.FullName.Substring($stage.Length + 1)
        ($_.Name -match $forbidden) -or ($_.Name -match $forbiddenNames) -or
        ($rel -match '(^|\\)(game|UserData|generated|NAND|Cache|Logs|Saves|title|crash)(\\|$)') -or
        ($_.Attributes -band [IO.FileAttributes]::ReparsePoint)
    } | ForEach-Object { $_.FullName })
if ($bad.Count -gt 0) { throw "forbidden content in the package: $($bad -join ', ')" }
# 3. Every DLL the exe and the shipped DLLs import is shipped or part of Windows.
$objdump = Join-Path $LlvmMingw 'bin\llvm-objdump.exe'
if (Test-Path -LiteralPath $objdump) {
    $system = '^(api-ms-win-.*|ext-ms-.*|kernel32|kernelbase|ntdll|user32|gdi32|advapi32|shell32|shlwapi|ole32|oleaut32|' +
              'comdlg32|comctl32|winmm|ws2_32|iphlpapi|secur32|crypt32|bcrypt|dbghelp|dxgi|d3d12|d3d11|d3dcompiler_47|' +
              'dcomp|dwmapi|uxtheme|setupapi|cfgmgr32|hid|version|imm32|userenv|powrprof|winhttp|wintrust|' +
              'mfplat|mfreadwrite|propsys|rpcrt4|sechost|shcore|dinput8|xinput1_4|vulkan-1|opengl32|msvcrt|ucrtbase)\.dll$'
    $shipped = @(Get-ChildItem -LiteralPath $stage -Filter *.dll | ForEach-Object { $_.Name.ToLowerInvariant() })
    $missing = @()
    foreach ($image in @(Get-ChildItem -LiteralPath $stage -File | Where-Object { $_.Extension -in '.exe', '.dll' })) {
        $ErrorActionPreference = 'Continue'
        $dump = & $objdump -p $image.FullName 2>$null
        $ErrorActionPreference = 'Stop'
        # Case-sensitive: llvm-objdump also prints the export directory's own name as 'DLL name:' (the launcher's
        # single-file host names itself singlefilehost.exe there).
        $imports = @($dump | Select-String -CaseSensitive -Pattern 'DLL Name:\s*(\S+)' |
            ForEach-Object { $_.Matches[0].Groups[1].Value.ToLowerInvariant() } | Sort-Object -Unique)
        if ($imports.Count -eq 0) { throw "no imports read from $($image.Name) (llvm-objdump failed?)" }
        foreach ($import in $imports) {
            if ($import -notmatch $system -and $shipped -notcontains $import) { $missing += "$($image.Name) -> $import" }
        }
    }
    if ($missing.Count -gt 0) { throw "imports neither shipped nor part of Windows: $($missing -join '; ')" }
    Write-Host 'imports: every DLL is shipped or part of Windows'
} else {
    Write-Warning "llvm-objdump not found ($objdump): imports not checked"
}

# --- checksums, zip --------------------------------------------------------------------------------
$sums = Get-ChildItem -LiteralPath $stage -Recurse -File | Sort-Object FullName | ForEach-Object {
    '{0}  {1}' -f (Get-Sha256 $_.FullName), $_.FullName.Substring($stage.Length + 1).Replace('\', '/') }
Add-StagedText 'SHA256SUMS.txt' (($sums -join "`r`n") + "`r`n")

$total = (Get-ChildItem -LiteralPath $stage -Recurse -File | Measure-Object Length -Sum).Sum
Write-Host ("staged: {0} ({1} files, {2:N0} MB)" -f $stage, $placed.Count, ($total / 1MB))
if (-not $NoZip) {
    Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
    # The staged folder's contents at the top of the zip (recomplauncher.json beside SB3Utage.exe), or in that folder.
    [IO.Compression.ZipFile]::CreateFromDirectory($stage, $zip, [IO.Compression.CompressionLevel]::Optimal, [bool]$TopFolder)
    $top = if ($TopFolder) { "$name/" } else { '' }
    $zipRead = [IO.Compression.ZipFile]::OpenRead($zip)
    try { $manifestInZip = @($zipRead.Entries | Where-Object { $_.FullName.Replace('\', '/') -eq "${top}recomplauncher.json" }).Count }
    finally { $zipRead.Dispose() }
    if ($manifestInZip -ne 1) { throw "recomplauncher.json is not at ${top}recomplauncher.json in the zip" }
    $zipSha = Get-Sha256 $zip
    [IO.File]::WriteAllText("$zip.sha256", "$zipSha  $(Split-Path -Leaf $zip)`n")
    Write-Host ("zip: {0} ({1:N0} MB) sha256 {2}" -f $zip, ((Get-Item -LiteralPath $zip).Length / 1MB), $zipSha)
}
Write-Host 'Nothing was published. Release steps: see report.md (Release plan).'
