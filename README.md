# YLauncher

自用的 Minecraft Java 版第三方启动器。目标：**在没有官方下载入口的现在，依旧能自主下载并启动游戏**。

直连 Mojang 官方源（`piston-meta` / `piston-data` / `libraries.minecraft.net`），国内实测可用，无需依赖第三方镜像。

## 当前进度

| 功能 | 状态 |
|---|---|
| 版本清单拉取与解析 | ✅ |
| 版本 JSON 解析（arguments / libraries / rules） | ✅ |
| 平台规则判定（os.name / arch / versionRange / features） | ✅ |
| 多线程下载 + SHA1 校验 + 断点跳过 | ✅ |
| libraries 解析与 classpath 组装 | ✅ |
| 旧版本 natives 解压 | ✅（1.19+ 走 classpath，无需解压） |
| assets 索引与对象下载 | ✅ |
| log4j 配置下载 | ✅ |
| 离线账号 UUID 生成 | ✅ |
| 启动参数组装与进程启动 | ✅ |
| Java 运行时自动选择（按版本要求挑 JRE） | ✅ |
| **Fabric 安装与启动** | ✅ |
| `inheritsFrom` 版本合并 | ✅ |
| JavaFX 界面：已安装版本折叠 / 版本选择 / 切换游戏目录 | ✅ |
| 下载中心（版本按类型折叠 + 加载器联动） | ✅ |
| 自定义背景图 | ✅ |
| Forge / NeoForge 自动安装 | ❌ 需运行官方 installer |
| Mod 下载（CurseForge 镜像 + Modrinth 双源） | ✅ |
| 整合包下载 / 安装 | ⬜ 待做 |
| 微软正版登录 | 🟡 设备码流程已实现，待 Azure client_id（办卡后接 PCL 式登录框，client_id 内嵌在登录对话框里） |
| 下载源镜像切换 | ⬜ 待做 |

## 界面

左栏承载全部交互，右侧整块留给背景图（不遮挡）。

- **启动页**：正版/离线标签、头像、用户名、大「启动游戏」按钮（内含当前版本）、版本选择 / 版本设置、游戏目录、设置 / 下载中心
- **启动中/运行中**：左栏原地切换为状态区（图标、状态、版本名、进度条、当前步骤、启动进度、取消/终止游戏）
- **版本设置**：独立页面，左侧窄导航（概览 / 设置 / Mod 管理），右侧卡片：概览、快捷方式（打开版本/存档/Mod 文件夹）、高级管理
- **设置面板**：双列卡片——左列内存（自动/自定义）、GC 档位、JVM 参数、游戏参数；右列窗口大小、启动器可见性/优先级、高性能显卡、背景、主题、游戏目录
- **下载中心**：整页切换，左侧资源分类（原版游戏；Mod/整合包等占位），右侧「最新版本卡片 + 按 正式版/预览版/远古版/愚人节版 折叠」
- **加载器选择**：选定 MC 版本后才进入，Fabric 自动列出可用 loader（推荐版默认选中），Forge/NeoForge 明确标注暂不支持



## 模块结构

```
YLauncher/
├── core/   纯逻辑，无 UI 依赖
│   └── com.yjx.launcher
│       ├── env/      平台环境、FeatureSet、规则引擎
│       ├── model/    版本 JSON / list / assets 的数据结构
│       ├── net/      HTTP、下载器、Mojang 数据源
│       ├── dep/      依赖解析（classpath + 下载清单）
│       ├── args/     启动参数解析与变量替换
│       ├── install/  安装流程编排
│       ├── launch/   启动命令组装
│       └── util/     JSON / ZIP 工具
├── cli/    命令行入口，用于验证核心链路
└── ui/     JavaFX 图形界面
```

## 环境要求

- JDK 17（编译用；游戏本体按版本自带 JRE 需求，1.20.5+ 需 Java 21）
- Gradle 8.14+
- 本机已配置：`JAVA_HOME=D:\dev\java17`，`gradle` 已加入 PATH

## 构建

```powershell
gradle build
```

## 打包成免安装 exe

```powershell
powershell -ExecutionPolicy Bypass -File build-exe.ps1
```

产物 `dist\YLauncher\`：`YLauncher.exe` + 内置裁剪 JRE，约 138 MB，
整个目录拷走即可运行，**不依赖 JAVA_HOME / Gradle / WiX**。

改完代码重新跑一次脚本就能出新版，这是把构建流程固化下来，不是一次性动作。

图标由 `assets/make-icon.py` 生成（Pillow），`assets/app.ico` 是打包用的多尺寸 ico。
注意：`.ps1` 脚本必须保存为 **UTF-8 with BOM**，否则 Windows PowerShell 会按 GBK 解码中文字符串导致语法错误。

## 命令行用法

```powershell
# 列出版本
gradle :cli:run --args="list"

# 只下载
gradle :cli:run --args="install 1.20.1 --dir D:\mc-test"

