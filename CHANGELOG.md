# Changelog

所有面向 `MiUmsVerifier` (`dev.miums.verifier`) 的版本迭代记录均遵循语义化版本（`MAJOR.MINOR.PATCH`）与严格递增的 `versionCode`。

---

## v0.1.3 (`versionCode=4`)

### 新增与改进
- **新增只读 `CH5_OPUSH` 观测层（`com.coloros.mcs`）**：
  - `META-INF/xposed/scope.list` 新增 `com.coloros.mcs`，`AndroidManifest.xml` `<queries>` 新增 `com.coloros.mcs` 与 `com.heytap.mcs`。
  - `VerifierConfig` 新增默认关闭（`false`）的两个开关：`opush_hook_observe`（全链路只读观测）与 `opush_decrypt_non_ch1`（实验性：仅内存会话密钥试解 `channelId != 1` 的 PUBLISH 帧）。
  - `OPushDexKitResolver` 通过 DexKit 2.3.1 动态定位 16 个目标（含 APK 时间戳缓存与失败降级）；通过 `receive_encrypted` 调用链限定类消歧 `SessionCrypto.decrypt`（避开与 `encrypt` 的同签名冲突）。
  - `ProtoWireInspector`（零 Android 依赖纯 Java）在 OPush 清零/抛错前解析 `IPushMessageList`（`field 1/2/4` 跳过变体与不支持 `type`）、`McsDataMessage`（`field 15` routing、`field 22/23` specialPayload）与 `McsNotificationMessage`；自动识别 `com.coloros.sceneservice` / `com.oplus.pantanal.ums` 及 `standard_intent`、`takeout_push`、`legacy_intent`、`express`、`trip` 五类流体云特征。
  - `ControlProvider` 放行 `com.coloros.mcs`，新增 `reportOpushEvent` 接口（仅限本应用 UID 或 `com.coloros.mcs` 调用），支持以三方业务包名独立成卡。
- **公共工具修复**：`AmapDexKitResolver.loadType()` 修复对 `byte[]` / `String[]` 等数组类型的支持，新增 `findInvokeMatchingInClass()`。
- **隐私与安全**：强制脱敏 `field 17/41` 及注册回调中的 `registrationId`；不读取 `appKey` / `appSecret`；AES 密钥仅在开启 `opush_decrypt_non_ch1` 时驻留内存，关闭或使用后立即清零。
- **界面与自检**：新增 OPush 版本与 DexKit 详情弹窗、OPush 开关、强停/启动按钮、`CH5` 事件筛选标签（区分紫色 `FLUID*` / 橙色跳过拒绝 / 靛蓝常规），并在「通道自检」增加 CH5 `reportOpushEvent` 闭环测试。

### 测试状态
- **已验证（构建 / 主机侧单测 / 静态检查）**：
  - `bash build.sh` 编译打包与签名校验通过（与 `v0.1.2` 使用同一本地测试证书）。
  - 主机侧 JVM 单元测试 `TestProtoWireInspector` 全部通过（脱敏、信封变体、特殊字段、五类流体云分类、数组类型加载）。
  - `OPush-1.0.15.apk` 字节码静态锚点交叉校验：`16/16` 唯一匹配。
- **待实机验证**：
  - 在已安装 `walkonbothsides/OPush` 的非 ColorOS 设备上勾选 `com.coloros.mcs` 后的运行态 DexKit 扫描、心跳上报、真实三方注册与云侧推送捕获、`opush_decrypt_non_ch1` 探测及覆盖升级测试。

---

## v0.1.2 (`versionCode=3`)

### 新增与改进
- **新增腾讯地图（`com.tencent.map` `11.9.0`）CH2 验证支持**：
  - `META-INF/xposed/scope.list` 与 `ControlProvider` 接入 `com.tencent.map`。
  - 新增 `TencentMapDexKitResolver`（14 项 DexKit 2.3.1 目标，缓存 `miums_verifier_tmap_dexkit_v1`）与 `TencentMapHooks`（支持 `tmapObserve`、`tmapForceOppo`、`tmapUnlockApollo` 三个默认关闭开关）。
  - 在策略工厂层直接返回 `OppoStrategy`，不伪造全局 `Build.MANUFACTURER`。
- **协议解析优化**：`IntelligentIntentProvider` 支持提取腾讯地图嵌套格式 `serviceId.map.default`（如 `536879303`）。
- **界面增强**：支持高德 / 腾讯双应用心跳展示、独立开关、强停/启动按钮，并扩展「通道自检」覆盖腾讯嵌套 `serviceId` 与 `deleteEntity`。

### 测试状态
- **已实测通过**：
  - DexKit `14/14` 全命中（`SCANNED` → `CACHE_HIT`）。
  - 腾讯地图驾车导航退后台后成功推送 `CH2_INTENT`（`536879303`），回前台与结束导航均完成 `deleteEntity` 闭环。
  - 实测腾讯公交/骑行零事件（与全 DEX 静态扫描结论一致）。

---

## v0.1.1 (`versionCode=2`)

### 新增与改进
- 新增 `ExportProvider` 与完整 **Markdown 诊断报告导出**（保存至 `Download/MiUmsVerifier/` 并支持系统分享），解决 `v0.1.0` 粘贴截断与 `brandLogo` Base64 超长导致的 8192 字符截断问题。
- 历史事件自动折叠 `>256` 字符的 Base64 大图字段，业务字段完整保留；报告第 4 节完整保留最后一条事件未折叠原文。
- `clearAll()` 保留 `mHookStatuses` 心跳与 DexKit 状态，避免清空日志后丢失运行元数据。

### 测试状态
- **已实测通过**：高德驾车（`111` / CH2）、骑行（`102` / CH4）、步行（`101` / CH4）及公交（`103` 内部轨迹 / 开启 `ajxBrand` 后 `10200` CH2 `536879317`），DexKit `CACHE_HIT 18/18`。

---

## v0.1.0 (`versionCode=1`)

### 初始功能
- 独立于 `OHealthBridge` 的最小验证器，实现 CH2（`content://IntelligentIntent`）与 CH4（`content://com.nearme.instant.platform.sharedDataCentre`）双通道接管。
- 接入高德地图（`com.autonavi.minimap`）双模 LSPosed / DexKit 2.3.1（18 项动态定位目标）与默认 Zero-Hook Standby 模式。
- 内置纯 Android SDK 卡片界面、应用注册状态检测、通道自检、实时事件筛选与日志上报。
