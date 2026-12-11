<#
.SYNOPSIS
  Menyiapkan toolchain build CustomAdasApp di Windows: JDK 17, Android SDK 34, Gradle wrapper 8.4.

.DESCRIPTION
  Skrip ini DIJALANKAN OLEH ANDA (bukan otomatis), karena:
    - mengunduh Android command-line tools (dl.google.com) dan Gradle 8.4 (services.gradle.org)
    - meminta Anda MENYETUJUI lisensi Android SDK (sdkmanager --licenses, interaktif)

  Langkah:
    1. Cari JDK 17 (JAVA_HOME / -JdkHome / lokasi umum)
    2. Pasang Android cmdline-tools -> platform-tools, platforms;android-34, build-tools;34.0.0
    3. Tulis local.properties (sdk.dir)
    4. Unduh Gradle 8.4 (verifikasi SHA-256 resmi) ke tools\ lalu buat gradlew + wrapper jar

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1
  powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1 -JdkHome "C:\Program Files\Java\jdk-17"
  powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1 -DownloadJdk
#>
param(
    [string]$JdkHome = "",
    [switch]$DownloadJdk,
    [string]$SdkRoot = "$env:LOCALAPPDATA\Android\Sdk"
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$Tools = Join-Path $ProjectRoot "tools"
New-Item -ItemType Directory -Force $Tools | Out-Null

$CmdlineToolsUrl = "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip"
$GradleVersion = "8.4"
$GradleUrl = "https://services.gradle.org/distributions/gradle-$GradleVersion-bin.zip"

function Write-Step($msg) { Write-Host "`n=== $msg ===" -ForegroundColor Cyan }

# ---------------------------------------------------------------- 1. JDK 17
Write-Step "1/4 Mencari JDK 17"
$candidates = @()
if ($JdkHome) { $candidates += $JdkHome }
if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
$candidates += Get-ChildItem "C:\Program Files\Java", "C:\Program Files\Eclipse Adoptium", "C:\Program Files\Microsoft", "C:\Program Files\SapMachine\JDK" -Directory -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match "17" } | ForEach-Object { $_.FullName }
$candidates += "C:\Program Files\Android\Android Studio\jbr"

$candidates += Get-ChildItem $Tools -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }

