<#
.SYNOPSIS
    Profile-guided optimization of the Windows build from testers' runs: the instrumented "perekam" build, its zip,
    the testers' profiles checked and merged, and the PGO-use build. Local only: nothing is uploaded or published.

.DESCRIPTION
    -Step gen        configure + build the instrumented exe in generated\win-build-pgogen (-DMKW_PGO=generate).
                     It writes <data dir>\pgo\sb3utage-pgo-<utc>-<rand>.profraw + .json every 60 s and at exit
                     (runtime\src\pgo_dump_win.cpp).
    -Step package    the testers' zip (tools\u-pc-package.ps1 + tools\pgo\BACA-DULU-PGO.txt) in -OutDir, and
                     generated\b\pgo-win\<Tag>\build.json (the exe's sha256, size and PE timestamp).
    -Step reference  the build's fingerprint from one run's .profraw of that build (-Profraw): reference.json. Needed
                     once before collect: the raw header's sizes are the same in every run of one exe, so a
                     tester's file from another build is refused.
    -Step collect    the testers' zips or folders (-Inputs): only *.profraw and *.json are taken, flattened, into
                     generated\b\pgo-win\<Tag>\runs\<zip or folder name>\, then checked (tools\pgo\pgo_win.py check).
    -Step merge      the files the check passed, weighted (-Weighting tester|run|time, -MinSeconds), merged with
                     llvm-profdata into generated\b\pgo-win\<Tag>\sb3utage-win.profdata, with a summary.
    -Step use        configure + build with that profile (-DMKW_PGO=use; -Lto adds ThinLTO, which needs far more RAM at
                     link time) in generated\win-build-pgogen, the instrumented build's own folder: a static
                     function's profile name holds its source path, and the runtime's unity sources live in the build
                     folder (...\win-build-pgogen\...\Unity\unity_runtime_0_cxx.cxx). The same checkout path as the
                     instrumented build is needed for the same reason. Package it with tools\u-pc-package.ps1.

    Weighting (see pgo_win.py): tester (default) gives every tester the same say whatever their play time or PC;
    run gives every run the same; time adds the counts as they are. Runs shorter than -MinSeconds (300) are
    left out: a short run is mostly boot and menus, the 1.0.8 Android skew (InitializeDataSections x664).

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pgo-win.ps1 -Step gen
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pgo-win.ps1 -Step package -Version 1.0.9-pgogen1
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pgo-win.ps1 -Step reference -Profraw <own run>.profraw
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pgo-win.ps1 -Step collect -Inputs D:\pgo_in\*.zip
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pgo-win.ps1 -Step merge
    powershell -NoProfile -ExecutionPolicy Bypass -File tools\b-pgo-win.ps1 -Step use
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateSet('gen', 'package', 'reference', 'collect', 'merge', 'use')][string]$Step,
    # One instrumented build and its profiles: generated\b\pgo-win\<Tag>.
    [string]$Tag = 'pgogen1',
    [string]$Version = '1.0.9-pgogen1',
    [string]$OutDir = '',  # default: pc_perf\out beside the repo
    [string]$Profraw = '',
    [string[]]$Inputs = @(),
    [ValidateSet('tester', 'run', 'time')][string]$Weighting = 'tester',
    [int]$MinSeconds = 300,
    # merge: a .profdata elsewhere instead of this tag's merge (use).
    [string]$Profile = '',
    [switch]$Lto,
    [int]$Jobs = 6,
    [int]$TranslatedJobs = 2,
    [string]$Launcher = '',
    # package/reference: the instrumented build's folder when it was built elsewhere (the build laptop) and copied
    # here; gen/use always build in generated\win-build-pgogen / -pgouse of this checkout.
    [string]$GenDir = '',
    # package: the commit the instrumented exe was built from (default: this checkout's HEAD).
    [string]$Commit = '',
    [switch]$Force
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'

$root = [IO.Path]::GetFullPath((Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) '..'))
if (-not $OutDir) { $OutDir = Join-Path (Split-Path -Parent $root) 'pc_perf\out' }
$bwin = Join-Path $root 'tools\b-win.ps1'
$llvm = Join-Path $root 'third_party\llvm-mingw\bin'
$profdataTool = Join-Path $llvm 'llvm-profdata.exe'
$py = 'python'
$pgoPy = Join-Path $root 'tools\pgo\pgo_win.py'
$work = Join-Path $root "generated\b\pgo-win\$Tag"
$genDir = if ($GenDir -and $Step -in 'package', 'reference') { [IO.Path]::GetFullPath($GenDir) } else { Join-Path $root 'generated\win-build-pgogen' }
$useDir = Join-Path $root 'generated\win-build-pgogen'  # see -Step use
New-Item -ItemType Directory -Force -Path $work | Out-Null

