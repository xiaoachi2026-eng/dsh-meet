# build.ps1 —— 无 Gradle 构建 APK（Windows）
# 用法:  powershell -ExecutionPolicy Bypass -File build.ps1
# 前置:  JDK17 在 PATH；设置 ANDROID_SDK 指向含 platforms/build-tools 的 SDK
param(
    [string]$Sdk = $env:ANDROID_SDK,
    [string]$Version = ""
)

$ErrorActionPreference = 'Continue'  # 原生工具往 stderr 写警告，Stop 会误判为失败
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not (Test-Path $Sdk)) { throw "找不到 Android SDK：请把 ANDROID_SDK 指向含 platforms/ 和 build-tools/ 的目录（当前: $Sdk）" }

# 自动找 android.jar / build-tools
$androidJar = (Get-ChildItem $Sdk -Recurse -Filter android.jar | Select-Object -First 1).FullName
$btDir = (Get-ChildItem $Sdk -Recurse -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'lib\d8.jar') } | Select-Object -First 1).FullName
if (-not $androidJar) { throw "SDK 里没有 android.jar" }
if (-not $btDir) { throw "SDK 里没有 build-tools（缺 lib\d8.jar）" }

Write-Output "SDK     : $Sdk"
Write-Output "android : $androidJar"
Write-Output "tools   : $btDir"

$build = "$root\build"
$classes = "$build\classes"
$gen = "$build\gen"
if (Test-Path $build) { Get-ChildItem $build -Recurse -File | Remove-Item -Force -ErrorAction SilentlyContinue }
New-Item -ItemType Directory -Path $classes, $gen -Force | Out-Null

# [0] 生成 BuildSecrets.java（有 build.secrets.properties 就注入，没有就用仓库里的空值模板）
$secretsFile = "$root\build.secrets.properties"
$secretsJava = "$root\src\com\dsh\chijian\BuildSecrets.java"
if (Test-Path $secretsFile) {
    Write-Output "[0/6] 注入 build.secrets.properties → BuildSecrets.java"
    $kv = @{}
    foreach ($line in Get-Content $secretsFile -Encoding UTF8) {
        $t = $line.Trim()
        if (-not $t -or $t.StartsWith('#')) { continue }
        $i = $t.IndexOf('=')
        if ($i -lt 1) { continue }
        $kv[$t.Substring(0, $i).Trim()] = $t.Substring($i + 1).Trim()
    }
    $base = $kv['base']; $tok = $kv['token']; $tls = $kv['tlsName']; $demo = $kv['demo']
    if (-not $base) { $base = '' }
    if (-not $tok) { $tok = '' }
    if (-not $tls) { $tls = '' }
    $demoBool = ($demo -eq 'true')
    $java = @"
package com.dsh.chijian;

/** 由 build.ps1 从 build.secrets.properties 生成——不要提交这个文件的真实值。 */
public final class BuildSecrets {
    public static final String BASE = "$base";
    public static final String TOKEN = "$tok";
    public static final String TLS_NAME = "$tls";
    public static final boolean DEMO = $($demoBool.ToString().ToLower());

    private BuildSecrets() {
    }
}
"@
    [System.IO.File]::WriteAllText($secretsJava, $java, (New-Object System.Text.UTF8Encoding($false)))
} else {
    Write-Output "[0/6] 没有 build.secrets.properties，使用仓库里的 BuildSecrets 空值模板"
}

# [1] javac
$srcs = Get-ChildItem "$root\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
if (-not $srcs) { throw "src 里没有 .java" }
Write-Output "[1/6] javac ($($srcs.Count) 个源文件)"
# 用 @文件 传源文件列表：直接把数组拼进命令行在中文路径下会被曲解
$srcListFile = "$build\srcs.txt"
[System.IO.File]::WriteAllLines($srcListFile, [string[]]$srcs, (New-Object System.Text.UTF8Encoding($false)))
& javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $androidJar -d $classes "@$srcListFile"
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

# [2] d8
Write-Output "[2/6] d8"
$classFiles = Get-ChildItem $classes -Recurse -Filter *.class | ForEach-Object { $_.FullName }
$clsListFile = "$build\classes.txt"
[System.IO.File]::WriteAllLines($clsListFile, [string[]]$classFiles, (New-Object System.Text.UTF8Encoding($false)))
& java -cp "$btDir\lib\d8.jar" com.android.tools.r8.D8 --lib $androidJar --min-api 24 --output $classes "@$clsListFile"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

# [3] aapt2 compile
Write-Output "[3/6] aapt2 compile"
$resZip = "$build\res.zip"
$hasRes = Test-Path "$root\res"
if ($hasRes) {
    & "$btDir\aapt2.exe" compile --dir "$root\res" -o $resZip 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }
}

# [4] aapt2 link
Write-Output "[4/6] aapt2 link"
$unsigned = "$build\unsigned.apk"
$aaptArgs = @('link', '-o', $unsigned, '-I', $androidJar, '--manifest', "$root\AndroidManifest.xml", '--java', $gen)
if ($hasRes) { $aaptArgs += @($resZip) }
& "$btDir\aapt2.exe" @aaptArgs 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

# [5] 塞 dex
Write-Output "[5/6] 打包 dex"
$apk = "$build\app-unsigned.apk"
Copy-Item $unsigned $apk -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($apk, 'Update')
$dex = "$classes\classes.dex"
if (-not (Test-Path $dex)) { throw "没有生成 classes.dex" }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dex, 'classes.dex') | Out-Null
$zip.Dispose()

# [5.5] zipalign —— Android 11+ 要求 arsc/dex 4 字节对齐，否则装不上
Write-Output "[5.5/6] zipalign"
$aligned = "$build\app-aligned.apk"
& "$btDir\zipalign.exe" -f -p 4 $apk $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

# [6] 签名
Write-Output "[6/6] 签名"
$ks = "$root\meet.keystore"
if (-not (Test-Path $ks)) {
    Write-Output "  首次构建，生成签名密钥…"
    & keytool -genkeypair -keystore $ks -alias meet -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android -keypass android -dname "CN=DSH Meet, O=DSH, C=CN" 2>&1 | Out-Null
}
$out = "$root\meet.apk"
if (Test-Path $out) { Remove-Item $out -Force }
& java -cp "$btDir\lib\apksigner.jar" com.android.apksigner.ApkSignerTool sign `
    --ks $ks --ks-pass pass:android --key-pass pass:android --out $out $aligned
if ($LASTEXITCODE -ne 0) { throw "签名失败" }

Write-Output ""
Write-Output ("完成: " + $out)
Write-Output ("大小: {0:N0} 字节" -f (Get-Item $out).Length)
