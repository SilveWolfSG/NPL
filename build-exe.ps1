# 打包 NullPointer Launcher 为免安装绿色版（exe + 内置 JRE）
# 用法：powershell -ExecutionPolicy Bypass -File build-exe.ps1
# 产物：dist\NPL\ （整个目录可拷走，双击 NPL.exe 运行）
#
# client_id 构建注入（可选，用于「开箱即用」正版登录）：
#   把 Azure 应用注册得到的 client_id 写进 secrets\client-id.txt（一行文本），
#   或设置环境变量 NPL_CLIENT_ID，打包时会注入进包内；源码仓库里不会出现 ID。

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
Set-Location $root

# ===== Java / Gradle 路径：自动探测（不写死，换目录后照样能打包）=====
# Java：环境变量 JAVA_HOME → 常见位置（D:\java17 / D:\dev\java17 / Program Files）
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $env:JAVA_HOME = $null
    foreach ($candidate in @('D:\java17', 'D:\dev\java17',
            'C:\Program Files\Java\jdk-17', 'C:\Program Files\Eclipse Adoptium')) {
        if (Test-Path (Join-Path $candidate 'bin\java.exe')) {
            $env:JAVA_HOME = $candidate
            break
        }
    }
}
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    throw '找不到 Java 17：请设置 JAVA_HOME，或把 Java 装到 D:\java17'
}

# Gradle：常见目录 → PATH 里的 gradle
$gradleBin = $null
foreach ($g in @('D:\gradle-8.14.3\bin', 'D:\dev\gradle-8.14.3\bin')) {
    if (Test-Path (Join-Path $g 'gradle.bat')) {
        $gradleBin = $g
        break
    }
}
if (-not $gradleBin) {
    $cmd = Get-Command gradle -ErrorAction SilentlyContinue
    if ($cmd) {
        $gradleBin = Split-Path $cmd.Source -Parent
    } else {
        throw '找不到 Gradle：请把 Gradle 加到 PATH，或放到 D:\gradle-8.14.3'
    }
}
$env:Path = "$env:JAVA_HOME\bin;$gradleBin;" + $env:Path


$AppName = 'NPL'
$AppVersion = '0.1.1'
$Vendor = 'YJX'
$DistDir = Join-Path $root 'dist'
$InputDir = Join-Path $root 'ui\build\install\ui\lib'
$MainJar = 'ui-0.1.1.jar'
$MainClass = 'com.yjx.launcher.ui.Launcher'
$IconPath = Join-Path $root 'assets\app.ico'

# ===== client_id 构建注入 =====
# 来源优先级：环境变量 NPL_CLIENT_ID → secrets\client-id.txt（本地文件，已 gitignore）
$clientIdOut = Join-Path $root 'ui\src\main\resources\com\yjx\launcher\ui\client-id.properties'
$clientId = $null
$clientIdSource = $null
if ($env:NPL_CLIENT_ID -and $env:NPL_CLIENT_ID.Trim()) {
    $clientId = $env:NPL_CLIENT_ID.Trim()
    $clientIdSource = '环境变量 NPL_CLIENT_ID'
} elseif (Test-Path (Join-Path $root 'secrets\client-id.txt')) {
    $clientId = (Get-Content (Join-Path $root 'secrets\client-id.txt') -Raw).Trim()
    $clientIdSource = 'secrets\client-id.txt'
}

try {
    if ($clientId) {
        Set-Content -Path $clientIdOut -Value "clientId=$clientId" -Encoding UTF8
        Write-Host "      已注入 client_id（来源：$clientIdSource）" -ForegroundColor DarkGray
    } else {
        Write-Host '      未提供 client_id（secrets\client-id.txt 或 NPL_CLIENT_ID），正版登录需用户自己填' -ForegroundColor DarkGray
    }

    Write-Host '[1/4] 构建 ui 发行目录...' -ForegroundColor Cyan
    & cmd /c "gradle :ui:installDist --console=plain -q"
    if ($LASTEXITCODE -ne 0) { throw 'gradle 构建失败' }

    if (-not (Test-Path $InputDir)) { throw "找不到 $InputDir" }

    Write-Host '[2/4] 清理旧产物...' -ForegroundColor Cyan
    $target = Join-Path $DistDir $AppName
    if (Test-Path $target) { Remove-Item -Recurse -Force $target }

    Write-Host '[3/4] jpackage 打包中（会内置裁剪后的 JRE，约 60-90 秒）...' -ForegroundColor Cyan
    $jpackageArgs = @(
        '--type', 'app-image',
        '--name', $AppName,
        '--app-version', $AppVersion,
        '--vendor', $Vendor,
        '--input', $InputDir,
        '--main-jar', $MainJar,
        '--main-class', $MainClass,
        '--dest', $DistDir,
        '--java-options', '-Dfile.encoding=UTF-8',
        '--java-options', '-Dstdout.encoding=UTF-8'
    )
    if (Test-Path $IconPath) {
        $jpackageArgs += @('--icon', $IconPath)
        Write-Host '      使用自定义图标 assets\app.ico' -ForegroundColor DarkGray
    } else {
        Write-Host '      未找到 assets\app.ico，使用默认图标' -ForegroundColor DarkGray
    }

    & "$env:JAVA_HOME\bin\jpackage.exe" @jpackageArgs
    if ($LASTEXITCODE -ne 0) { throw 'jpackage 失败' }

    Write-Host '[4/4] 完成' -ForegroundColor Green
    $exe = Join-Path $target "$AppName.exe"
    if (Test-Path $exe) {
        $sizeMb = [math]::Round(((Get-ChildItem $target -Recurse -File | Measure-Object Length -Sum).Sum)/1MB, 1)
        Write-Host "  产物: $exe"
        Write-Host "  整包大小: $sizeMb MB"
        Write-Host '  直接双击运行，不依赖 JAVA_HOME / Gradle'
    } else {
        throw "打包结束但找不到 $exe"
    }
} finally {
    # 打包结束删掉注入文件：源码树/仓库里永远不留下 client_id
    if (Test-Path $clientIdOut) {
        Remove-Item -Path $clientIdOut -Force
        Write-Host '      已清理临时 client-id.properties（源码树不含 ID）' -ForegroundColor DarkGray
    }
}
