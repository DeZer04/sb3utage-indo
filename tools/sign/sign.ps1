# Signs a mod package of the project's own characters (docs/sb3umod-spec.md "Signed packages"; the app checks it in ModSign.java).
#   sign.ps1 [-Package x.sb3umod] [-Key x.private] [-Public x.public]     what isn't given is asked for with a window
# The signed package is written beside the one it was made from, which stays as it is. The key file is only read: its path is
# neither shown nor written anywhere (Windows' file window itself remembers the last folder).
param([string]$Package = '', [string]$Key = '', [string]$Public = (Join-Path $PSScriptRoot 'azai-sign.public'))
$ErrorActionPreference = 'Stop'
function Stop-Sign([string]$why) { Write-Host ''; Write-Host $why -ForegroundColor Red; Write-Host 'Tidak ada paket yang dibuat.'; exit 1 }
function Select-File([string]$title, [string]$filter) {
    Add-Type -AssemblyName System.Windows.Forms
    $d = New-Object System.Windows.Forms.OpenFileDialog
    $d.Title = $title; $d.Filter = $filter; $d.AutoUpgradeEnabled = $true
    if ($d.ShowDialog() -ne 'OK') { Stop-Sign 'Dibatalkan.' }
    $d.FileName
}
function Get-Hash256([byte[]]$b) { $h = [Security.Cryptography.SHA256]::Create(); try { -join ($h.ComputeHash($b) | ForEach-Object { $_.ToString('x2') }) } finally { $h.Dispose() } }

if (-not $Package) { $Package = Select-File 'Pilih paket mod yang akan ditandatangani' 'Paket mod (*.sb3umod)|*.sb3umod' }
$Package = (Resolve-Path -LiteralPath $Package).ProviderPath
[byte[]]$zip = [IO.File]::ReadAllBytes($Package)

# What it is: said before the key is asked for.
Add-Type -AssemblyName System.IO.Compression
try {
    $archive = New-Object IO.Compression.ZipArchive (New-Object IO.MemoryStream (, $zip)), ([IO.Compression.ZipArchiveMode]::Read)
    $reader = New-Object IO.StreamReader ($archive.GetEntry('mod.json').Open()), ([Text.Encoding]::UTF8)
    $json = $reader.ReadToEnd(); $reader.Dispose(); $archive.Dispose()
    Add-Type -AssemblyName System.Web.Extensions
    $parser = New-Object Web.Script.Serialization.JavaScriptSerializer; $parser.MaxJsonLength = [int]::MaxValue
    $mod = $parser.DeserializeObject($json)
} catch { Stop-Sign 'Ini bukan paket mod (.sb3umod), atau file-nya rusak.' }
Write-Host "Paket   : $([IO.Path]::GetFileName($Package))"
Write-Host "Isi     : $($mod['id']) versi $($mod['version']) ($($mod['name'])), $($zip.Length) byte"

# The zip's last record, whose comment becomes the signature.
$length = 160; $end = $zip.Length - 22
if ($end -lt 0 -or $zip[$end] -ne 0x50 -or $zip[$end + 1] -ne 0x4B -or $zip[$end + 2] -ne 5 -or $zip[$end + 3] -ne 6 -or $zip[$end + 20] -ne 0 -or $zip[$end + 21] -ne 0) {
    Stop-Sign 'Paket ini sudah punya tanda tangan atau komentar. Pakai paket asli yang belum ditandatangani.'
}
$zip[$end + 20] = $length

[byte[]]$spki = [Convert]::FromBase64String([IO.File]::ReadAllText($Public).Trim())
if (-not $Key) { $Key = Select-File 'Pilih kunci tanda tangan (.private)' 'Kunci (*.private)|*.private' }
try {
    $blob = [Convert]::FromBase64String([IO.File]::ReadAllText($Key).Trim())
    $cng = [Security.Cryptography.CngKey]::Import($blob, [Security.Cryptography.CngKeyBlobFormat]::Pkcs8PrivateBlob)
    [Array]::Clear($blob, 0, $blob.Length)
    $ecdsa = New-Object Security.Cryptography.ECDsaCng $cng
    $ecdsa.HashAlgorithm = [Security.Cryptography.CngAlgorithm]::Sha256
    [byte[]]$signature = $ecdsa.SignData($zip)
    $ecdsa.Dispose(); $cng.Dispose()
} catch { Stop-Sign 'Kunci ini tidak bisa dibaca. Pilih file .private yang dibuat oleh BUAT-KUNCI.' }

# Checked with the public half that is in the app, before anything is written: another key would be of no use.
$blob = [byte[]](0x45, 0x43, 0x53, 0x31, 0x20, 0, 0, 0) + $spki[($spki.Length - 64)..($spki.Length - 1)]
$check = New-Object Security.Cryptography.ECDsaCng ([Security.Cryptography.CngKey]::Import($blob, [Security.Cryptography.CngKeyBlobFormat]::EccPublicBlob))
$check.HashAlgorithm = [Security.Cryptography.CngAlgorithm]::Sha256
if ($signature.Length -ne 64 -or -not $check.VerifyData($zip, $signature)) { Stop-Sign 'Kunci ini bukan pasangan kunci yang dikenal SB3Utage.' }
$signer = (Get-Hash256 $spki).Substring(0, 16)

$comment = [Text.Encoding]::ASCII.GetBytes("SB3UMOD-SIGN 1 $signer " + (-join ($signature | ForEach-Object { $_.ToString('x2') })))
$to = [IO.Path]::Combine([IO.Path]::GetDirectoryName($Package), [IO.Path]::GetFileNameWithoutExtension($Package) + '-signed.sb3umod')
if (Test-Path -LiteralPath $to) { Stop-Sign "$([IO.Path]::GetFileName($to)) sudah ada. Pakai yang itu, atau hapus dulu." }
$out = [IO.File]::Create($to); try { $out.Write($zip, 0, $zip.Length); $out.Write($comment, 0, $comment.Length) } finally { $out.Dispose() }
Write-Host ''
Write-Host "Selesai : $([IO.Path]::GetFileName($to))" -ForegroundColor Green
Write-Host "Kunci   : $signer"
Write-Host "SHA-256 : $(Get-Hash256 ([IO.File]::ReadAllBytes($to)))"
