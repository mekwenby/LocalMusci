# Create a distinct signing identity, then verify and deliver the local-music APK.
param(
    [string]$OutputDirectory='artifacts/music',
    [switch]$RequireExistingSigning
)
$ErrorActionPreference='Stop'
$musicProjectRoot=Split-Path -Parent $PSScriptRoot
$musicDeliveryDir=if ([IO.Path]::IsPathRooted($OutputDirectory)) { [IO.Path]::GetFullPath($OutputDirectory) } else { [IO.Path]::GetFullPath((Join-Path $musicProjectRoot $OutputDirectory)) }
Push-Location $musicProjectRoot
try {
    $musicSigningDir=Join-Path $musicProjectRoot '.signing'
    $musicKeyPath=Join-Path $musicSigningDir 'local-music-release.p12'
    $musicPropertiesPath=Join-Path $musicSigningDir 'music-release.properties'
    $musicHasKey=Test-Path -LiteralPath $musicKeyPath
    $musicHasProperties=Test-Path -LiteralPath $musicPropertiesPath
    if ($env:MUSIC_STORE_FILE) {
        if (-not (Test-Path -LiteralPath $env:MUSIC_STORE_FILE)) { throw 'MUSIC_STORE_FILE does not exist.' }
        $musicHasKey=$true; $musicHasProperties=$true
    }
    if ($musicHasKey -xor $musicHasProperties) { throw 'Incomplete music signing configuration; restore the matching signing files.' }
    if ($RequireExistingSigning -and (-not $musicHasKey)) { throw 'Existing music signing configuration is required; refusing to generate a new key.' }
    if (-not $musicHasKey) {
        New-Item -ItemType Directory -Force -Path $musicSigningDir | Out-Null
        $musicKeytool=(Get-Command keytool.exe -ErrorAction Stop).Source
        $musicPassword=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
        try {
            [Environment]::SetEnvironmentVariable('LOCAL_MUSIC_RELEASE_PASSWORD',$musicPassword,'Process')
            & $musicKeytool -genkeypair -noprompt -keystore $musicKeyPath -storetype PKCS12 -alias local-music -keyalg RSA -keysize 3072 -sigalg SHA256withRSA -validity 10000 -dname 'CN=LocalMusic Release' -storepass:env LOCAL_MUSIC_RELEASE_PASSWORD -keypass:env LOCAL_MUSIC_RELEASE_PASSWORD
            if ($LASTEXITCODE -ne 0) { throw 'Music release key generation failed.' }
            $musicProperties="storeFile=.signing/local-music-release.p12`nstorePassword=$musicPassword`nkeyAlias=local-music`nkeyPassword=$musicPassword`n"
            [IO.File]::WriteAllText($musicPropertiesPath,$musicProperties,[Text.UTF8Encoding]::new($false))
        } finally {
            [Environment]::SetEnvironmentVariable('LOCAL_MUSIC_RELEASE_PASSWORD',$null,'Process')
            $musicPassword=$null; $musicProperties=$null
        }
        Write-Output 'Created persistent music signing identity locally.'
    } else { Write-Output 'Reusing existing music signing identity.' }
    & .\gradlew.bat :music:assembleRelease :music:testReleaseUnitTest :music:lintRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Music release build or checks failed.' }
    $musicSdkPath=$env:ANDROID_HOME
    if (-not $musicSdkPath) { $musicSdkPath=$env:ANDROID_SDK_ROOT }
    if (-not $musicSdkPath -and (Test-Path -LiteralPath 'local.properties')) {
        $musicSdkLine=Get-Content -LiteralPath 'local.properties' | Where-Object { $_ -match '^sdk.dir=' } | Select-Object -First 1
        if ($musicSdkLine) { $musicSdkPath=$musicSdkLine.Substring(8).Replace('\\','\').Replace('\:',':') }
    }
    if (-not $musicSdkPath) { throw 'Android SDK path not found (set ANDROID_HOME, ANDROID_SDK_ROOT or local.properties).' }
    $musicBuildTools=Join-Path $musicSdkPath 'build-tools/35.0.0'
    $musicMetadata=Get-Content -LiteralPath 'music/build/outputs/apk/release/output-metadata.json' -Raw | ConvertFrom-Json
    $musicElement=$musicMetadata.elements[0]
    $musicApk=Join-Path $musicProjectRoot ('music/build/outputs/apk/release/'+$musicElement.outputFile)
    $musicSignature=& (Join-Path $musicBuildTools 'apksigner.bat') verify --verbose --print-certs $musicApk
    if ($LASTEXITCODE -ne 0) { throw 'Music APK signature check failed.' }
    $musicSignatureText=$musicSignature -join "`n"
    if ($musicSignatureText -notmatch 'CN=LocalMusic Release' -or $musicSignatureText -match 'CN=Android Debug') { throw 'Unexpected music release signer.' }
    & (Join-Path $musicBuildTools 'zipalign.exe') -c -P 16 4 $musicApk
    if ($LASTEXITCODE -ne 0) { throw 'Music APK alignment failed.' }
    $musicBadging=& (Join-Path $musicBuildTools 'aapt.exe') dump badging $musicApk
    $musicBadgingText=$musicBadging -join "`n"
    if ($LASTEXITCODE -ne 0 -or $musicBadgingText -notmatch "package: name='com.mek.carmusic'" -or $musicBadgingText -match 'application-debuggable') { throw 'Music APK manifest identity check failed.' }
    if ($musicBadgingText -notmatch "sdkVersion:'30'" -or $musicBadgingText -notmatch "targetSdkVersion:'35'") { throw 'Music APK SDK range check failed.' }
    if ($musicBadgingText -notmatch "uses-permission: name='android.permission.INTERNET'") { throw 'Update check requires the INTERNET permission.' }
    if ($musicBadgingText -notmatch "uses-permission: name='android.permission.REQUEST_INSTALL_PACKAGES'") { throw 'In-app update requires the REQUEST_INSTALL_PACKAGES permission.' }
    $musicZip=[IO.Compression.ZipFile]::OpenRead($musicApk)
    try {
        if (@($musicZip.Entries | Where-Object { $_.FullName -match '\.(p12|jks|keystore)$|music-release\.properties$|music-fixtures/' }).Count) { throw 'Signing or test-only material in production APK.' }
    } finally { $musicZip.Dispose() }
    $musicFailures=0; $musicTests=0
    Get-ChildItem -LiteralPath 'music/build/test-results/testReleaseUnitTest' -Filter 'TEST-*.xml' | ForEach-Object {
        [xml]$musicTestXml=Get-Content -LiteralPath $_.FullName -Raw
        $musicFailures += [int]$musicTestXml.testsuite.failures + [int]$musicTestXml.testsuite.errors
        $musicTests += [int]$musicTestXml.testsuite.tests
    }
    if ($musicFailures -ne 0 -or $musicTests -eq 0) { throw 'Music release unit tests are missing or failing.' }
    New-Item -ItemType Directory -Force -Path $musicDeliveryDir | Out-Null
    $musicVersion=[string]$musicElement.versionName
    if ($musicVersion -notmatch '^[A-Za-z0-9._-]+$') { throw 'Unexpected music version.' }
    $musicDeliveryName="LocalMusic-$musicVersion-release.apk"
    $musicDeliveryPath=Join-Path $musicDeliveryDir $musicDeliveryName
    Copy-Item -LiteralPath $musicApk -Destination $musicDeliveryPath -Force
    $musicHash=(Get-FileHash -LiteralPath $musicDeliveryPath -Algorithm SHA256).Hash
    $musicCertificate=[regex]::Match($musicSignatureText,'Signer #1 certificate SHA-256 digest: ([a-fA-F0-9]+)').Groups[1].Value
    if ($env:MUSIC_CERT_SHA256 -and ($musicCertificate.ToLowerInvariant() -ne $env:MUSIC_CERT_SHA256.Trim().ToLowerInvariant())) { throw 'Music APK signing certificate does not match MUSIC_CERT_SHA256.' }
    [ordered]@{file=$musicDeliveryName;package='com.mek.carmusic';versionName=$musicVersion;versionCode=[int]$musicElement.versionCode;bytes=(Get-Item $musicDeliveryPath).Length;sha256=$musicHash;minSdk=30;targetSdk=35;themes=10;offline=$false;updateSource='github-releases';debuggable=$false;signatureVerified=$true;alignmentVerified=$true;signingCertificateSha256=$musicCertificate;unitTests=$musicTests;lintErrors=0;vehicleUsbVerified=$false} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $musicDeliveryDir 'release-delivery.json') -Encoding utf8NoBOM
    $musicSignature | Set-Content -LiteralPath (Join-Path $musicDeliveryDir 'release-signature.txt') -Encoding utf8NoBOM
    "$musicHash  $musicDeliveryName" | Set-Content -LiteralPath (Join-Path $musicDeliveryDir ($musicDeliveryName+'.sha256')) -Encoding ascii
    Write-Output "Music release ready: $musicDeliveryPath"
} finally { Pop-Location }
