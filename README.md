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
| 旧版本 natives 解压 | ✅（1.19+ 版本走 classpath，无需解压） |
| assets 索引与对象下载 | ✅ |
| log4j 配置下载 | ✅ |
| 离线账号 UUID 生成 | ✅ |
| 启动参数组装与进程启动 | ✅ |
| JavaFX 图形界面（可自定义背景） | 🚧 开发中 |
| 微软正版登录 | ⬜ 待做 |
| Fabric / Forge / NeoForge 安装 | ⬜ 待做 |
| 下载源镜像切换 | ⬜ 待做 |
| 多实例管理 | ⬜ 待做 |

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
- 下载源暂固定为官方源，尚未支持镜像切换

## 免责声明

仅供个人自用。Minecraft 为 Mojang / Microsoft 商标，本项目与其无关联。
