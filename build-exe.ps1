# 打包 YLauncher 为免安装绿色版（exe + 内置 JRE）
# 用法：powershell -ExecutionPolicy Bypass -File build-exe.ps1
# 产物：dist\YLauncher\ （整个目录可拷走，双击 YLauncher.exe 运行）

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
Set-Location $root

$env:JAVA_HOME = 'D:\dev\java17'
$env:Path = "D:\dev\java17\bin;D:\dev\gradle-8.14.3\bin;" + $env:Path

$AppName = 'YLauncher'
$AppVersion = '0.1.0'
$Vendor = 'YJX'
$DistDir = Join-Path $root 'dist'
$InputDir = Join-Path $root 'ui\build\install\ui\lib'
$MainJar = 'ui-0.1.0.jar'
$MainClass = 'com.yjx.launcher.ui.Launcher'
$IconPath = Join-Path $root 'assets\app.ico'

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
