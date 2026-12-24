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
# Gradle processResources 会把注入文件复制到 build/resources：源码树清理后这里也可能残留一份，同样要清
$clientIdBuildOut = Join-Path $root 'ui\build\resources\main\com\yjx\launcher\ui\client-id.properties'
$uiJar = Join-Path $InputDir $MainJar
$clientIdEntry = 'com/yjx/launcher/ui/client-id.properties'
$clientId = $null
$clientIdSource = $null
if ($env:NPL_CLIENT_ID -and $env:NPL_CLIENT_ID.Trim()) {
    $clientId = $env:NPL_CLIENT_ID.Trim()
    $clientIdSource = '环境变量 NPL_CLIENT_ID'
} elseif (Test-Path (Join-Path $root 'secrets\client-id.txt')) {
    $clientId = (Get-Content (Join-Path $root 'secrets\client-id.txt') -Raw).Trim()
    $clientIdSource = 'secrets\client-id.txt'
}
if ($clientId) {
    $clientId = $clientId.TrimStart([char]0xFEFF).Trim()
    # Azure 应用客户端 ID 是 GUID；只放行安全字符，避免换行 / properties 特殊字符破坏注入文件
    if ($clientId -notmatch '^[A-Za-z0-9][A-Za-z0-9._~-]*$') {
        throw 'client_id 格式不合法：只允许字母、数字和 . _ ~ -（Azure 应用客户端 ID 为 GUID）'
    }
}

try {
    # 上一次打包若被强杀（没跑到 finally），源码树 / build/resources 里可能残留注入文件。
    # 先无条件清掉：否则「未提供 client_id」的公开构建会把它悄悄打进 jar。
    if ((Test-Path $clientIdOut) -or (Test-Path $clientIdBuildOut)) {
        foreach ($stale in @($clientIdOut, $clientIdBuildOut)) {
            if (Test-Path $stale) { Remove-Item -Path $stale -Force }
        }
        Write-Host '      发现上次构建残留的 client-id.properties，已清除' -ForegroundColor Yellow
    }

    if ($clientId) {
        New-Item -ItemType Directory -Path (Split-Path $clientIdOut -Parent) -Force | Out-Null
        # 必须写「无 BOM 的 UTF-8」：Windows PowerShell 5.1 的 Set-Content -Encoding UTF8 会写 BOM，
        # 而启动器用 Properties.load(InputStream) 读，BOM 会粘在键名上导致 clientId 读不到。
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::WriteAllText($clientIdOut, "clientId=$clientId`n", $utf8NoBom)
        Write-Host "      已注入 client_id（来源：$clientIdSource）" -ForegroundColor DarkGray
    } else {
        Write-Host '      未提供 client_id（secrets\client-id.txt 或 NPL_CLIENT_ID），正版登录需用户自己填' -ForegroundColor DarkGray
    }

    Write-Host '[1/4] 构建 ui 发行目录...' -ForegroundColor Cyan
    # 只有本次确实要注入时才允许 ui 构建把 client-id.properties 打进 jar（见 ui\build.gradle.kts 的守卫）
    $gradleArgs = ':ui:installDist --console=plain -q'
    if ($clientId) { $gradleArgs += ' -PnplAllowClientIdInjection=true' }
    & cmd /c "gradle $gradleArgs"
    if ($LASTEXITCODE -ne 0) { throw 'gradle 构建失败' }

    if (-not (Test-Path $InputDir)) { throw "找不到 $InputDir" }
    if (-not (Test-Path $uiJar)) { throw "找不到 $uiJar" }

    # ===== 产物校验（不打印 ID 本身）=====
    # 公开版：jar 里绝不能有 client-id.properties；私人版：必须真的打进去了，且内容与本次提供的 ID 一致。
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($uiJar)
    try {
        $entry = $zip.GetEntry($clientIdEntry)
        if ($clientId) {
            $ok = $false
            if ($entry) {
                $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
                try { $packed = $reader.ReadToEnd() } finally { $reader.Dispose() }
                $ok = ($packed.Trim() -eq "clientId=$clientId")
            }
            if (-not $ok) { throw "client_id 注入校验失败：$uiJar 里没有匹配的 client-id.properties" }
            Write-Host '      已校验：client_id 已注入产物 jar' -ForegroundColor DarkGray
        } elseif ($entry) {
            throw "公开构建校验失败：$uiJar 里含有 client-id.properties，拒绝继续打包"
        } else {
            Write-Host '      已校验：公开版产物 jar 不含 client-id.properties' -ForegroundColor DarkGray
        }
    } finally {
        $zip.Dispose()
    }

    # jar 已生成并校验，注入文件不再需要（jpackage 只读 InputDir）：立刻删掉，缩短它在磁盘上的停留时间
    if ($clientId) {
        foreach ($p in @($clientIdOut, $clientIdBuildOut)) {
            if (Test-Path $p) { Remove-Item -Path $p -Force }
        }
        Write-Host '      已清理临时 client-id.properties（源码树不含 ID）' -ForegroundColor DarkGray
    }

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
    # 任何失败路径（gradle 失败 / 校验失败 / jpackage 失败 / 抛异常）都会走到这里：源码树里永远不留下 client_id
    $leftover = @($clientIdOut, $clientIdBuildOut) | Where-Object { Test-Path $_ }
    if ($leftover) {
        foreach ($p in $leftover) { Remove-Item -Path $p -Force -ErrorAction SilentlyContinue }
        $stillThere = @($clientIdOut, $clientIdBuildOut) | Where-Object { Test-Path $_ }
        if ($stillThere) {
            Write-Warning ("清理失败：请手动删除 " + ($stillThere -join '、') + "（其中含 client_id）")
        } else {
            Write-Host '      已清理临时 client-id.properties（源码树不含 ID）' -ForegroundColor DarkGray
        }
    }
}
