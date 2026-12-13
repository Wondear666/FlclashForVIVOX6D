# FlClash X6D (`FlclashForVIVOX6D`)

专为 **vivo X6D (`PD1415D`)**（Android 5.1 / API 22、联发科 MT6752 `arm64-v8a`、Mali-T760 MP2）适配优化的轻量化原生 Android Clash 客户端。

## 为什么采用原生 Kotlin + FlClash Go 内核方案？
- 上游 `concord-net/FlClash`（v0.9.5）基于 **Flutter 3.50+**，其 `libflutter.so` 引擎硬性要求 Android `minSdk >= 24`（Android 7.0），无法在 Android 5.1（API 22）上加载运行。
- 本项目直接复用 FlClash 的 **Go `mihomo` (Clash.Meta v1.19.34)** 核心（通过 `gomobile bind -target=android/arm64 -androidapi=21 -tags=with_gvisor` 编译），搭配纯原生 Android Kotlin + Material 3 Expressive（M3E）界面实现，彻底绕开 Flutter 引擎限制并大幅降低内存占用（实测含 Go 内核总 PSS 仅 ~60 MB，冷启动 ~900 ms）。

## 核心功能
- **仪表盘**：M3E 风格主开关卡片、规则 / 全局 / 直连模式切换、实时速率与累计流量、手动内核 GC、顶部一键 **M3E 动效开关**（MT6752 省电优化）
- **代理节点**：代理组横向切换、双列节点卡片、点击切换、长按单节点测速、全组并发限流（8 路）测速
- **订阅管理**：支持 URL 订阅导入（自动解析 `Subscription-Userinfo` 流量/到期时间）、剪贴板导入、本地 YAML 文件导入、在线更新、直接编辑 YAML 与热切换
- **VPN 与网络**：Android 5.0+ (API 21) 原生 `VpnService` + `gvisor` TUN 协议栈、前台通知栏实时网速与一键断开、自动排除自身防回环、支持分应用代理（黑名单 / 白名单）
- **实时内核日志**：流式接收 `mihomo` 内核日志，支持关键词过滤与清空

## 构建说明
1. 在上级目录检出 `concord-net/FlClash` 及其 `core/Clash.Meta` 子模块，准备好 JDK 17、Android SDK 34、NDK r27、Go 1.27+ 与 Gradle 8.9。
2. 运行 [build_core.ps1](build_core.ps1) 编译适配 Android 5.1 的 `libclash.so` 与 `core-classes.jar`。
3. 将 `GEOIP.metadb` 与 `GEOSITE.dat` 复制到 `app/src/main/assets/geo/geoip.metadb` 和 `geosite.dat`。
4. 执行 `gradle assembleRelease` 生成 Release APK。

## 致谢与上游项目
- [chen08209/FlClash](https://github.com/chen08209/FlClash)（GPL-3.0）
- [concord-net/FlClash](https://github.com/concord-net/FlClash)（GPL-3.0）
- [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo)（GPL-3.0）

## 开源协议与声明
- 本项目基于并打包分发了遵守 **GNU General Public License v3.0 (GPL-3.0)** 的 `FlClash` / `MetaCubeX/mihomo` 核心，因此本项目源码及 Release 二进制安装包均遵循 **GPL-3.0** 协议开源，详见 [LICENSE](LICENSE)。
- 本项目为面向老旧设备（Android 5.1 / vivo X6D）的非官方独立适配版本，与上游 FlClash / MetaCubeX 官方团队无隶属关系。
- Release 中分发的 `libclash.so` 对应上游 `concord-net/FlClash` (`v0.9.5`) 与 `MetaCubeX/mihomo` (`v1.19.34`) 源码，可按上方「构建说明」完整复现构建。
