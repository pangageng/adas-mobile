<#
.SYNOPSIS  Pasang CustomAdasApp ke Topway TS10s via ADB wireless (port 44867) lalu jalankan.
.EXAMPLE   powershell -File scripts\install.ps1 -Device 192.168.1.10:44867
.EXAMPLE   powershell -File scripts\install.ps1 -Device 192.168.1.10:44867 -Build -Release
#>
param(
    [string]$Device = "192.168.1.10:44867",
    [switch]$Build,
    [switch]$Release
)
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Pkg = "com.customadas.teslakw"
$Variant = if ($Release) { "release" } else { "debug" }

if ($Build) {
    Push-Location $Root
    try {
        $task = if ($Release) { "assembleHeadunitRelease" } else { "assembleHeadunitDebug" }
        & .\gradlew.bat $task
        if ($LASTEXITCODE -ne 0) { throw "Build gagal" }
    } finally { Pop-Location }
}

$apk = Get-ChildItem (Join-Path $Root "app\build\outputs\apk\headunit\$Variant") -Filter *.apk -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $apk) { throw "APK $Variant belum ada. Jalankan dengan -Build." }

Write-Host "Menghubungkan $Device ..."
adb connect $Device | Write-Host
$state = (adb -s $Device get-state 2>$null)
if ($state -ne "device") { throw "Perangkat $Device tidak siap (state='$state'). Aktifkan ADB wireless di TS10s." }

$abi = (adb -s $Device shell getprop ro.product.cpu.abilist).Trim()
Write-Host "ABI perangkat: $abi"
if ($abi -notmatch "armeabi-v7a") { Write-Warning "Perangkat tidak melaporkan armeabi-v7a — lib native 32-bit bisa gagal dimuat." }

Write-Host "Memasang $($apk.Name) ..."
adb -s $Device install -r -g $apk.FullName
if ($LASTEXITCODE -ne 0) { throw "adb install gagal" }

adb -s $Device shell am start -n "$Pkg/com.customadas.MainActivity" | Write-Host
Write-Host "Selesai. Pantau log: powershell -File scripts\logcat_jni.ps1 -Device $Device" -ForegroundColor Green
