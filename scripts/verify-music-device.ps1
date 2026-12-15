param(
    [string]$Serial='emulator-5584',
    [string]$TestClass='',
    [string]$ReportName='device-tests-api36.txt',
    [switch]$SkipBuild
)
$ErrorActionPreference='Stop'
$musicProjectRoot=Split-Path -Parent $PSScriptRoot
Push-Location $musicProjectRoot
try {
    if ($ReportName -notmatch '^[A-Za-z0-9._-]+$') { throw 'ReportName must be a plain filename.' }
    $musicSdkLine=Get-Content -LiteralPath 'local.properties' | Where-Object { $_ -match '^sdk.dir=' } | Select-Object -First 1
    $musicSdkPath=$musicSdkLine.Substring(8).Replace('\\','\').Replace('\:',':')
    $musicAdb=Join-Path $musicSdkPath 'platform-tools/adb.exe'
    if (-not $SkipBuild) {
        & .\gradlew.bat :music:assembleDebug :music:assembleDebugAndroidTest --max-workers=2 --console=plain --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Music debug or instrumentation build failed.' }
    }
    New-Item -ItemType Directory -Force -Path 'artifacts/music' | Out-Null
    & $musicAdb -s $Serial install -r 'music/build/outputs/apk/debug/music-debug.apk'
    if ($LASTEXITCODE -ne 0) { throw 'Music app install failed.' }
    & $musicAdb -s $Serial install -r 'music/build/outputs/apk/androidTest/debug/music-debug-androidTest.apk'
    if ($LASTEXITCODE -ne 0) { throw 'Music test APK install failed.' }
    $musicInstrumentArgs=@('-s',$Serial,'shell','am','instrument','-w')
    if ($TestClass) { $musicInstrumentArgs+=@('-e','class',$TestClass) }
    $musicInstrumentArgs+='com.mek.carmusic.test/androidx.test.runner.AndroidJUnitRunner'
    $musicTestResult=& $musicAdb @musicInstrumentArgs
    $musicTestResult | Tee-Object -FilePath (Join-Path 'artifacts/music' $ReportName)
    $musicResultText=$musicTestResult -join "`n"
    if ($musicResultText -notmatch 'OK \(\d+ tests?\)' -or $musicResultText -match 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed') { throw 'Music device tests failed; inspect the saved report.' }
    & $musicAdb -s $Serial shell test -d '/sdcard/Android/data/com.mek.carmusic/files/screenshots'
    if ($LASTEXITCODE -eq 0) {
        & $musicAdb -s $Serial pull '/sdcard/Android/data/com.mek.carmusic/files/screenshots' 'artifacts/music'
        if ($LASTEXITCODE -ne 0) { throw 'Music screenshot export failed.' }
    }
    $musicApi=(& $musicAdb -s $Serial shell getprop ro.build.version.sdk).Trim()
    Write-Output "Music device checks passed on $Serial (API $musicApi); report: artifacts/music/$ReportName"
} finally { Pop-Location }
