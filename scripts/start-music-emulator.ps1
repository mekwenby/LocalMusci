param([int]$Port=5584)
$ErrorActionPreference='Stop'
$musicProjectRoot=Split-Path -Parent $PSScriptRoot
$musicSdkLine=Get-Content -LiteralPath (Join-Path $musicProjectRoot 'local.properties') | Where-Object { $_ -match '^sdk.dir=' } | Select-Object -First 1
$musicSdkPath=$musicSdkLine.Substring(8).Replace('\\','\').Replace('\:',':')
$musicAvdHome=Join-Path $musicProjectRoot '.cache/music-emulator/avds'
$musicAvdPath=Join-Path $musicAvdHome 'car-music-qa.avd'
$musicEmulator=Join-Path $musicSdkPath 'emulator/emulator.exe'
$musicAvdManager=Join-Path $musicSdkPath 'cmdline-tools/latest/bin/avdmanager.bat'
$musicPriorAvdHome=$env:ANDROID_AVD_HOME
try {
    New-Item -ItemType Directory -Force -Path $musicAvdHome | Out-Null
    $env:ANDROID_AVD_HOME=$musicAvdHome
    if (-not (Test-Path -LiteralPath (Join-Path $musicAvdPath 'config.ini'))) {
        'no' | & $musicAvdManager create avd --name car-music-qa --package 'system-images;android-36;google_apis;x86_64' --path $musicAvdPath --device 'pixel_7'
        if ($LASTEXITCODE -ne 0) { throw 'Music QA AVD creation failed.' }
        $musicConfigPath=Join-Path $musicAvdPath 'config.ini'
        $musicConfig=Get-Content -LiteralPath $musicConfigPath | Where-Object { $_ -notmatch '^(hw.lcd.width|hw.lcd.height|hw.lcd.density|skin.name|skin.path|hw.ramSize|disk.dataPartition.size)=' }
        $musicConfig += @('hw.lcd.width=1440','hw.lcd.height=1920','hw.lcd.density=240','skin.name=1440x1920','skin.path=_no_skin','hw.ramSize=2048','disk.dataPartition.size=3G')
        $musicConfig | Set-Content -LiteralPath $musicConfigPath -Encoding utf8NoBOM
    }
    # The AVD selector stores an absolute path; refresh it after moving the project.
    $musicAvdIni=Join-Path $musicAvdHome 'car-music-qa.ini'
    $musicAvdReference="avd.ini.encoding=UTF-8`npath=$musicAvdPath`ntarget=android-36`n"
    [IO.File]::WriteAllText($musicAvdIni,$musicAvdReference,[Text.UTF8Encoding]::new($false))
    $musicEmulatorArgs=@('-avd','car-music-qa','-port',"$Port",'-no-window','-no-audio','-no-boot-anim','-no-snapshot','-gpu','swiftshader_indirect')
    $musicProcess=Start-Process -FilePath $musicEmulator -ArgumentList $musicEmulatorArgs -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $musicProjectRoot '.cache/music-emulator/stdout.log') -RedirectStandardError (Join-Path $musicProjectRoot '.cache/music-emulator/stderr.log')
    Write-Output "Started isolated music QA emulator: emulator-$Port, PID $($musicProcess.Id), 1440x1920, API 36"
} finally { $env:ANDROID_AVD_HOME=$musicPriorAvdHome }
