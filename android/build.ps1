# 构建远程节点 APK：EasyTier 内核 + 进程内 sshd + 网页壳
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$libs = "$root\libs"
$et   = "F:\data\dev\other\EasyTier\target\aarch64-linux-android\release"
$sdk  = "D:\Android\Sdk"
$bt   = "$sdk\build-tools\36.0.0"
$jar  = "$sdk\platforms\android-36\android.jar"
$jbr  = "D:\android-studio\jbr\bin"
$zip  = "D:\Program Files\Git\usr\bin\zip.exe"

$out = "$root\out"
Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$out\classes", "$out\dex", "$root\lib\arm64-v8a" | Out-Null

Copy-Item "$et\libeasytier_android_jni.so" "$root\lib\arm64-v8a\" -Force
Copy-Item "$et\libeasytier_ffi.so" "$root\lib\arm64-v8a\" -Force
Write-Host "[1/6] 两个 so 已就位"

& "$bt\aapt2.exe" compile --dir "$root\res" -o "$out\res.zip"
if (-not (Test-Path "$out\res.zip")) { throw "aapt2 compile 失败" }

& "$bt\aapt2.exe" link -o "$out\base.apk" -I $jar --manifest "$root\AndroidManifest.xml" `
    --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name "1.0" `
    --java "$out\gen" "$out\res.zip"
if (-not (Test-Path "$out\base.apk")) { throw "aapt2 link 失败" }

$cp = (@($jar, "$libs\sshd-core-2.12.1.jar", "$libs\sshd-common-2.12.1.jar", "$libs\sshd-sftp-2.12.1.jar", "$libs\slf4j-api-1.7.36.jar", "$libs\zxing-core-3.5.3.jar") -join ';')
$sources = Get-ChildItem "$root\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$gen = Get-ChildItem "$out\gen" -Recurse -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }
& "$jbr\javac.exe" -encoding UTF-8 -nowarn -source 11 -target 11 -classpath $cp -d "$out\classes" ($sources + $gen)
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }
Write-Host "[2/6] Java 编译完成"

# 逐个 class 拼进命令行会超过 Windows 批处理长度限制，先打成一个 jar 再交给 d8。
& "$jbr\jar.exe" cf "$out\classes.jar" -C "$out\classes" .
& "$bt\d8.bat" --min-api 29 --output "$out\dex" --lib $jar `
    "$libs\sshd-core-2.12.1.jar" "$libs\sshd-common-2.12.1.jar" "$libs\sshd-sftp-2.12.1.jar" "$libs\slf4j-api-1.7.36.jar" "$libs\zxing-core-3.5.3.jar" "$out\classes.jar"
if (-not (Test-Path "$out\dex\classes.dex")) { throw "d8 失败" }
Write-Host "[3/6] dex 生成完成"

Push-Location "$out\dex"
Get-ChildItem *.dex | ForEach-Object { & $zip -q "$out\base.apk" $_.Name }
Pop-Location
Push-Location $root
Get-ChildItem "lib\arm64-v8a\*.so" | ForEach-Object { & $zip -q -0 "$out\base.apk" "lib/arm64-v8a/$($_.Name)" }
Pop-Location
Write-Host "[4/6] dex 与 so 已写入 APK"

& "$bt\zipalign.exe" -f -p 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

$ks = "$root\debug.jks"
if (-not (Test-Path $ks)) {
    & "$jbr\keytool.exe" -genkeypair -keystore $ks -alias androiddebugkey -keyalg RSA -keysize 2048 `
        -validity 10000 -storepass android -keypass android -dname "CN=Remote Peers,O=DSH,C=CN"
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android --out "$out\remote-peers-mobile.apk" "$out\aligned.apk"
if (-not (Test-Path "$out\remote-peers-mobile.apk")) { throw "apksigner 失败" }
Write-Host "[5/6] 签名完成"
Write-Host "[6/6] $out\remote-peers-mobile.apk ($([math]::Round((Get-Item "$out\remote-peers-mobile.apk").Length / 1MB, 2)) MB)"
