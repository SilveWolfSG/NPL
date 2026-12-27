# NPL — NullPointer Launcher

自用的 Minecraft Java 版第三方启动器（Java 17 + JavaFX，GPL-3.0）。

目标：**在没有官方启动入口的情况下，依旧能自主下载、安装并启动游戏**——原版、加载器、整合包、Mod，一条龙。

- 原版 / 镜像双源：默认 BMCLAPI 镜像优先，失败回退 Mojang 官方；也可固定官方源或自定义根
- Mod 源：Modrinth / CurseForge 镜像，Mod 与整合包在线搜索、分类筛选、一键安装
- 离线 / 微软正版登录（设备码流程）、离线正版热切换、披风切换、崩溃分析

## 功能

### 下载与安装
| 功能 | 状态 |
|---|---|
| 版本清单拉取与解析（正式版按大版本分组，快照 / 远古 / 愚人节版分组） | ✅ |
| 版本 JSON 解析（arguments / libraries / rules） | ✅ |
| 平台规则判定（os / arch / versionRange / features） | ✅ |
| 多线程下载 + SHA1 校验 + 断点续传（`.part` 保留，Range 206 续传） | ✅ |
| 下载源：原版源与 Mod 源分开配置（AUTO 镜像优先回退官方 / 官方 / 自定义） | ✅ |
| 下载源学习式排序（成功率 EWMA + 失败冷却 15s） | ✅ |
| 响应体 30s 空闲超时 watchdog + 原子写文件（临时文件 + 改名） | ✅ |
| libraries 解析与 classpath 组装 | ✅ |
| 老版本 `minecraftArguments` 格式启动参数组装（1.12.2 及更早） | ✅ |
| 老版本 natives 解压 | ✅ |
| assets 索引与对象下载 | ✅ |
| Java 运行时自动选择 / 缺失时自动下载 Temurin | ✅ |
| 原版下载（正式版大版本分组 1.20 / 1.21 / 26.3…，可自定义版本名） | ✅ |
| Fabric 安装与启动（自动勾选 Fabric API，可移除） | ✅ |
| Forge / NeoForge 自动安装（官方 installer + 镜像 + 预下载依赖） | ✅ |
| OptiFine（BMCLAPI 查版本 → 官方安装器） | 🟡 安装器 GUI 内点 Install |
| 整合包安装（Modrinth `.mrpack`，overrides / client-overrides，可取消） | ✅ |
| 整合包在线搜索与安装（Modrinth 搜索、分类 / 版本 / 加载器筛选） | ✅ |
| Mod 搜索与下载（Modrinth + CurseForge 镜像双源、分类筛选、依赖信息展示） | ✅ |
| 数据包 / 资源包 / 光影包 | ❌ 尚未接入（底层有类型 / 分类定义，下载中心仅占位提示） |

### 账号
| 功能 | 状态 |
|---|---|
| 离线账号（UUID 生成、历史记录、切换、本地皮肤） | ✅ |
| 离线皮肤（1.19.2 及以前：资源包覆盖；1.19.3+ 需 CustomSkinLoader，可自动安装） | ✅ |
| 微软正版登录（OAuth 设备码流程：MS → Xbox Live → XSTS → Minecraft） | ✅ 需有效 client_id（见下方「client_id」） |
| 正版 / 离线热切换（保留令牌，偏好持久化，无需重新登录） | ✅ |
| 正版头像（皮肤头部 + 帽子层叠加，方形圆角） | ✅ |
| 披风切换（官方披风：列出 / 穿上 / 不穿披风，令牌自动续期） | ✅ |
| 改皮肤 / 改名（打开 Minecraft 官网个人资料页） | ✅ |
| 退出登录 / 清除本地账号 | ✅ |

### 体验
| 功能 | 状态 |
|---|---|
| 崩溃分析弹窗（退出码非 0 时自动分析 crash-reports / latest.log） | ✅ |
| 崩溃结论覆盖：内存不足 / Java 版本 / Mod 重复 / 缺前置 / Mod 崩溃 / 缺类 / 版本不匹配 / 不兼容 / 未知 | ✅ |
| 崩溃弹窗「保存完整日志」（含版本 / Java / 内存 / 系统 / 报告原文 / Mod 列表）与「复制错误信息」 | ✅ |
| 用户主动结束游戏 / 取消启动不误报崩溃 | ✅ |
| 新下载版本默认简体中文（写 options.txt，不覆盖已有语言设置；设置里可关） | ✅ |
| 远程公告与新版本提示（固定 JSON，只提示并打开下载页，不自动更新） | ✅ |

