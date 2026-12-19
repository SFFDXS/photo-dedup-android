param(
    [string]$Version = "1.1",
    [int]$VersionCode = 2,
    [string]$JdkPath = $(if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "" }),
    [string]$AndroidSdkPath = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "" }),
    [string]$BuildToolsVersion = $(if ($env:ANDROID_BUILD_TOOLS) { $env:ANDROID_BUILD_TOOLS } else { "35.0.1" }),
    [string]$KeystorePath = $env:ANDROID_DEBUG_KEYSTORE,
    [string]$KeystorePass = $(if ($env:ANDROID_KEYSTORE_PASS) { $env:ANDROID_KEYSTORE_PASS } else { "android" }),
    [string]$KeystoreAlias = $(if ($env:ANDROID_KEY_ALIAS) { $env:ANDROID_KEY_ALIAS } else { "androiddebugkey" }),
    [string]$KeyPass = $(if ($env:ANDROID_KEY_PASS) { $env:ANDROID_KEY_PASS } else { "android" })
)

$ErrorActionPreference = "Stop"

if (-not $JdkPath) { throw "未找到 JDK。请设置 JAVA_HOME（需要 JDK 17）或传入 -JdkPath。" }
if (-not $AndroidSdkPath) { throw "未找到 Android SDK。请设置 ANDROID_HOME 或传入 -AndroidSdkPath。" }

$Project = Split-Path -Parent $MyInvocation.MyCommand.Path
$Bt = Join-Path $AndroidSdkPath "build-tools\$BuildToolsVersion"
$AndroidJar = Join-Path $AndroidSdkPath "platforms\android-35\android.jar"
$Javac = Join-Path $JdkPath "bin\javac.exe"

if (-not (Test-Path -LiteralPath $Javac)) { throw "JAVA_HOME 不正确，找不到 javac: $Javac" }
if (-not (Test-Path -LiteralPath "$Bt\aapt2.exe")) { throw "找不到 build-tools $BuildToolsVersion，请安装 Android SDK Build-Tools $BuildToolsVersion。" }
if (-not (Test-Path -LiteralPath $AndroidJar)) { throw "找不到 android.jar，请安装 Android SDK Platform 35（android-35）。" }

if (-not $KeystorePath) {
    $KeystorePath = Join-Path $env:USERPROFILE ".android\debug.keystore"
}
if (-not (Test-Path -LiteralPath $KeystorePath)) {
    Write-Host "未找到调试签名，自动生成: $KeystorePath"
    $KeystoreDir = Split-Path -Parent $KeystorePath
    if ($KeystoreDir) { New-Item -ItemType Directory -Force -Path $KeystoreDir | Out-Null }
    & "$JdkPath\bin\keytool.exe" -genkeypair -keystore $KeystorePath -alias $KeystoreAlias -storepass $KeystorePass -keypass $KeyPass -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE -ne 0) { throw "生成调试签名失败" }
}

$env:JAVA_HOME = $JdkPath
$env:ANDROID_HOME = $AndroidSdkPath
$env:ANDROID_SDK_ROOT = $AndroidSdkPath
$env:Path = "$JdkPath\bin;$Bt;$AndroidSdkPath\platform-tools;$env:SystemRoot\System32;$env:SystemRoot;$env:Path"

# aapt2 对中文路径兼容性不好：构建工作目录放到纯英文临时目录
$Work = Join-Path $env:TEMP "photo_dedup_android_build"
if ($Work -match '[^\x00-\x7F]') {
    $Work = Join-Path $env:PUBLIC "photo_dedup_android_build"
}
if (Test-Path -LiteralPath $Work) { Remove-Item -LiteralPath $Work -Recurse -Force }
New-Item -ItemType Directory -Force -Path $Work | Out-Null
Copy-Item -LiteralPath "$Project\AndroidManifest.xml" -Destination "$Work\AndroidManifest.xml"
Copy-Item -LiteralPath "$Project\java" -Destination "$Work\java" -Recurse
Copy-Item -LiteralPath "$Project\res" -Destination "$Work\res" -Recurse

$Build = Join-Path $Work "build"
$Gen = Join-Path $Build "gen"
$Classes = Join-Path $Build "classes"
$Dex = Join-Path $Build "dex"
$Dist = Join-Path $Project "dist"
foreach ($dir in @($Build, $Gen, $Classes, $Dex, $Dist)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }

Write-Host "[1/7] aapt2 compile resources"
& "$Bt\aapt2.exe" compile --dir "$Work\res" -o "$Build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/7] aapt2 link manifest/resources"
& "$Bt\aapt2.exe" link -o "$Build\base.apk" -I "$AndroidJar" --manifest "$Work\AndroidManifest.xml" --java "$Gen" --min-sdk-version 29 --target-sdk-version 34 --version-code $VersionCode --version-name "$Version" "$Build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/7] javac"
$javaFiles = @()
$javaFiles += (Get-ChildItem -LiteralPath "$Work\java" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
$javaFiles += (Get-ChildItem -LiteralPath "$Gen" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
$javacArgs = @("-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options", "-classpath", $AndroidJar, "-d", $Classes) + $javaFiles
& "$JdkPath\bin\javac.exe" @javacArgs
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/7] jar classes"
& "$JdkPath\bin\jar.exe" cf "$Build\classes.jar" -C "$Classes" .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

Write-Host "[5/7] d8 dex"
& "$Bt\d8.bat" --release --lib "$AndroidJar" --min-api 29 --output "$Dex" "$Build\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }
if (-not (Test-Path -LiteralPath "$Dex\classes.dex")) { throw "classes.dex not generated" }

Write-Host "[6/7] package + zipalign"
Copy-Item -LiteralPath "$Build\base.apk" -Destination "$Build\unsigned.apk" -Force
& "$JdkPath\bin\jar.exe" uf "$Build\unsigned.apk" -C "$Dex" classes.dex
if ($LASTEXITCODE -ne 0) { throw "add dex failed" }
& "$Bt\zipalign.exe" -f -p 4 "$Build\unsigned.apk" "$Build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[7/7] apksigner sign"
& "$Bt\apksigner.bat" sign --ks "$KeystorePath" --ks-pass "pass:$KeystorePass" --ks-key-alias "$KeystoreAlias" --key-pass "pass:$KeyPass" --out "$Build\signed.apk" "$Build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }
& "$Bt\apksigner.bat" verify --verbose --print-certs "$Build\signed.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

$Out = Join-Path $Dist "photo-dedup-v$Version.apk"
Copy-Item -LiteralPath "$Build\signed.apk" -Destination $Out -Force
$size = (Get-Item -LiteralPath $Out).Length
Write-Host "APK built: $Out ($([Math]::Round($size / 1024.0, 1)) KB)"