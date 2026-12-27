# CH6：`magisk317/MiPushFramework` 跨 ROM 超级岛观测与透传桥接设计（v0.2.0）

> 本文档记录 `MiUmsVerifier v0.2.0` (`versionCode=5`) 新增的 `CH6_MIPUSH` 验证原型：针对非小米 / 类原生 ROM，基于开源 [`magisk317/MiPushFramework`](https://github.com/magisk317/MiPushFramework)（`v1.1.5`，包名 `com.xiaomi.xmsf`）捕获并保留服务端小米超级岛（焦点通知）原始载荷，同时为第三方应用按需提供虚拟 HyperOS 3 超级岛能力探测。

---

## 1. 为什么从 OPush 转向开源 MiPush

1. **OPush 没有通用流体云优化（已静态核实 `OPush v1.0.15` DEX）**：
   - 未包含 `fluid` / `sceneservice` / `pantanal` / `seedling` 适配类；云侧流体云的接收端为 OPPO 私有 `com.coloros.sceneservice`，非 ColorOS 手机缺失该系统包。
   - 唯一的实况类代码（`LiquidService` / `LiquidTasks`）实现的是 heytap 下载任务回调 `ILiquidCallback`（Android 16 `ProgressStyle` 通知渠道 `mcs_live_updates`），并非通用卡片协议引擎。
2. **MiPush 超级岛协议公开且 `magisk317/MiPushFramework` 已成熟支持**：
   - 服务端超级岛通过 MiPush 扩展参数 `miui.focus.param` / `miui.focus.param.custom` / `miui.focus.pic_*` 下发（仅按 `regId` 发送）。
   - `magisk317/MiPushFramework` 已原生实现图片下载打包进 `miui.focus.pics`、订单 ID 映射与取消闭环，并且内置淘宝/支付宝/抖音等成熟的应用伪装与强制注册适配。
   - 与 `OHealthBridge` 现有 `HyperOsFocusParser` / `FocusFluidCards` 语义完全对齐，后续仅需在 `OHealthBridge` 侧还原 `com.xiaomi.xmsf` 通知的真实包名（`target_package` / `miui.targetPkg` / `xmsf_target_package`）。

---

## 2. 跨品牌落地 3 大关键点与实现

### 2.1 在非 MIUI 保留原始 `miui.focus.*` extras（`MiPushHooks`）
- **现状问题**：`magisk317/MiPushFramework` 中 `FocusSemanticTranslator.plan(...)` 依据 `MIUIUtils.isMIUI()`（检测 `ro.miui.ui.version.code/name`）决定 `Plan.attachMiuiFocusExtras`。在非小米机上该值为 `false`，导致 `NotificationController` 跳过挂接原始 `miui.focus.param` 与 `miui.focus.pics`。
- **原型解法（开关 `mipush_preserve_focus_extras`，默认 `false`）**：
  - 在 `focus_plan` 返回处，仅当服务端确实下发了 `configuredFocusParam` 且原 `Plan.attachMiuiFocusExtras == false` 时，通过 **Fail-Closed** 校验（重建前后双重检查 `Plan.toString()` 字段标记）构造仅翻转 `attachMiuiFocusExtras = true`（保持 `allowIslandProxy = false`）的新 `Plan` 实例，使 `NotificationController` 完整挂接原始 `miui.focus.param` / `miui.focus.param.custom` / `miui.focus.pics`。
  - 若 `Plan` 类结构变化或校验不通过，上报 `FOCUS_PRESERVE_SCHEMA_MISMATCH` 并原样放行，不破坏宿主流程。

### 2.2 虚拟 HyperOS 3 超级岛能力探测（`FocusCapHooks`）
- **背景**：部分严格遵循小米文档的三方 App 会先检查两个本地接口，再决定是否向服务端上报支持或发送本地超级岛通知：
  - `Settings.System.getInt(cr, "notification_focus_protocol", 0)`（`2` = HyperOS 2，`3` = HyperOS 3 超级岛）；
  - `ContentResolver.call(Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null, extras)`。
- **关键防冲突约束**：**严禁在 `AndroidManifest.xml` 中声明 `miui.statusbar.notification.public` Provider**，否则在真实小米 HyperOS 上会与 `com.android.systemui` 冲突导致 `INSTALL_FAILED_CONFLICTING_PROVIDER`。
- **实现（开关 `mipush_spoof_focus_cap`，默认 `false`）**：
  - 仅使用纯 Android Framework Hook（零 DexKit 依赖），当原生返回值缺失/`<=0`/`false` 或抛异常时，才虚拟返回 `3` 与 `Bundle(canShowFocus=true)`；原生已支持（真实 HyperOS）时保持原样返回。
  - 同时只读观测三方应用本地 `NotificationManager.notify(...)` 中的 `miui.focus.*` 通知，上报 `LOCAL_FOCUS_NOTIFY`。
  - 重复探测按 `api|spoofed` 5 秒节流，避免刷屏。

### 2.3 安全与隐私设计
- **Zero-Hook Standby**：3 个新开关全部默认 `false`。关闭时不加载 `libdexkit.so`，不 Hook 宿主业务方法；三方应用在开关关闭时完全静默待机，不上报心跳。
- **官方小米 XMSF 安全退避**：若 `MiPushDexKitResolver` 命中 `0/10`，立即上报 `STOCK_OR_UNSUPPORTED_XMSF` 并退出，不做任何 Hook。
- **凭据脱敏**：绝不读取 `regSecret`；`regId` 强制经 `ProtoWireInspector.maskRegId(...)` 脱敏；`miui.focus.pic_*` 图片 URL 经 `FocusParamInspector.sanitizeUrl(...)` 剥离 `?query` 与 `#fragment` 防泄露临时签名 token。
- **防伪造上报**：`ControlProvider` 对非本应用、非 `com.xiaomi.xmsf` 的三方调用，强制将 `pkg` / `targetPkg` 覆盖为真实调用包名，且仅在 `mipush_spoof_focus_cap == true` 时接受 `FOCUS_CAP_PROBE` / `LOCAL_FOCUS_NOTIFY`。

---

## 3. `MiPushDexKitResolver` 10 项锚点（静态验证 `10/10` 唯一匹配）

基准包：`arm64-v8a_normal_xmsf_v1.1.5_release.apk`（`magisk317/MiPushFramework` `v1.1.5`，SHA-256 `23a26d88ff9e987f75cbdcd1bcf94224ec706d014a565ae688848af672ce66cd`）。零硬编码混淆名。

| # | 内部键名 | 对应上游逻辑 | 匹配结果 |
| :--- | :--- | :--- | :--- |
| 1 | `notif_publish` | `NotificationController.publish(...)` (5 参) | `1/1` 唯一匹配 |
| 2 | `notif_cancel` | `NotificationController.cancel(...)` (类限定 5 参) | `1/1` 唯一匹配 |
| 3 | `focus_slot_cancel` | `NotificationController.cancelGeneratedProxy(...)` (类限定 5 参) | `1/1` 唯一匹配 |
| 4 | `focus_plan` | `FocusSemanticTranslator.plan(...)` (6 参) | `1/1` 唯一匹配 |
| 5 | `focus_order_id` | `FocusOrderIdentityPolicy.resolveNotificationId(...)` | `1/1` 唯一匹配 |
| 6 | `do_notify_push` | `MIPushNotificationPublishHelper.doNotifyPushMessage(...)` (6 参) | `1/1` 唯一匹配 |
| 7 | `miui_get_is_miui` | `MIUIUtils.getIsMIUI()` | `1/1` 唯一匹配 |
| 8 | `app_register_intent` | `XMPushServiceAppIntentDelegate.handleRegisterApp(Intent)` | `1/1` 唯一匹配 |
| 9 | `reg_result_process` | `PushMessageProcessorActionResultSupport.processRegistrationResult(...)` | `1/1` 唯一匹配 |
| 10 | `island_payload_build` | `MiPushIslandPayloadBuilder.build(...)` (9 参) | `1/1` 唯一匹配 |

---

## 4. 多通知 / 多应用并发区分契约（面向 `OHealthBridge` 集成）

虽然 MiPush 框架本身统一运行在单一包名 `com.xiaomi.xmsf` 下，但不同三方应用与同一应用的多个并发订单/场景必须严格区分，防止互相覆盖或误删：

1. **真实包名还原 (`effectivePkg`)**：通知发件包名为 `com.xiaomi.xmsf` 时，依次从 `extras` 的 `target_package` / `miui.targetPkg` / `xmsf_target_package` 还原真实目标应用包名，再进入 `HyperOsFocusParser` / `FocusFluidCards` / 业务槽位路由。
2. **四元组会话区分键**：后续合入 `OHealthBridge` 时，以 `(effectivePkg) + (sbn.getKey() / notificationId) + (scene或business + orderId或notifyId) + (sequence / cancel)` 管理实例生命周期。
3. **`MiUmsVerifier v0.2.1` 验证实现**：`FocusParamInspector.resolveSessionIdentity(...)` 生成稳定复合键：
   - 优先：`pkg|scope|order:<orderId>|nid:<notificationId>`（`idStrategy="orderId"`）
   - 次选：`pkg|scope|notify:<notifyId>|nid:<notificationId>`（`idStrategy="notifyId"`）
   - 回退：`pkg|scope|nid:<notificationId>`（`idStrategy="notificationId_fallback"`）
   - 结合 `cancel=true`、`notifCancel` 与 `focusSlotCancel` 清理 `AppRecord.activeEntities`（单应用上限 32 条并发）。

---

## 5. `v0.2.1` (`versionCode=6`) 遥测修复（基于首轮实测反馈）

1. **`notifPublish` 最终 `extras` 验真**：`v1.1.5` 中 `NotificationController.publish` 返回纯枚举（`PostedTarget` 等），不含 `Notification` 字段；现优先读取 `result` 内 `Notification` 字段，否则回退读取 `arg[4]`（`NotificationCompat.Builder`）的 `Bundle` 字段（`builder.mExtras`）或无参 `Bundle` getter，并记录可读枚举名 `resultLabel`、`extrasInspected`、`extrasSource` 与 `finalPicCount`。
2. **`FOCUS_PLAN` 图片计数一致性**：`hookFocusPlan` 补充读取 `arg[1]`（`PushMetaInfo`）的 `extra` 映射，避免漏计尚未写入 JSON 的远程 `miui.focus.pic_*` URL。
3. **系统焦点 Provider 归属文案**：`miui.statusbar.notification.public` 使用 `resolveSystemProviderOwner`，将 `com.xiaomi.subscreencenter` 等系统宿主准确标注为`（系统宿主）`而非`（其他应用！）`。

---

## 6. 验证状态

- **已验证通过（构建 / 主机单测 / 静态字节码校验）**：
  - `bash build.sh` 构建及签名一致性校验通过（`v0.2.1` / `versionCode=6`）。
  - 主机侧 JVM 单元测试 `TestFocusParamInspector`（含 `resolveSessionIdentity` 多订单/多场景/多应用/`notifyId`/回退校验）与 `TestProtoWireInspector` 回归测试全部通过。
  - `MiPushDexKitResolver` 对 `arm64-v8a_normal_xmsf_v1.1.5_release.apk` 字节码静态校验 `10/10` 唯一匹配。
- **已实测（`v0.2.0` 基线，Xiaomi HyperOS，已脱敏）**：
  - `com.xiaomi.xmsf` 运行态 DexKit `SCANNED 10/10 (66ms)`，0.6s 内完整捕获 `com.taobao.taobao` 闪购 `param_v2` + `param_island` + 8 张图片下行链路（`FOCUS_ORDER_ID` → `FOCUS_INBOUND` → `FOCUS_PLAN` → `FOCUS_PUBLISH`，`isMiui=1`，返回 `PostedTarget`）。
- **待实机验证**：
  - `v0.2.1` 运行态 `builder.mExtras` 验真、`FOCUS_PLAN` 完整 `pics`、多应用/多订单并发 `sessionKey` 与取消清理。
  - 非小米 / 类原生 ROM（`isMiui=2`）上的 `FOCUS_PRESERVED` 保留透传、`FocusCapHooks` 虚拟能力探测，以及后续 `OHealthBridge` 对接闭环。