### 界面
- 左栏承载交互，右侧留给背景：无内置壁纸，默认是跟随主题 / 强调色的渐变（浅色淡蓝紫、深色暗调），也可自选壁纸并调焦点 / 缩放
- 启动页：正版 / 离线标签（可点击热切换）、头像、名字、大「启动游戏」按钮、版本选择 / 版本设置、游戏目录、设置 / 下载中心
- 右侧抽屉：版本选择、下载中心、版本设置、设置（果冻弹入 + 顶替擦除）
- 下载中心：原版游戏（最新版本卡片 + 大版本分组）、Mod、整合包
- 加载器选择：默认纯原版，点开才选版本；Fabric / Forge / NeoForge / OptiFine 互斥灰显；Fabric API 自动勾选
- 版本选择抽屉：游戏目录历史（添加已有文件夹、导入整合包）、已安装版本列表；空目录时也可打开并切回其他目录
- 版本设置：概览（图标 / 描述 / 收藏 / 快捷方式）、启动参数（版本独立设置默认开启）、Mod 管理（图标 / 启用禁用 / 删除 / 更新）
- 设置三页：启动参数（内存 / GC / JVM / 游戏参数 / 显卡 / 语言）、下载与账号（下载源 / client_id）、外观与行为（窗口 / 可见性 / 优先级 / 背景 / 主题）
- 主题：浅色 / 深色 + 6 个预设强调色 / 自定义强调色，切换即时生效
- 首次运行（全新配置）只弹一个小窗让用户自己起离线名字；游戏目录自动确定

## 构建

需要 JDK 17 与 Gradle 8.x；`build-exe.ps1` 自动探测 Java / Gradle（`JAVA_HOME` → 常见目录 → `PATH`）。

```powershell
# 编译
gradle :ui:compileJava

# 运行单元测试（core，离线，不需要游戏目录）
gradle :core:test

# 运行界面
gradle :ui:run

# 打包免安装版（产物 dist\NPL\，约 142 MB，内置裁剪后的 JRE）
powershell -ExecutionPolicy Bypass -File build-exe.ps1
```

产物 `dist\NPL\NPL.exe` 双击即可运行，**不依赖 JAVA_HOME / Gradle**。安装包（`.exe`）使用 `jpackage --type exe` 另行生成，未包含在本脚本中。

### client_id 构建注入（正版登录用）

正版登录需要 Azure 应用注册的**公共客户端** client_id（免费，无 client_secret）：

