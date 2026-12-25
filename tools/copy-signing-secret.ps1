# Puts the installer's signing key, as GitHub's secret INSTALLER_SIGNING wants it, on the clipboard. Shows none of it and
# writes no file. It is kept out of the clipboard history (Win+V) and is gone from the clipboard after you press Enter.
#   powershell -ExecutionPolicy Bypass -File tools\copy-signing-secret.ps1
param([string]$Props = "$env:USERPROFILE\keys\echovr-installer\keystore.properties")
$ErrorActionPreference = 'Stop'
$p = @{}
foreach ($line in Get-Content -LiteralPath $Props) {
    if ($line -match '^\s*([A-Za-z]+)\s*=\s*(.*)$') { $p[$Matches[1]] = $Matches[2].Trim() }
}
foreach ($k in 'storeFile', 'storePassword', 'keyAlias', 'keyPassword') { if (-not $p[$k]) { throw "$Props has no $k" } }
$store = $p.storeFile.Replace('\\', '\').Replace('\:', ':')
$text = @("storeBase64=$([Convert]::ToBase64String([IO.File]::ReadAllBytes($store)))", "storePassword=$($p.storePassword)",
    "keyAlias=$($p.keyAlias)", "keyPassword=$($p.keyPassword)") -join "`n"
Add-Type -AssemblyName System.Windows.Forms
$data = New-Object System.Windows.Forms.DataObject
$data.SetText($text)
foreach ($f in 'CanIncludeInClipboardHistory', 'CanUploadToCloudClipboard') { $data.SetData($f, (New-Object IO.MemoryStream (, [byte[]](0, 0, 0, 0)))) }
[System.Windows.Forms.Clipboard]::SetDataObject($data, $true)
Write-Host 'Copied. Paste it on GitHub as the secret INSTALLER_SIGNING, save it there, then press Enter here to clear the clipboard.'
[void](Read-Host)
[System.Windows.Forms.Clipboard]::Clear()
Write-Host 'Clipboard cleared.'