function Invoke-Native([string]$Exe, [string[]]$Arguments) {
    $ErrorActionPreference = 'Continue'
    $out = & $Exe @Arguments 2>&1 | ForEach-Object { "$_" }
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    return @{ Code = $code; Out = $out }
}

switch ($Step) {
    'gen' {
        # In this process: arrays (-Extra) do not survive powershell -File.
        & $bwin -Mode configure -BuildDir $genDir -TranslatedJobs $TranslatedJobs -Extra @('-DMKW_PGO=generate', '-DMKW_THINLTO=OFF')
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        & $bwin -Mode build -BuildDir $genDir -Jobs $Jobs
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        "instrumented: $genDir\WiiCompiled.exe; next: -Step package"
    }
    'package' {
        $exe = Join-Path $genDir 'WiiCompiled.exe'
        if (-not (Test-Path $exe)) { throw "no instrumented build: $exe (run -Step gen)" }
        $nm = Invoke-Native (Join-Path $llvm 'llvm-nm.exe') @('--defined-only', $exe)
        if (-not ($nm.Out | Select-String -SimpleMatch '__llvm_profile_write_file' -Quiet)) {
            throw "$exe has no profile runtime: not an MKW_PGO=generate build"
        }
        $pkg = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $root 'tools\u-pc-package.ps1'),
            '-BuildDir', $genDir, '-Version', $Version, '-OutDir', $OutDir, '-StripDebug', '-KeepUnstripped',
            '-ExtraText', (Join-Path $root 'tools\pgo\BACA-DULU-PGO.txt'),
            '-Commit', $(if ($Commit) { $Commit } else { "$(& git -C $root rev-parse --short HEAD)".Trim() }))
        if ($Launcher) { $pkg += @('-Launcher', $Launcher) }
        if ($Force) { $pkg += '-Force' }
        & powershell @pkg
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        $item = Get-Item $exe
        $bytes = New-Object byte[] 4096
        $s = [IO.File]::OpenRead($exe); try { [void]$s.Read($bytes, 0, 4096) } finally { $s.Dispose() }
        $pe = [BitConverter]::ToInt32($bytes, 0x3C)
        $build = [ordered]@{
            Tag = $Tag; Version = $Version
            Commit = $(if ($Commit) { "$(& git -C $root rev-parse $Commit)".Trim() } else { "$(& git -C $root rev-parse HEAD)".Trim() })
            ExeSha256 = (Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash.ToLowerInvariant()
            ExeSize = $item.Length; PeTimestamp = [BitConverter]::ToUInt32($bytes, $pe + 8)
            Built = $item.LastWriteTime.ToString('yyyy-MM-ddTHH:mm:ssK')
            Zip = (Join-Path $OutDir "sb3utage-$Version-windows-x64.zip")
        }
        ($build | ConvertTo-Json) | Out-File (Join-Path $work 'build.json') -Encoding utf8
        "build.json: $work\build.json"
    }
    'reference' {
        if (-not $Profraw -or -not (Test-Path $Profraw)) { throw '-Profraw <a .profraw of a run of this build> is needed' }
        $exe = @('WiiCompiled.exe', 'SB3Utage.exe') | ForEach-Object { Join-Path $genDir $_ } | Where-Object { Test-Path $_ } |
            Select-Object -First 1
        if (-not $exe) { throw "no WiiCompiled.exe or SB3Utage.exe in $genDir" }
        & $py -I $pgoPy reference $Profraw (Join-Path $work 'reference.json') --exe $exe
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        $check = Invoke-Native $profdataTool @('show', $Profraw)
        if ($check.Code) { $check.Out; throw "llvm-profdata cannot read $Profraw" }
        $check.Out | Select-Object -First 6
    }
    'collect' {
        if (-not (Test-Path (Join-Path $work 'reference.json'))) { throw "no $work\reference.json (run -Step reference)" }
        Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
        $runs = Join-Path $work 'runs'
        New-Item -ItemType Directory -Force -Path $runs | Out-Null
        $sources = @(foreach ($pattern in $Inputs) { Get-Item -Path $pattern })
        if (-not $sources) { throw '-Inputs: no zip or folder found' }
        foreach ($source in $sources) {
            $tester = ($source.BaseName -replace '[^0-9A-Za-z._-]', '_')
            $dest = Join-Path $runs $tester
            New-Item -ItemType Directory -Force -Path $dest | Out-Null
            $taken = 0
            if ($source.PSIsContainer) {
                foreach ($file in Get-ChildItem -LiteralPath $source.FullName -Recurse -File -Include *.profraw, *.json) {
                    Copy-Item -LiteralPath $file.FullName -Destination (Join-Path $dest $file.Name) -Force; ++$taken
                }
            } else {
                # Untrusted archive: only the two kinds of file, by their own names (no folders kept, so no path
                # in the zip can point outside $dest).
                $zip = [IO.Compression.ZipFile]::OpenRead($source.FullName)
                try {
                    foreach ($entry in $zip.Entries) {
                        $leaf = [IO.Path]::GetFileName($entry.FullName.Replace('\', '/'))
                        if ($leaf -notmatch '^[0-9A-Za-z._-]+\.(profraw|json)$') { continue }
                        if ($entry.Length -gt 2GB) { Write-Warning "skipped (too big): $($entry.FullName)"; continue }
                        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $dest $leaf), $true); ++$taken
                    }
                } finally { $zip.Dispose() }
            }
            "{0}: {1} files -> {2}" -f $source.Name, $taken, $dest
        }
        $files = @(Get-ChildItem -LiteralPath $runs -Recurse -File -Filter *.profraw | ForEach-Object FullName)
        & $py -I $pgoPy check (Join-Path $work 'reference.json') @files --min-seconds $MinSeconds --json (Join-Path $work 'checked.json')
    }
    'merge' {
        $checked = Join-Path $work 'checked.json'
        if (-not (Test-Path $checked)) { throw "no $checked (run -Step collect)" }
        $ok = @((Get-Content $checked -Raw | ConvertFrom-Json) | Where-Object { $_.ok })
        if (-not $ok) { throw 'no usable profile' }
        foreach ($r in $ok) {
            # The total count of each run, for the weights.
            $show = Invoke-Native $profdataTool @('show', '--detailed-summary', $r.path)
            if ($show.Code) { $show.Out; throw "llvm-profdata cannot read $($r.path)" }
            $total = ($show.Out | Select-String -Pattern '^\s*Total count:\s*(\d+)' | Select-Object -First 1)
            $value = if ($total) { $total.Matches[0].Groups[1].Value } else { '0' }
            [IO.File]::WriteAllText("$($r.path).total", $value)
        }
        $weights = Join-Path $work 'weights.txt'
        & $py -I $pgoPy weights $checked $Weighting $weights
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        $out = Join-Path $work 'sb3utage-win.profdata'
        $mergeArgs = @('merge', '-o', $out) + @(Get-Content $weights | Where-Object { $_ } | ForEach-Object { "--weighted-input=$_" })
        $m = Invoke-Native $profdataTool $mergeArgs
        $m.Out | Select-Object -Last 10
        if ($m.Code) { throw "llvm-profdata merge failed ($($m.Code))" }
        $summary = Invoke-Native $profdataTool @('show', '--detailed-summary', $out)
        $summary.Out | Out-File (Join-Path $work 'summary.txt') -Encoding utf8
        $summary.Out | Select-Object -First 12
        ('{0:N1} MB {1}' -f ((Get-Item $out).Length / 1MB), $out)
    }
    'use' {
        $profileFile = if ($Profile) { $Profile } else { Join-Path $work 'sb3utage-win.profdata' }
        if (-not (Test-Path $profileFile)) { throw "missing $profileFile (run -Step merge)" }
        $p = [IO.Path]::GetFullPath($profileFile).Replace('\', '/')
        # Not $lto: PowerShell names ignore case, and 'ON' cannot go into the [switch] $Lto.
        $thinLto = if ($Lto) { 'ON' } else { 'OFF' }
        & $bwin -Mode configure -BuildDir $useDir -TranslatedJobs $TranslatedJobs `
            -Extra @('-DMKW_PGO=use', "-DMKW_PGO_PROFILE=$p", "-DMKW_THINLTO=$thinLto")
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        # ninja does not track the .profdata: objects of an older profile would stay.
        & (Join-Path $root 'third_party\ninja\ninja.exe') -C $useDir -t clean | Out-Null
        & $bwin -Mode build -BuildDir $useDir -Jobs $Jobs
        if ($LASTEXITCODE) { exit $LASTEXITCODE }
        "PGO build: $useDir\WiiCompiled.exe (profile $p); package it with tools\u-pc-package.ps1 -BuildDir $useDir"
    }
}