1. 打开 [portal.azure.com](https://portal.azure.com) → 应用注册 → 新注册
2. 支持的帐户类型选「个人 Microsoft 帐户」；重定向 URI 留空
3. 复制「应用程序(客户端) ID」；进入「Authentication」→ 允许公共客户端流（Allow public client flows）= 是 → 保存
4. 把 ID 写进 `secrets\client-id.txt`（一行文本，已 gitignore），或设置环境变量 `NPL_CLIENT_ID`；也可以在启动器的设置里直接填
5. 公开版**不内置默认 client_id**，也可以不注入，让用户在启动器设置里自己填。只有要做本地私人构建时才按上面第 4 步提供 ID，再跑 `build-exe.ps1`：ID 只在打包时注入到 UI 资源（`com/yjx/launcher/ui/client-id.properties`），**源码仓库里不会出现**；打包结束会清理临时的 `client-id.properties`（即使中途失败也会清理）。直接跑 `gradle :ui:installDist` / `gradle :ui:build` 不会注入 client_id（Gradle 层默认强制排除残留文件，防止被误打进公开产物）；确实需要手动注入时得显式加 `-PnplAllowClientIdInjection=true`，并自行清理残留

> **私人构建的产物与分发前核对**
> - 私人 ID 会留在生成的 UI JAR 里：`dist\NPL\app\ui-0.1.1.jar` 含注入的 `client-id.properties`；构建过程还可能同时留下 `ui\build\libs\ui-0.1.1.jar` 与 `ui\build\install\ui\lib\ui-0.1.1.jar`（installDist 产物）。清理临时 `client-id.properties` **不会**清空已经生成的私人 JAR，需要自行清理这些产物，或重新做一次不含 ID 的公开构建。
> - 公开包与私人包共用同一套 launcher 与 `NPL.exe`，两者的 `NPL.exe` 文件哈希可能相同，**单看 EXE 无法判断是公开版还是私人版**。
> - 发布 / 分发前必须核对**整个包**：检查 `app\ui-0.1.1.jar` 中是否含有 `com/yjx/launcher/ui/client-id.properties`（`build-exe.ps1` 在打包时会校验 `ui\build\install\ui\lib\ui-0.1.1.jar`，但不会替你清理 `ui\build\libs` 等其它已生成产物），不要把私人构建的 JAR 混进公开分发包。

> ⚠️ **Mojang AppID 审核**：Minecraft 服务端对 `login_with_xbox` 有应用白名单，新注册的 Azure 应用即使上述配置全对，也会在兑换 Minecraft 令牌时报 `403 Invalid app registration`，必须向 Mojang [提交 AppID 审核](https://aka.ms/mce-reviewappid)（每周审核一次）通过后才可用。

## 账号凭据与旧文件

- **Windows 加密存储**：微软账号的访问令牌 / 刷新令牌使用 Windows DPAPI 按当前 Windows 用户加密后保存到 `%USERPROFILE%\.nullpointer\account.json`（v2 格式，`protection=dpapi`）；`type`、`name`、`uuid`、`xuid`、`acquiredAtMillis` 等非敏感字段仍为明文。上述保护针对磁盘上的账号文件，不承诺内存中的令牌一定会被清零。
- **不支持的环境不回退明文**：只有 Windows 提供 DPAPI；非 Windows 或 DPAPI 不可用时不会退回明文写入，保存会失败并提示账号凭据未保存，无法解密时也会提示重新登录。密文绑定当前 Windows 用户和电脑，更换 Windows 用户、重装系统或把账号文件拷到别的电脑通常无法解密，需要重新登录。
- **旧版配置与旧账号的一次性迁移**：新配置目录 `~/.nullpointer` 首次创建且旧目录 `~/.ylauncher` 存在时，普通非账号配置（游戏目录、选中版本、背景参数、设置等）会复制到新目录；账号文件 `account.json` 及其临时 / 状态文件不参与通用复制。旧账号改由账号存储在跨进程状态锁内一次性导入：只有确属首次创建、尚无新账号、没有成功退出过、也没有处理过旧账号时，才把旧明文加密为 v2 写入新目录（旧目录里已经是加密 v2 的账号文件会校验后原样复制，不引入明文）。导入失败（加密或写盘失败）不会删除旧文件或标记完成，下次启动会重试；已有新账号、已成功退出（即使当时没有账号）或已处理过后都不会再次导入，退出后 `.ylauncher` 里的旧账号不会回流。已经存在的 `~/.nullpointer`（包括旧版本留下的）不会重新导入 `.ylauncher/account.json`；仅检查旧文件提醒时不会创建目录、触发迁移或导入。当前 `~/.nullpointer/account.json` 若本身是旧明文，加载时仍会自动加密迁移为 v2，成功后继续使用原账号；迁移失败时保留原文件并提示，账号仍可能可用，但明文仍在磁盘上，请按提示重新登录以完成加密保存。
- **旧目录副本清理与残留提醒**：导入 / 迁移成功后，如果旧目录里还有一份与导入源内容完全相同的明文 `account.json` 副本，会尝试自动删除；内容不同、无法读取或删除失败时不会自动删除，之后启动会持续提示，请手动检查并处理 `~/.ylauncher/account.json`。旧目录不会被整体删除；即使已退出登录、已有新账号或已迁移完成，只要旧副本还在就继续提醒，不会重复导入。
- **退出与跨进程状态**：同目录下的 `account.state.json` 只保存不含凭据的退出标识与旧账号导入是否已处理。每次成功退出都会先写入新的随机退出标识、再删除账号文件，即使原本没有已保存账号也一样；更早发起的登录 / 续期提交时会同时核对账号文件修订与退出标识，因此其他进程退出或换号后旧请求不会写盘或返回旧身份，退出完成后全新发起的登录仍可正常保存。退出标识写入失败时会报错且不删除账号文件，不报告退出成功；删除账号文件失败同样报错，但已写入的新标识会让旧请求失效。状态文件损坏或读不到时按不可匹配保守报错，不会当成默认值放行旧登录，成功退出会写入新的有效状态文件恢复。
- **启动脚本导出（`launch.bat`）**：新版本导出的脚本只记录启动器入口、版本标识、游戏目录和导出时确定的身份模式，不写入正版访问令牌、刷新令牌、用户名或展开后的启动命令；脚本运行时由本机启动器入口按当前配置重新解析身份并组装真实启动参数。正版模式下必须使用当前 Windows 用户已保存且可续期的正版账号，续期或解析失败会报错退出，不会自动改用离线身份；离线模式在运行时读取当前配置的离线用户名。脚本依赖本机打包后的启动器入口（开发环境下未打包运行无法导出），更换 Windows 用户、电脑或退出登录后旧的正版脚本需要重新登录/重新导出。**此前旧版本导出的 `launch.bat` 可能包含正版访问令牌，请检查并重新导出覆盖，确认不含令牌后再使用，不要分享旧版脚本。**

## 模块结构

```
NPL/
├── core/   纯逻辑，无 UI 依赖（com.yjx.launcher）
│   ├── args/     启动参数解析与变量替换
│   ├── auth/     正版设备码 / 账号存储 / 离线账号历史
│   ├── crash/    崩溃日志分析（CrashAnalyzer）
│   ├── dep/      依赖解析（classpath + 下载清单）
│   ├── env/      平台环境、FeatureSet、规则引擎、Java 运行时查找 / 下载
│   ├── install/  安装流程编排
│   ├── launch/   启动命令组装
│   ├── loader/   加载器（Fabric / Forge / NeoForge / OptiFine 元数据与安装）
│   ├── model/    版本 JSON / 清单 / assets 数据结构
│   ├── mod/      Mod 扫描、Modrinth / CurseForge 客户端与分类
│   ├── modpack/  整合包（.mrpack）安装
│   ├── net/      HTTP、下载器、下载源、Mojang 数据源
│   ├── remote/   远程公告 / 版本提示配置
│   ├── skin/     皮肤（离线皮肤、正版纹理、披风 API）
│   └── util/     JSON / ZIP / 原子写等工具
├── cli/    命令行入口，用于验证核心链路
└── ui/     JavaFX 图形界面
```

## 目录布局

与官方 `.minecraft` 兼容，可与官方启动器 / PCL 共用现成实例：

```
<游戏目录>/
├── versions/<id>/<id>.json     版本描述
├── versions/<id>/<id>.jar      客户端 jar
├── libraries/                  maven 依赖
├── assets/indexes/             资源索引
├── assets/objects/             资源对象（按 hash 分桶）
├── crash-reports/              崩溃报告（游戏生成）
├── logs/latest.log             最新游戏日志
└── mods/ 或 versions/<id>/mods/   Mod（版本隔离时在版本目录下）
```

启动器自身的配置与账号存在 `~/.nullpointer/`（不随安装目录移动）。全新安装时若把启动器装在非 C 盘，默认游戏目录为 `<安装目录>\.minecraft`，否则为 `~/.nullpointer\.minecraft`；之后可在「版本选择」抽屉里随时切换。

## 已知限制

- **Mojang AppID 审核**：自建 Azure 应用必须通过上述审核才能在 Minecraft 服务端兑换令牌
- **资源包 / 光影包 / 数据包**：界面尚未接入，下载中心只有原版 / Mod / 整合包三个入口
- **整合包**：仅支持 Modrinth `.mrpack`；CurseForge 整合包（zip / manifest）暂未支持
- **OptiFine**：新版是 GUI 安装器，安装动作需用户在安装器里完成
- **Forge / NeoForge**：安装必须联网（官方 installer），预下载限时 5 分钟，超时交给 installer 继续
- **披风**：只能切换账号已拥有的 Minecraft 官方披风；第三方披风不支持
- **更新**：没有自动更新，只有远端公告 / 新版本提示
- 仅提供 Windows 打包（jpackage app-image / exe）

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
- **8×8 皮肤头放大发糊**：JavaFX ImageView 缩放会插值，改为代码里手动最近邻放大成 64×64 像素块，并叠加帽子层（帽层透明像素不覆盖）。
- **版本名结尾点**：Windows 会吃掉结尾点导致版本从列表消失，自定义名统一清洗。
- **Mojang AppID 白名单**：新注册的 Azure 应用 OAuth / Xbox Live / XSTS 全部成功，但 `login_with_xbox` 仍返回 `403 Invalid app registration`，需按上方流程提交审核。
- **空目录锁死版本选择**：以前没装版本就禁用「版本选择」按钮，而换目录入口又在该抽屉里 → 死锁；现在该按钮不再因空目录禁用。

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
