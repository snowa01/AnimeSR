$ErrorActionPreference = 'Stop'
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = "$env:USERPROFILE\.jdks\temurin-17"
}
if (-not $env:ANDROID_HOME) {
    $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
}
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"

Write-Host "[1/3] Building Mirror Player Debug APK..." -ForegroundColor Cyan
& .\gradlew.bat :app:assembleDebug --no-daemon

Write-Host "[2/3] Installing Mirror_Player.apk to connected Android device..." -ForegroundColor Cyan
& $adb install -r app\build\outputs\apk\debug\Mirror_Player.apk

Write-Host "[3/3] Launching Mirror Player..." -ForegroundColor Cyan
& $adb shell am start -n com.mirror.player/com.xring.player.MainActivity
Write-Host "Done!" -ForegroundColor Green