# 下载并启动（离线账号）
gradle :cli:run --args="run 1.20.1 --dir D:\mc-test --username Steve"
```

也可以先 `gradle :cli:installDist`，然后直接调用 `cli\build\install\cli\bin\cli.bat`。

参数说明：

| 参数 | 说明 |
|---|---|
| `--dir <目录>` | 游戏目录，默认 `.minecraft` |
| `--username <名字>` | 离线用户名，默认当前系统用户名 |

## 目录布局

与官方 `.minecraft` 完全兼容，可与官方启动器 / PCL 共用现成实例：

```
<游戏目录>/
├── versions/<id>/<id>.json     版本描述
├── versions/<id>/<id>.jar      客户端 jar
├── libraries/                  maven 依赖
├── assets/indexes/             资源索引
└── assets/objects/             资源对象（按 hash 分桶）
```

## 启动参数变量

组装启动命令时支持以下占位符（与官方一致）：

`auth_player_name` `auth_uuid` `auth_access_token` `auth_xuid` `clientid` `user_type`
`version_name` `version_type` `game_directory` `assets_root` `assets_index_name`
`library_directory` `classpath` `classpath_separator` `natives_directory`
`launcher_name` `launcher_version` `resolution_width` `resolution_height`

## 已知限制

- 目前只支持**不带 `inheritsFrom` 的完整版本 JSON**（加载器版本需先合并父版本，尚未实现）
- 无正版登录，仅离线账号
- 下载源暂固定为官方源，尚未支持镜像切换（仅 Fabric 元数据走 BMCLAPI）
- Java 运行时优先扫描本机；缺失时会**自动下载** Temurin 到 `~/.nullpointer/jre/`

## 实测记录

| 版本 | Java 需求 | 结果 |
|---|---|---|
| 1.20.1 | 17 | ✅ 3645 文件 / 704.5 MB，进主菜单 |
| 26.3（最新正式版） | 25 | ✅ 5242 文件 / 606.8 MB，自动选中 `java-runtime-epsilon` 并进主菜单 |

## 踩过的坑

**HTTP/2 协商挂起**：`libraries.minecraft.net` 在 Java `HttpClient` 默认的 HTTP/2 下会握手成功但**不发送数据**，表现为 `.part` 文件恒为 0 字节且永不超时（curl 正常，因为它走 1.1）。解决办法是强制 `HttpClient.Version.HTTP_1_1`，并在下载器里加 3 次重试。

**合并时 natives 被吃掉**：`inheritsFrom` 合并去重的 key 如果用 `group:artifact`，会把 `org.lwjgl:lwjgl:3.3.1` 和 `org.lwjgl:lwjgl:3.3.1:natives-windows` 当成同一个库。原版 49 个 lwjgl 条目合并后只剩 7 个，启动即崩在 `Failed to load a library` / `NoClassDefFoundError: RenderSystem`。去重 key 必须带上 classifier。

**Fabric profile 没有下载地址**：官方版 JSON 有 `downloads.artifact`，但 Fabric 的 profile 只给 maven 坐标 `name` + 仓库根 `url`，需要自行拼 `group/artifact/version/artifact-version.jar`。

**meta.fabricmc.net 会卡死 Java 客户端**：curl 能下（慢），Java `HttpClient` 同步 `send` 会永久挂住（实测 449 秒不返回，`HttpRequest.timeout` 也不生效）——Cloudflare 对非浏览器 TLS 指纹的处理。改用 `sendAsync + orTimeout` 做硬超时，加载器元数据优先走 BMCLAPI 镜像（profile 0.2 秒 vs 官方 60 秒没下完）。

**增量编译残留**：`core/build/classes` 里残留源码已删除的旧 class 会导致「找不到符号」的假编译错误，先 `gradle :core:clean` 即可。

## 致谢

**[PCL (Plain Craft Launcher)](https://github.com/Meloong-Git/PCL)** —— 作者：龙腾猫跃

本项目的下载中心布局、双源搜索策略、启动参数调优、版本隔离判定等**设计思路**借鉴自 PCL。
具体包括：资源分类表的构成方式、CurseForge 与 Modrinth 双源合并去重的做法、
精调 G1GC 的参数组合、部分设置项的定义。

**代码为 Java 从零独立实现，未复制 PCL 的任何源代码。**
（PCL 是 VB.NET + WPF，本项目是 Java + JavaFX，架构与实现均不相同。）

另致谢以下数据与资源提供方：

- [Modrinth](https://modrinth.com) —— 模组数据与文件
- [CurseForge](https://www.curseforge.com) —— 模组数据（经 [BMCLAPI 镜像](https://bmclapi2.bangbang93.com) 访问）
- [BMCLAPI](https://bmclapi2.bangbang93.com) —— Fabric 元数据镜像
- [Adoptium Temurin](https://adoptium.net) / [清华镜像](https://mirrors.tuna.tsinghua.edu.cn/Adoptium/) —— JRE 自动下载源
- 微软 / Mojang 提供的官方元数据（piston-meta / piston-data）

## 免责声明

仅供个人自用。Minecraft 为 Mojang / Microsoft 商标，本项目与其无关联。
