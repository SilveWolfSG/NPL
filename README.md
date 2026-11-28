# NPL — NullPointer Launcher

自用的 Minecraft Java 版第三方启动器（Java 17 + JavaFX）。

目标：**在没有官方启动入口的现在，依旧能自主下载、安装并启动游戏**——原版、加载器、整合包、Mod，一条龙。

- 直连 Mojang 官方源（`piston-meta` / `piston-data` / `libraries.minecraft.net`），国内实测可用
- 同时内置镜像回退（BMCLAPI / Modrinth / CurseForge 镜像），下载慢或不通时自动切
- 离线 / 微软正版登录、多版本隔离、整合包一键安装

## 功能

### 下载与安装
| 功能 | 状态 |
|---|---|
| 版本清单拉取与解析（927 个版本） | ✅ |
| 版本 JSON 解析（arguments / libraries / rules） | ✅ |
| 平台规则判定（os / arch / versionRange / features） | ✅ |
| 多线程下载 + SHA1 校验 + 断点跳过 | ✅ |
| libraries 解析与 classpath 组装 | ✅ |
| 老版本 natives 解压 | ✅ |
| assets 索引与对象下载 | ✅ |
| Java 运行时自动选择 / 缺失时自动下载 Temurin | ✅ |
| 原版下载（正式版按大版本分组 1.20 / 1.21 / 26.3…） | ✅ |
| 自定义版本名称（留空自动命名，重名自动 `(1)`） | ✅ |
| Fabric 安装与启动 | ✅ |
| Forge / NeoForge 自动安装（官方 installer + 镜像 + 预下载依赖） | ✅ |
| OptiFine（BMCLAPI 查版本 → 官方安装器） | 🟡 安装器 GUI 内点 Install |
| 整合包安装（Modrinth `.mrpack`，overrides / client-overrides） | ✅ |
| 资源搜索：Modrinth + CurseForge 镜像双源 | ✅ |
| 数据包 / 资源包 / 光影包 | 🟡 数据包已接入，资源包/光影包稍后 |

### 账号
| 功能 | 状态 |
|---|---|
| 离线账号（UUID 生成、历史记录、本地皮肤） | ✅ |
| 微软正版登录（设备码流程） | 🟡 代码完成，需 Azure 应用的 client_id |
| 正版头像（读玩家皮肤，离线显示默认史蒂夫头） | ✅ |

### 界面
- 左栏承载交互，右侧整块留给背景图（自定义壁纸 + 焦点/缩放调节）
- 启动页：正版/离线标签、头像、名字、大「启动游戏」按钮、版本选择/版本设置、游戏目录、设置/下载中心
- 全屏抽屉：版本选择、设置、下载中心、版本设置（右侧滑入，果冻弹入 + 顶替擦除）
- 下载中心：原版游戏（最新版本卡片 + 正式版大版本分组 + 快照/远古/愚人节组）、Mod、整合包
- 加载器选择：默认纯原版，点开才选版本；Fabric / Forge / NeoForge / OptiFine 互斥灰显（「与 X 不兼容」）；Fabric API 自动勾选可移除
- 版本设置：概览（图标/描述/收藏/快捷方式）、启动参数（版本独立设置默认开启）、Mod 管理（图标/启用禁用/删除/更新）
- 设置：启动参数 / 下载与账号 / 外观与行为 三页分类

## 构建

```powershell
# 编译
gradle :ui:compileJava

# 运行界面
gradle :ui:run

# 打包免安装 exe（产物 dist\NPL\，约 142 MB，内置裁剪 JRE）
powershell -ExecutionPolicy Bypass -File build-exe.ps1
```

产物 `dist\NPL\NPL.exe` 双击即可运行，**不依赖 JAVA_HOME / Gradle**。

### client_id 构建注入（正版登录用）

正版登录需要 Azure 应用注册的公共客户端 client_id（免费，5 分钟）：

