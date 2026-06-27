# Pull ALL room scans from the connected Quest to .\quest_scans on the PC.
# Usage:  powershell -ExecutionPolicy Bypass -File tools\pull_quest_scans.ps1
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$pkg = "com.DefaultCompany.QuestRoomScan"
$src = "/sdcard/Android/data/$pkg/files"
$dst = Join-Path (Get-Location) "quest_scans"
New-Item -ItemType Directory -Force -Path $dst | Out-Null

Write-Host "Scans on headset:" -ForegroundColor Cyan
& $adb shell ls -l $src 2>$null | Select-String "roomscan_"

& $adb pull $src $dst
Write-Host "`nPulled to: $dst" -ForegroundColor Green
Get-ChildItem $dst -Recurse -Include *.obj, *.ply |
    Sort-Object LastWriteTime -Descending |
    Select-Object Name, @{n = "KB"; e = { [math]::Round($_.Length / 1KB, 1) } }, LastWriteTime |
    Format-Table -AutoSize