# PS 5.1: "java -version 2>&1" + ErrorActionPreference=Stop melempar NativeCommandError,
# jadi versi dibaca lewat cmd /c.
function Find-Jdk17($dirs) {
    foreach ($c in $dirs) {
        $java = Join-Path $c "bin\java.exe"
        if ((Test-Path $java) -and (Test-Path (Join-Path $c "bin\javac.exe"))) {
            $ver = (cmd /c "`"$java`" -version 2>&1") | Out-String
            if ($ver -match 'version "(17|21)') { return $c }
        }
    }
    return $null
}

$jdk = Find-Jdk17 $candidates
if (-not $jdk -and $DownloadJdk) {
    # Eclipse Temurin 17 (zip portabel, tanpa installer), diverifikasi SHA-256 dari API Adoptium
    Write-Host "Mengunduh Eclipse Temurin JDK 17 (portabel, ~190 MB) ke $Tools ..."
    $meta = Invoke-RestMethod "https://api.adoptium.net/v3/assets/latest/17/hotspot?os=windows&architecture=x64&image_type=jdk&vendor=eclipse"
    $pkgInfo = $meta[0].binary.package
    $jzip = Join-Path $Tools $pkgInfo.name
    Invoke-WebRequest -Uri $pkgInfo.link -OutFile $jzip -UseBasicParsing
    $hash = (Get-FileHash $jzip -Algorithm SHA256).Hash.ToLower()
    if ($hash -ne $pkgInfo.checksum.ToLower()) { Remove-Item $jzip; throw "Checksum JDK TIDAK cocok" }
    Write-Host "Checksum JDK OK"
    Expand-Archive $jzip -DestinationPath $Tools -Force
    $jdk = Find-Jdk17 (Get-ChildItem $Tools -Directory -Filter "jdk-17*" | ForEach-Object { $_.FullName })
}
if (-not $jdk) {
    Write-Host "JDK 17 tidak ditemukan (Java 11 tidak cukup untuk AGP 8.2)." -ForegroundColor Red
    Write-Host "Jalankan ulang dengan -DownloadJdk (JDK portabel ke tools\), atau -JdkHome <path JDK 17>." -ForegroundColor Red
    exit 1
}
$env:JAVA_HOME = $jdk
$env:Path = "$jdk\bin;$env:Path"
Write-Host "JDK: $jdk"

# ---------------------------------------------------------------- 2. Android SDK
Write-Step "2/4 Android SDK di $SdkRoot"
$sdkManager = Join-Path $SdkRoot "cmdline-tools\latest\bin\sdkmanager.bat"
if (-not (Test-Path $sdkManager)) {
    $zip = Join-Path $Tools "cmdline-tools.zip"
    Write-Host "Mengunduh Android command-line tools..."
    Invoke-WebRequest -Uri $CmdlineToolsUrl -OutFile $zip -UseBasicParsing
    $tmp = Join-Path $Tools "cmdline-tools-tmp"
    if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
    Expand-Archive $zip -DestinationPath $tmp
    $dest = Join-Path $SdkRoot "cmdline-tools\latest"
    New-Item -ItemType Directory -Force (Split-Path $dest) | Out-Null
    if (Test-Path $dest) { Remove-Item -Recurse -Force $dest }
    Move-Item (Join-Path $tmp "cmdline-tools") $dest
    Remove-Item -Recurse -Force $tmp
}
$env:ANDROID_SDK_ROOT = $SdkRoot
$env:ANDROID_HOME = $SdkRoot

Write-Host "Silakan BACA dan SETUJUI lisensi Android SDK (ketik y):" -ForegroundColor Yellow
& $sdkManager --sdk_root="$SdkRoot" --licenses
& $sdkManager --sdk_root="$SdkRoot" "platform-tools" "platforms;android-34" "build-tools;34.0.0"

# ---------------------------------------------------------------- 3. local.properties
Write-Step "3/4 local.properties"
$sdkEscaped = $SdkRoot.Replace('\', '\\').Replace(':', '\:')
Set-Content -Path (Join-Path $ProjectRoot "local.properties") -Value "sdk.dir=$sdkEscaped" -Encoding ascii
Write-Host "sdk.dir=$SdkRoot"

# ---------------------------------------------------------------- 4. Gradle wrapper
Write-Step "4/4 Gradle $GradleVersion + wrapper"
$gradleHome = Join-Path $Tools "gradle-$GradleVersion"
if (-not (Test-Path (Join-Path $gradleHome "bin\gradle.bat"))) {
    $gzip = Join-Path $Tools "gradle-$GradleVersion-bin.zip"
    Invoke-WebRequest -Uri $GradleUrl -OutFile $gzip -UseBasicParsing
    # .sha256 dilayani sebagai octet-stream -> Content berupa byte[] di PS 5.1
    $raw = (Invoke-WebRequest -Uri "$GradleUrl.sha256" -UseBasicParsing).Content
    if ($raw -is [byte[]]) { $raw = [System.Text.Encoding]::ASCII.GetString($raw) }
    $expected = $raw.Trim().ToLower()
    $actual = (Get-FileHash $gzip -Algorithm SHA256).Hash.ToLower()
    if ($expected -ne $actual) {
        Remove-Item $gzip
        throw "Checksum Gradle TIDAK cocok (expected $expected, got $actual)"
    }
    Write-Host "Checksum Gradle OK"
    Expand-Archive $gzip -DestinationPath $Tools -Force
}
# JDK 17 di Windows: Selector memakai socket AF_UNIX di TEMP. Path TEMP pendek-8.3
# (mis. C:\Users\NAMA~1.XYZ\...) memicu "Unable to establish loopback connection".
$shortTmp = "C:\tmp\gradle-tmp"
New-Item -ItemType Directory -Force $shortTmp | Out-Null
$env:TEMP = $shortTmp; $env:TMP = $shortTmp
Push-Location $ProjectRoot
try {
    & (Join-Path $gradleHome "bin\gradle.bat") wrapper --gradle-version $GradleVersion --distribution-type bin
    if ($LASTEXITCODE -ne 0) { throw "gradle wrapper gagal (exit $LASTEXITCODE)" }
} finally {
    Pop-Location
}

Write-Host "`nSelesai. Cek lisensi kamera di license.properties, lalu build:" -ForegroundColor Green
Write-Host "  `$env:JAVA_HOME='$jdk'; `$env:TEMP='$shortTmp'; `$env:TMP='$shortTmp'"
Write-Host "  .\gradlew.bat testHeadunitDebugUnitTest assembleHeadunitDebug"
Write-Host "  powershell -File scripts\install.ps1 -Device 192.168.1.10:44867"