1. 打开 [portal.azure.com](https://portal.azure.com) → 应用注册 → 新注册
2. 账户类型选「任何组织目录中的账户和个人 Microsoft 账户」
3. 复制「应用程序(客户端) ID」；「身份验证」→ 底部「允许公共客户端流」→ 是
4. 把 ID 写进 `secrets\client-id.txt`（一行文本，已 gitignore），或设置环境变量 `NPL_CLIENT_ID`
5. 跑 `build-exe.ps1`：ID 在打包时注入，**源码仓库里不会出现**；打包结束自动清理

> 没有 client_id 时正版登录按钮会提示；离线账号不受影响。

## 模块结构

```
NPL/
├── core/   纯逻辑，无 UI 依赖
│   └── com.yjx.launcher
│       ├── env/      平台环境、FeatureSet、规则引擎
│       ├── model/    版本 JSON / list / assets 数据结构
│       ├── net/      HTTP、下载器、Mojang 数据源、镜像
│       ├── dep/      依赖解析（classpath + 下载清单）
│       ├── args/     启动参数解析与变量替换
│       ├── install/  安装流程编排
│       ├── loader/   加载器（Fabric / Forge / NeoForge / OptiFine 元数据）
│       ├── modpack/  整合包（.mrpack）安装
│       ├── mod/      Mod 扫描、Modrinth 客户端
│       ├── skin/     离线皮肤、正版皮肤纹理
│       ├── launch/   启动命令组装
│       └── util/     JSON / ZIP 工具
├── cli/    命令行入口，用于验证核心链路
└── ui/     JavaFX 图形界面
```

## 目录布局

与官方 `.minecraft` 完全兼容，可与官方启动器 / PCL 共用现成实例：

```
<游戏目录>/
├── versions/<id>/<id>.json     版本描述
├── versions/<id>/<id>.jar      客户端 jar
├── libraries/                  maven 依赖
├── assets/indexes/             资源索引
├── assets/objects/             资源对象（按 hash 分桶）
└── versions/<id>/mods/         版本隔离的 mods（隔离版本）
```

## 已知限制

- Forge / NeoForge 安装必须联网（官方 installer），预下载限时 5 分钟，超时交给 installer 继续
- OptiFine 新版是 GUI 安装器，安装动作由用户在安装器里完成（与 PCL 新版一致）
- 正版登录需要有效 client_id（公共客户端，无密钥；构建注入或用户自填）
- 1.12.2 及更早版本使用 `minecraftArguments` 格式，启动参数合并尚未覆盖
- 下载器没有响应体读超时（极端网络下会挂）

## 实测记录

| 版本 | Java 需求 | 结果 |
|---|---|---|
| 1.20.1 | 17 | ✅ 3645 文件 / 704.5 MB，进主菜单 |
| 26.3（最新正式版） | 25 | ✅ 5242 文件 / 606.8 MB，自动选中 `java-runtime-epsilon` |
| 1.20.1 + Forge 47.2.0 | 17 | ✅ 117 libraries，BootstrapLauncher 进主菜单 |
| 1.20.1 + Fabric 0.15.11 | 17 | ✅ 整合包 Fabulously Optimized 5.4.1 实测可启动 |
| 1.21.1 + NeoForge 21.1.268 | 21 | ✅ 133 libraries |

## 踩过的坑

- **HTTP/2 协商挂起**：`libraries.minecraft.net` 在 Java `HttpClient` 默认 HTTP/2 下握手成功但不发数据，强制 HTTP/1.1 + 重试解决。
- **natives 去重被吃掉**：`inheritsFrom` 合并的 key 必须带 classifier，否则 `lwjgl:natives-windows` 变体全丢。
- **Fabric profile 没有下载地址**：只给 maven 坐标，需要自己拼路径。
- **meta.fabricmc.net 卡死 Java 客户端**：改用 `sendAsync + orTimeout`，元数据优先 BMCLAPI。
- **Forge installer 强依赖 `launcher_profiles.json`**：缺了就补一个最小文件。
- **官方 maven 4~18 KB/s、neoforged.net 连不上**：先预下载 install_profile 依赖，再用 `--mirror https://bmclapi2.bangbang93.com/maven/`。
- **8×8 皮肤头放大发糊**：JavaFX ImageView 缩放会插值，改为代码里手动最近邻放大成 64×64 像素块。
- **版本名结尾点**：Windows 会吃掉结尾点导致版本从列表消失，自定义名统一清洗。

## 致谢

**[PCL (Plain Craft Launcher)](https://github.com/Meloong-Git/PCL)** —— 作者：龙腾猫跃

本项目的下载中心布局、双源搜索策略、启动参数调优、版本隔离判定、加载器交互（互斥/不自动选）、部分设置项定义等**设计思路**借鉴自 PCL。
**代码为 Java 从零独立实现，未复制 PCL 的任何源代码**（PCL 是 VB.NET + WPF，本项目是 Java + JavaFX）。

数据与资源提供方：

- [Modrinth](https://modrinth.com) —— 模组数据与文件
- [CurseForge](https://www.curseforge.com) —— 模组数据（经 [BMCLAPI 镜像](https://bmclapi2.bangbang93.com) 访问）
- [BMCLAPI](https://bmclapi2.bangbang93.com) —— 版本 / 加载器 / OptiFine 元数据镜像
- [Adoptium Temurin](https://adoptium.net) / [清华镜像](https://mirrors.tuna.tsinghua.edu.cn/Adoptium/) —— JRE 自动下载源
- 微软 / Mojang 官方元数据（piston-meta / piston-data）

## 免责声明

仅供个人学习自用。Minecraft 为 Mojang / Microsoft 商标，本项目与其无关联，不包含任何游戏资源文件。请支持正版。

## 许可证

[GNU GPL-3.0](https://www.gnu.org/licenses/gpl-3.0.html)。修改、分发需保留同样的开源许可（见 [LICENSE](LICENSE)）。
