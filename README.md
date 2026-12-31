# MiUmsProvider / MiUmsVerifier

[![GitHub Stars](https://img.shields.io/github/stars/18wake/miums-provider-?style=flat-square&logo=github&label=Stars&color=F59E0B)](https://github.com/18wake/miums-provider-/stargazers)
[![GitHub Total Downloads](https://img.shields.io/github/downloads/18wake/miums-provider-/total?style=flat-square&logo=github&label=Downloads&color=5B7CFA)](https://github.com/18wake/miums-provider-/releases)
[![GitHub Latest Release](https://img.shields.io/github/v/release/18wake/miums-provider-?style=flat-square&logo=github&label=Release&color=10B981)](https://github.com/18wake/miums-provider-/releases/latest)

面向非 ColorOS 系统（如 Xiaomi HyperOS / 类原生 ROM）的 **OPPO 流体云 / Pantanal UMS 注册与回调机制调研汇总**，以及独立验证工具 **`MiUmsVerifier` (`dev.miums.verifier`)** 完整源码。

本项目独立于 `18wake/OHealthBridge`，用于在合入主工程前完成多通道协议逆向验证、双模 LSPosed / DexKit 动态适配与脱敏日志诊断。

- **当前验证器版本**：`v0.3.5`（`versionCode=12`）
- **包名**：`dev.miums.verifier`
- **构建方式**：独立 Bash + `aapt` + `javac`（Java 8）+ `d8`（`--min-api 26`）+ `zipalign` + `apksigner`（无 Gradle、无 AndroidX）
- **Xposed 框架要求**：libxposed API `101` / `102`（`staticScope=true`），强制使用 **DexKit 2.3.1** 动态定位宿主方法，所有 Hook 开关默认 `false`（**Zero-Hook Standby** 零 Hook 待机模式）

---

## 架构与通道总览

| 通道标识 | Provider / 宿主 | 职责与实现位置 | 默认状态 |
| :--- | :--- | :--- | :--- |
| **CH2** (`CH2_INTENT`) | `content://IntelligentIntent` | [`IntelligentIntentProvider.java`](src/dev/miums/verifier/provider/IntelligentIntentProvider.java) — 实现 `queryFeature`、`shareIntent`、`deleteIntent`、`deleteEntity`、`getSid`（支持高德扁平 `serviceId.default` 与腾讯嵌套 `serviceId.map.default`），并实时写入 Feed v1 | 常驻接管 |
| **CH4** (`CH4_SHARED`) | `content://com.nearme.instant.platform.sharedDataCentre` | [`SharedDataCentreProvider.java`](src/dev/miums/verifier/provider/SharedDataCentreProvider.java) — 实现 `setOrUpdateSharedData`（成功返回 `result=200`），并实时写入 Feed v1 | 常驻接管 |
| **CH5** (`CH5_OPUSH`) | `com.coloros.mcs`（`walkonbothsides/OPush`） | [`OPushDexKitResolver.java`](src/dev/miums/verifier/xposed/OPushDexKitResolver.java) + [`OPushHooks.java`](src/dev/miums/verifier/xposed/OPushHooks.java) + [`ProtoWireInspector.java`](src/dev/miums/verifier/xposed/ProtoWireInspector.java) — 16 个只读观测点，捕获 `OPush` 6 大盲区与 `SceneService` 云侧流体云协议 | 默认关闭（零 Hook 待机） |
| **CH6** (`CH6_MIPUSH`) | `com.xiaomi.xmsf`（`magisk317/MiPushFramework`）及三方应用 | [`MiPushDexKitResolver.java`](src/dev/miums/verifier/xposed/MiPushDexKitResolver.java) + [`MiPushHooks.java`](src/dev/miums/verifier/xposed/MiPushHooks.java) + [`FocusParamInspector.java`](src/dev/miums/verifier/xposed/FocusParamInspector.java) + [`FocusCapHooks.java`](src/dev/miums/verifier/xposed/FocusCapHooks.java) — 10 个 DexKit 锚点 + 虚拟 HyperOS 3 能力探测 + 多通知/多应用并发 `sessionKey` 区分 + 非 MIUI 保留原始 `miui.focus.*` extras 与取消追踪 | 默认关闭（零 Hook 待机） |
| **Feed v1 导出端口** | `content://dev.miums.provider.feed` | [`LiveFeedProvider.java`](src/dev/miums/verifier/provider/LiveFeedProvider.java) + [`feed/`](src/dev/miums/verifier/feed/)（纯 Java 8 契约 + `AssetVault` SHA-256 图片缓存 + `FeedManager`）— 对 `com.heytap.health` / `dev.ohealth.bridge` 提供标准化 6 类模板信封、有序增量拉取、全量快照对账与 `openFile()` 二进制资产流 | 常驻（严格白名单鉴权） |
| **内部控制/遥测** | `content://dev.miums.verifier.control` | [`ControlProvider.java`](src/dev/miums/verifier/provider/ControlProvider.java) — 授权自身 UID、高德、腾讯、`com.coloros.mcs`、`com.xiaomi.xmsf`（及开启能力探测开关时的三方应用回传自身 `FOCUS_CAP_PROBE` / `LOCAL_FOCUS_NOTIFY` / `LOCAL_FOCUS_CANCEL`） | 常驻 |
| **报告导出** | `dev.miums.verifier.export` | [`ExportProvider.java`](src/dev/miums/verifier/provider/ExportProvider.java) — 私有只读导出完整 Markdown 诊断报告（历史事件自动折叠 Base64 大图，最后一条保留完整原文，含 Feed v1 活跃会话汇总） | 常驻 |

> 说明：通道 1（`com.oplus.pantanal.ums.IntentProvider` + `SEEDLING_CARD` + `CardServiceServerProvider`）已完成静态逆向分析，但因高德与腾讯地图均未走通道 1，当前 `MiUmsVerifier` 未实现通道 1 服务端。

---

## 目录结构

```text
.
├── AndroidManifest.xml          # dev.miums.verifier v0.3.5 (versionCode=12)
├── build.sh                     # 独立构建脚本（自动拉取并校验 DexKit 2.3.1 与 FlatBuffers 23.5.26）
├── CHANGELOG.md                 # v0.1.0 ~ v0.3.5 变更记录
├── META-INF/
│   ├── DexKit-LICENSE.txt       # DexKit 开源许可证
│   ├── FlatBuffers-LICENSE.txt  # FlatBuffers 开源许可证
│   └── xposed/                  # module.prop (API 101/102), java_init.list, scope.list
├── apistub/                     # libxposed API 101/102 与注解编译期桩（不打入 DEX）
├── res/                         # 应用名称与图标资源
├── src/dev/miums/verifier/      # 验证器完整 Java 源码（feed / model / provider / ui / xposed）
└── docs/                        # 完整逆向分析、协议规范、实测汇总与日志分析文档（已脱敏）
```

---

## 文档索引

1. **[`docs/RESEARCH_SUMMARY.md`](docs/RESEARCH_SUMMARY.md)** — **总览归纳（推荐先读）**：六通道（CH1~CH6）架构、各应用接入矩阵、协议差异、OPush 结论与非 ColorOS 注册排障清单、MiPush 超级岛桥接方向及验证状态矩阵。
2. [`docs/01_ums_sdk_registration_analysis.md`](docs/01_ums_sdk_registration_analysis.md) — OPPO 系统服务端（`com.oplus.pantanal.ums` `17.26.6` 与 `com.coloros.sceneservice` `17.13.6`）逆向报告。
3. [`docs/02_amap_fluid_cloud_analysis.md`](docs/02_amap_fluid_cloud_analysis.md) — 高德地图（`com.autonavi.minimap` `17.06.0.2020`）流体云接入逆向报告。
4. [`docs/03_tencent_map_fluid_cloud_analysis.md`](docs/03_tencent_map_fluid_cloud_analysis.md) — 腾讯地图（国内官方版 `com.tencent.map` `11.9.0`）流体云接入逆向报告。
5. [`docs/04_opush_ch5_research_report.md`](docs/04_opush_ch5_research_report.md) — `walkonbothsides/OPush`（`v1.0.15`）源码调研与 CH5 设计草案（文末附与 `v0.1.3` 实现对齐说明）。
6. [`docs/05_real_device_test_findings.md`](docs/05_real_device_test_findings.md) — 已脱敏实机验证结论汇总（高德四种交通方式 + 腾讯地图驾车/公交/骑行）。
7. [`docs/06_log_analysis_guide.md`](docs/06_log_analysis_guide.md) — `MiUmsVerifier` 诊断报告分析指南（可直接发给其他 AI 做低额度日志分析）。
8. [`docs/07_mipush_ch6_focus_bridge.md`](docs/07_mipush_ch6_focus_bridge.md) — `magisk317/MiPushFramework`（`v1.1.5`）CH6 跨 ROM 超级岛观测、原始 extras 透传与虚拟能力探测设计文档。
9. **[`docs/08_feed_protocol_v1.md`](docs/08_feed_protocol_v1.md)** — **MiUMS Feed Protocol v1 双端端口与模块化模板规范**（`content://dev.miums.provider.feed` RPC 接口、6 类标准模板、SHA-256 资产流、并发溢出至 `536878999` 与 `OHealthBridge` `experiment/only_miums` 对接约定）。

---

## 快速构建

依赖环境：Linux/macOS Bash（或 Windows Git Bash）、JDK 17、Android SDK `platforms/android-34`、`build-tools/35.0.0` 及 SDK `cmdline-tools` 自带的 `kotlin-stdlib-2.1.0.jar`（脚本默认读取 `$ANDROID_HOME` 或 `/opt/android-sdk`）。

```bash
bash build.sh
```

构建脚本会：
1. 校验并解包 `org.luckypray:dexkit:2.3.1`（含 4 个 ABI 的 `libdexkit.so`）与 `flatbuffers-java:23.5.26`（SHA-256 校验）；
2. 编译 `apistub/`（仅 compileOnly）与 `src/`（Java 8 字节码）；
3. 通过 `d8` 打包 DEX、`zipalign` 对齐并使用本地 `verifier-debug.keystore` 签名，输出 `MiUmsVerifier-v<versionName>.apk`。

> **签名安全说明**：本仓库**不包含**任何签名私钥或 `verifier-debug.keystore`。本地若无既有 keystore，`build.sh` 会生成全新的独立测试密钥（与此前发布的测试包签名不同，需卸载旧包后再装，或自行放置既有授权 keystore 保持覆盖升级）。

---

## 隐私与安全边界

- **CH5 (`OPush`) 纯只读观测**：不修改 `OPush` 的返回值、注册流程、ACK 或任何认证输入，不绕过服务端校验。
- **敏感信息隔离**：
  - `registrationId` 在日志、IPC、存储、UI 与 Markdown 报告中均强制脱敏（仅保留首尾片段与总长度，≤12 字符全掩码）。
  - 绝不读取、记录或导出 `appKey` 与 `appSecret`。
  - 实验性 `opush_decrypt_non_ch1` 开关的会话 AES 密钥仅暂存在 `com.coloros.mcs` 进程内存中，关闭或使用后立即 `Arrays.fill(..., 0)` 擦除，严禁输出或落盘。
- **公开仓库脱敏**：本仓库不包含任何第三方商业 APK、反编译源码转储、个人路径、真实定位/道路/订单信息或签名私钥。
- **第三方许可**：`DexKit` 与 `FlatBuffers` 许可证保留于 `META-INF/` 目录中。
