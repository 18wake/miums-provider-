# Changelog

所有面向 `MiUmsVerifier` (`dev.miums.verifier`) 的版本迭代记录均遵循语义化版本（`MAJOR.MINOR.PATCH`）与严格递增的 `versionCode`。

---

## v0.3.5 (`versionCode=12`)

### 修复与改进
- **修复强停高德地图后不撤卡**：`VerifierApp` 动态监听 `ACTION_PACKAGE_RESTARTED`（`package:com.autonavi.minimap`），触发 `FeedManager.handlePackageForceStopped` 与 `FeedSessionRegistry.removeByPackage`，立即清空高德全部活跃会话、驾车指标与下一站缓存并广播 `REMOVE` 通知消费端撤卡，同时保留淘宝等其他应用活跃会话。
- **支持高德地铁多线路换乘分色**：`FeedNormalizer.normalizeAmapTransit103` 从 `planData` 提取并与 `transitNodes` 下标对齐每段线路色值（`transitColors`）透传至消费端，配合 `OHealthBridge v2.107.5` 实现手表端多线路换乘分色与三节点滑动窗口进度条。
- **版本同步**：`AndroidManifest.xml`（`versionCode=12`, `versionName=0.3.5`）与 `ControlProvider.METHOD_PING` 同步为 `0.3.5`。

### 测试状态
- 纯 Java 8 检查、主机 JVM 联调（`TestFeedProtocolV1`、`TestOHealthFeedConsumer`、`TestAlignmentV2`）、构建与同证书签名校验（证书 SHA-256 `38ed017df68875d20b4cdaf309c033722f5d298a2b16269cbdbc7fc2f4cf67d7`）全部通过，并已与 `OHealthBridge v2.107.5` 完成真机覆盖安装实测通过。

---

## v0.3.4 (`versionCode=11`)

### 修复与改进
- **修复高德地铁/公交第一段缺失剩余时间**：
  - `FeedNormalizer.normalizeAmapTransit103` 新增多键与文案解析 `remainSeconds`，在 `subTitle` 缺少时间文案时自动补齐 `剩余N分钟` / `剩余H小时M分钟`（解决 `536879184_transit_lite.upk` 不渲染 `node_labels` 导致的剩余时间缺失）。
  - `FeedSessionRegistry.upsertAmapTransit` 在高优先级公交/地铁（`priority=3`）更新时清理过期 CH2 驾车会话，避免旧驾车卡片覆盖当前公交/地铁导航。
- **修复纯公交 / 步行去车站无卡片**：
  - `FeedNormalizer` 放宽 `cardData` 过滤条件为单字段可用（不再要求 `mainText` 与 `title` 同时非空，仅在 `line`/`instruction`/`station` 全空时丢弃）。
  - `AmapDexKitResolver` 升级 `CACHE_SCHEMA = "v3"`，新增 6 个 DexKit 目标：`wearable_send_notify`、`wearable_service_send_msg`、`wearable_service_send_notify`、`wearable_service_biz_end`、`route_notif_notify`、`route_notif_cancel`，均配备类名回退与未命中优雅降级。
  - `AmapHooks` 补挂 `NativesModuleWearable#sendNotify`、`WearableService` 与 `NotificationServiceAdapter#notify/cancel`（`type=1` 兜底转发 `transitNotice`，`type=2/3` 自动让位撤回，兼容 `cancel(1)`）。
  - `FeedSessionRegistry` 引入三级优先级（`transit_103`=3 > `transit_notify_103`=2 > `transit_notice_103`=1，15s 主通道保护），且 `transit_notice_103` 在 `ch4` 步行/骑行活动时自动抑制。
- **地铁乘车大标题显示下一站名**：
  - 支持 3 级提取 `nextStation`（JSON 字段 → 乘车段 `subText` 站名并排除 `N站` 站数 → 文案正则），并支持 30s 跨通道缓存与原位增强（保留 `transit_103` 原 `updatedAtMs`/TTL，防止低优先级兜底保活过期路线）。
  - 乘车且未偏航时将大标题提升为 `<线路> · 下一站 <站名>` / `<线路> · 即将到达 <站名>`，同时去除副标题中重复的「下一站 <站名>」文案。
- **诊断报告增强**：`RegistryStore` 第 5 节 Feed v1 最近事件尾部窗口由 10 条扩大至 50 条。
- **版本同步**：`AndroidManifest.xml`（`versionCode=11`, `versionName=0.3.4`）与 `ControlProvider.METHOD_PING` 同步为 `0.3.4`。

### 测试状态
- **已验证（构建 / 主机单测 / 静态检查）**：
  - 纯 Java 8 零 `android.*` 依赖检查通过（`FeedNormalizer.java`、`FeedSessionRegistry.java`）。
  - 主机 JVM 测试全部通过：`TestFeedProtocolV1`（`ALL_FEED_V1_UNIT_TESTS_PASSED`）、`TestOHealthFeedConsumer`（`ALL_OHEALTH_FEED_CONSUMER_TESTS_PASSED`）、`TestAlignmentV2`（`ALL_ALIGNMENT_V2_TESTS_PASSED`）。
  - 6 个新增 DexKit 锚点已对照反编译高德 `17.06` 静态核对存在。
  - `MiUmsVerifier-v0.3.4.apk` 构建与本地签名一致性校验通过（与 `MiUmsVerifier-v0.3.3.apk` 同一证书）。
- **待实机验证**：
  - 高德 `16.16.6.2013` 运行时 6 个新增 DexKit 目标命中情况、实际 `cardData` 下一站字段键名及公交/地铁真机全流程（建议开启 `observe=true` 导出报告复核）。

---

## v0.3.3 (`versionCode=10`)

### 修复与改进
- **修复授权消费端可见性与广播发送者身份校验**：
  - `LiveFeedProvider.enforceConsumerAllowed` 优先校验 AMS 验证过的 `getCallingPackage()`（`com.heytap.health` / `dev.ohealth.bridge`），再回退 `pm.getPackagesForUid(uid)`，避免 ROM 应用列表/隐藏应用策略导致合法消费端被误拒。
  - `FeedManager.onMutated` 在 Android 14+ 发送 `ACTION_FEED_CHANGED` 时附带 `BroadcastOptions.setShareIdentityEnabled(true)`，使消费端 `getSentFromPackage()` 可靠校验来源包名。
- **新增 `AMAP_HOOK` 通道并接入高德 Hook 实时数据**：
  - `FeedProtocolV1` 与 `LiveFeedProvider.getCapabilities` 新增 `AMAP_HOOK` 通道；`ControlProvider` 新增 `reportAmapFeed`（仅允许自身或 `com.autonavi.minimap` 调用），`ping` 版本更新为 `0.3.3`。
  - `AmapDexKitResolver` 升级 `CACHE_SCHEMA = "v2"`，新增 `navi_manager_register` 与 `navi_manager_get_instance` 两个 DexKit 匹配目标（未命中时优雅降级）。
  - `AmapHooks` 在 `anyAmapHookEnabled()` 为真时独立转发（不再依赖 `hookObserve` 追踪开关）：`103` 公交/地铁 `cardData`（含 `planData`、`location.index`、`remainStations`、`userStop`/`arrived`）、`111` 锁屏增量（红绿灯/车道/`directionCount`/`iconType`/`resetDrive`）、`NaviManager` `eventType==1` 全程剩余距离/时间/进度（节流 2s，被动 Hook + 按需注册 `AmapNaviObserverDex`）以及 `bizEnd`（`101/102/103/111/201/202`，`113` 不结束 `111`）。
- **对齐 CH2 / CH4 / CH6 标准化字段与模板语义**：
  - CH2 驾车标题统一为 `<distance><unit>后<operation>`（与 `AmapMessageParser` 一致），提取 `directionIcons` 数量为 `directionCount`，保持路口距离 `distanceMeters` 与全程剩余距离 `remainMeters` 严格分离。
  - CH4 优先按 `eventBody.route_type` 判定步/骑行（`0`=walk, `1`=ride）后再计算 `sessionKey`；补齐 `route_total_dist` 进度计算、`icon`、`remain_length`（`stepMeters`）、`gpsSignalStatus`、`isOverview` 及 `isArrived`/`status==3` 结束判定；补齐高德打车（`536877203` / `ridehailing` / `rideHailingData`）`title`/`shortTitle`/`ticker`/`content`/`des`/`desc1` 提取。
  - CH6 标准化载荷保留 `islandPicKey`，供消费端合成 `param_island.smallIslandArea.picInfo.pic`。
  - `FeedSessionRegistry` 新增 15s 驾车全程指标缓存与合并、`mergeAmapDriveDelta`（不刷新 CH2 TTL，防止停更路线永存）及 `removeByPrefix`。

### 测试状态
- 待构建、签名一致性校验与主机 JVM 联调测试；实机验证（高德驾车/公交地铁/步骑/打车及 `MiUmsVerifier` 与 `OHealthBridge v2.107.1` 联调）待真机执行。

---

## v0.3.2 (`versionCode=9`)

### 修复与改进
- **修复 CH6 焦点通知 TTL 单位错误与短 `islandTimeout` 误淘汰问题**：
  - 按 Xiaomi HyperOS 规范区分两个字段：`miui.focus.param.timeout` 单位为 **分钟**（默认 720 min），此前误按秒换算（偏短 60 倍）；`param_island.islandTimeout` 单位为 **秒**（默认 60s），仅控制顶部胶囊收起，**不**代表会话消失，此前将其兜底作会话 TTL 会导致外卖备餐/配送等静默期提前退出队列。
  - `FeedProtocolV1` 细化默认与上限 TTL（导航 `2m`、公交/地铁 `10m`、已送达兜底 `5m`、外卖/打车/通用焦点 `2h`、取件码/12306/航班 `12h`、短终态 `5s`、上限 `12h`）；`FeedNormalizer` 改为调用 `resolveCh6TtlMs` 并将 `timeoutMin` 独立透传至 `payload`（保留 `islandTimeoutSec` 仅作胶囊提示）。
  - `FeedEnvelope` 新增 `withPreservedPostTime`，`FeedSessionRegistry.upsert` 在会话刷新时保留首次 `postTimeMs`、仅推进 `updatedAtMs` 实现滑动过期窗口。
- **CH2 巡航红绿灯会话隔离与字段透传**：`FeedNormalizer.normalizeCh2Share` 将高德巡航红绿灯（`Navigation.NotifyCruiseTrafficLightStatus` / `serviceId=536878516`）独立至 `ch2:com.autonavi.minimap:cruise_traffic:default`（`navMode="cruise_traffic"`），避免与驾车导航（`536878696`）互相覆盖；透传 `trafficLightStatus`、`trafficLightDirection`、`trafficLightRemainSeconds`、`countDownTimestamp` 原始标量或数组；CH2 公交/地铁会话 TTL 调整为 `10m`。
- **增强诊断报告第 5 节 Feed v1 预览**：活跃会话行显示可读 TTL（`s`/`m`/`h`）；新增「最近 Feed v1 标准化事件（尾部最多 10 条）」与最新 `UPSERT` 的精简 JSON 预览（自动省略超长 `rawFocusParam` / `rawFocusCustom`）。

### 测试状态
- **已验证（构建 / 主机单测 / 静态字节码校验）**：
  - 纯 Java 8 零 `android.*` 依赖检查通过（`PURE_JAVA_FEED_OK`）。
  - `TestFeedProtocolV1` 新增 `islandTimeout=60` 不误淘汰、`timeout=30` 分钟换算与滑动窗口、`已送达` `timeout=5`/默认 `5m`、取件码/12306 `12h` 及 CH2 巡航红绿灯隔离与透传用例，4 项主机校验全部通过（`ALL_FEED_V1_UNIT_TESTS_PASSED`、`ALL_CH6_UNIT_TESTS_PASSED`、`ALL_CH5_UNIT_TESTS_PASSED`、`ALL_10_MIPUSH_ANCHORS_UNIQUE_OK`）。
  - `bash build.sh` 构建与签名一致性校验通过（`versionCode=9`, `versionName=0.3.2`，与 `v0.1.2`–`v0.3.1` 同一本地测试证书）。
- **待实机复测**：
  - 安装 `v0.3.2` 后验证外卖长时间静默不掉出 Feed v1 队列、报告第 5 节尾部事件与 JSON 预览、开启高德 `observe=true` 补测 CH4 步骑行与驾车切后台红绿灯轨迹，以及 Phase 2 `OHealthBridge` 联调。

---

## v0.3.1 (`versionCode=8`)

### 修复与改进
- **修复 CH2 增量帧丢失转向箭头（`assets.turnIcon`）**：`FeedNormalizer` 透传 `isNavigationIconChanged` 标记；`FeedEnvelope` 新增 `withCarriedAsset`；`FeedSessionRegistry.upsert` 在 `isNavigationIconChanged=false` 且当前帧无新图时自动沿用上一帧 `turnIcon`（显式 `isNavigationIconChanged=true` 且为空图时正常清除）。
- **合成标准化 `payload.title`**：CH2 帧 `mainTitle` 为空时（高德驾车常态），自动拼装 `distance+distanceUnit` + `operation`（回退 `subTitle`）写入 `payload.title`，保留原始原子字段不变。
- **优化「清空记录」防误清与过期进程提醒（解决情况 B 困扰）**：
  - 点击「清空记录」弹出选择框，支持**「仅清事件流」**（保留已注册应用列表与 Feed 队列）或**「全部重置」**（清空应用列表、Feed 队列与资产缓存）。
  - UI 心跳行与 Markdown 报告自动对比 `PackageInfo.lastUpdateTime`：若目标进程（如 `com.xiaomi.xmsf`）心跳早于当前 APK 更新时间，醒目提示 **`⚠ 旧版进程待重启（请强停+启动）`**。
- **修正报告版本号与高德临时时间戳 ID 清理**：`RegistryStore.buildMarkdownReport` 改为动态读取当前 `versionName`（不再写死 `v0.2.1`）；`recordCh2Share` 限制 `activeEntities` 上限 32，且高德驾车 `deleteIntent` 自动清理纯数字临时时间戳 ID。

### 测试状态
- **已验证（构建 / 主机单测 / 静态字节码校验）**：
  - `bash build.sh` 构建与签名一致性校验通过（`versionCode=8`, `versionName=0.3.1`，与 `v0.1.2`–`v0.3.0` 同一本地测试证书）。
  - 主机侧 JVM 单元测试 `TestFeedProtocolV1`（含 CH2 `turnIcon` 沿用、显式清空与 `payload.title` 合成断言）、`TestFocusParamInspector`、`TestProtoWireInspector` 与 `10/10` MiPush 锚点校验全部通过。
- **已实测（`v0.3.0` / `v0.3.1` 真机反馈，Android 17）**：
  - CH6 淘宝闪购（`mipushSpoofFocusCap=true`）：17 次 `FOCUS_PUBLISH` 均返回 `PostedTarget`，`finalExtrasHasFocusParam=true`、`finalExtrasHasFocusPics=true`、`finalPicCount=8`，完整跑通接单（35%）→ 配送（75%）→ 送达（100%, `timeout=5`）全生命周期，普通图文下行（`pt=0`）正确区分不误判。
  - CH2 高德驾车（`16.16.6.2013`，`CACHE_HIT 15/18`）：捕获 `queryFeature(querySupportIntent)` 探测、20 帧 `SHARE`（含 4 次 `navigationIcon`）及结束 `DELETE`，导出时 Feed v1 `latestSeq=188`、`活跃会话数=0`、`缓存资产数=2`（`v0.3.0` 阶段亦已验证 31 帧刷新 + `deleteIntent` 闭环）。
- **待实机验证**：
  - 高德 `observe=true` 下的 `TrafficLight.isSupport` 轨迹与红绿灯卡片、CH4 步骑行推送及 Phase 2 联调。

---

## v0.3.0 (`versionCode=7`)

### 新增与改进
- **新增 `MiUMS Feed Protocol v1` 模块化输出层与只读导出端口（Phase 1）**：
  - 纯 Java 8 零 Android 依赖协议契约（`src/dev/miums/verifier/feed/`）：`FeedProtocolV1`、`FeedEnvelope`（含 `Lifecycle` / `DedupHint` / `AssetRef` 及跨 JVM/Android 一致的空值安全 JSON 编解码）、`FeedNormalizer`（归一化 CH2/CH4/CH6 异构载荷至 6 类标准模块：`FOCUS_PROGRESS` / `FOCUS_ACCESS_CODE` / `FOCUS_TRAVEL` / `NAVI_TURN` / `NAVI_TRANSIT` / `FOCUS_GENERIC`）与 `FeedSessionRegistry`（LRU 并发活跃表 + 有序环形增量日志 + `notificationId`/`entityId`/`intentName` 二级索引 + TTL 自动淘汰 + 持久化恢复）。
  - **高德 / 腾讯 / MiPush 协议统一归一化**：自动剥离 HTML 富文本、提取嵌套 `serviceId.map.default` / `serviceId.default`、将高德每帧变化的临时时间戳 ID 收敛为 `singleton_scene`、保留腾讯非纯数字 `distance` 引导文案（`distanceMeters=-1`）、支持 PNG/WebP/JPEG 魔数识别与 Base64 Data URI 解码。
  - **内容寻址资产缓存（`AssetVault`）**：基于 SHA-256 前 16 位去重缓存二进制图标与图片（单文件 ≤ 512 KB，总容量 ≤ 8 MB，最多 64 文件）；`MiPushHooks` / `FocusCapHooks` 有界提取焦点图（单次 ≤ 3 张、≤ 128px、单图 ≤ 32 KB、总计 ≤ 64 KB）并通过 `LiveFeedProvider.openFile()` 以只读 `ParcelFileDescriptor` 零拷贝分发。
  - **独立导出端口（`LiveFeedProvider`）**：`content://dev.miums.provider.feed`（严格与 `ControlProvider` 隔离），基于 UID + 包名白名单仅放行自身 UID、root/shell、`com.heytap.health` 与 `dev.ohealth.bridge`；提供 `ping` / `getCapabilities` / `getEventsSince` / `listActiveSessions` / `getSession` RPC 与 `/sessions` `notifyChange` + 无隐私载荷 `ACTION_FEED_CHANGED` 唤醒广播。
  - **本地焦点取消闭环**：`FocusCapHooks` 新增只读 `NotificationManager.cancel(String, int)` 与 `cancel(int)` 观测，通过 `ControlProvider` 放行的 `LOCAL_FOCUS_CANCEL` 及时关闭本地焦点会话。
  - **UI 与报告**：新增 `Feed v1` 环境状态行与「标准化卡片队列 (Feed v1)」卡片（点击可查看/复制标准 JSON），`清空记录` 同步清理 Feed 队列与资产缓存，Markdown 报告新增第 5 节 Feed v1 活跃会话汇总，「通道自检」新增第 7 项（并发多单 + 增量游标 + `openFile` PNG 资产流 + 精准取消隔离）。
- **新增双端协议规范文档**：[`docs/08_feed_protocol_v1.md`](docs/08_feed_protocol_v1.md)，明确与 `OHealthBridge` `experiment/only_miums` 对接约定（单槽位官方卡同 App 第 2 笔并发溢出至 4 槽位兼容卡 `536878999`、`FILL_GAP` / `PREFER_PROVIDER` 防重仲裁及联合孤儿卡对账）。

### 测试状态
- **已验证（构建 / 主机单测 / 静态字节码校验）**：
  - `bash build.sh` 构建与签名一致性校验通过（`versionCode=7`, `versionName=0.3.0`，与 `v0.1.2`–`v0.2.1` 同一本地测试证书 SHA-256 `38ed017d...f4cf67d7`）。
  - 主机侧 JVM 单元测试 `TestFeedProtocolV1`（`ALL_FEED_V1_UNIT_TESTS_PASSED`）、`TestFocusParamInspector`（`ALL_CH6_UNIT_TESTS_PASSED`）与 `TestProtoWireInspector`（`ALL_CH5_UNIT_TESTS_PASSED`）全部通过。
  - `arm64-v8a_normal_xmsf_v1.1.5_release.apk` 静态锚点校验：`10/10` 唯一匹配；Manifest 校验确认导出 `dev.miums.provider.feed` 且无 `miui.statusbar.notification.public` 冲突。
- **待实机验证**：
  - 真机「通道自检 #7」、真实 MiPush 多订单并发与图标 `AssetVault` 抓取、以及 Phase 2 `OHealthBridge`（`experiment/only_miums`）接收端联调。

---

## v0.2.1 (`versionCode=6`)

### 修复与改进
- **修复 `notifPublish` 最终状态误报（`finalFocus=false finalPics=false`）**：在 `magisk317/MiPushFramework v1.1.5` 中 `NotificationController.publish` 返回纯枚举（`PostedTarget` 等），不含 `Notification` 字段；现优先检查 `result` 的 `Notification` 字段，回退读取 `arg[4]`（`NotificationCompat.Builder`）的 `Bundle` 字段（`builder.mExtras`）或无参 `Bundle` getter，同时在日志中打印可读枚举名（如 `PostedTarget`）与 `extrasInspected` / `extrasSource` / `finalPicCount`。
- **修复 `FOCUS_PLAN` 图片计数缩减为 `pics=1`**：`hookFocusPlan` 补读 `arg[1]`（`PushMetaInfo`）的 `extra` 映射，与 `FOCUS_INBOUND` / `FOCUS_PUBLISH` 统计口径一致。
- **新增多通知 / 多应用并发会话区分（为接入 `OHealthBridge` 做准备）**：
  - `FocusParamInspector.resolveSessionIdentity(pkg, insp, notificationId)` 生成稳定复合会话键 `sessionKey`（`pkg|scene或business|order:<orderId>|nid:<notificationId>`，依次降级 `notifyId` → `notificationId_fallback`）并记录 `idStrategy`。
  - `MiPushHooks` 在 `FOCUS_PUBLISH` 上报 `sessionKey`、`idStrategy`、`postOwner`；在 `notifCancel` / `focusSlotCancel` 及 `cancel=true` 帧上透传 `isCancel=true` 与 `notificationId`。
  - `ControlProvider` 转发可选参数 `sessionKey`、`isCancel`、`notificationId`（兼容旧调用方）；`RegistryStore` 在 `AppRecord.activeEntities` 维护每应用并发活跃会话（上限 32）并在取消时清理对应 `sessionKey` 或 `|nid:<id>`。
- **修正 `miui.statusbar.notification.public` 归属文案**：新增 `resolveSystemProviderOwner`，系统宿主（如 `com.xiaomi.subscreencenter`）不再被误标为`（其他应用！）`。

### 测试状态
- **已验证（构建 / 主机单测 / 静态字节码校验）**：
  - `bash build.sh` 构建与签名一致性校验通过（与 `v0.1.2` / `v0.1.3` / `v0.2.0` 同一本地测试证书）。
  - 主机侧 JVM 单元测试 `TestFocusParamInspector`（含多订单/多场景/多应用/`notifyId`/`notificationId_fallback` 会话区分测试）与 `TestProtoWireInspector` 全部通过。
  - `arm64-v8a_normal_xmsf_v1.1.5_release.apk` 静态锚点校验：`10/10` 唯一匹配。
- **已实测（`v0.2.0` 基线，Xiaomi HyperOS）**：
  - `com.xiaomi.xmsf` 运行态 DexKit `SCANNED 10/10 (66ms)`，0.6s 内完整捕获 `com.taobao.taobao` 闪购 `param_v2` + `param_island` + 8 张图片下行链路（`FOCUS_ORDER_ID` → `FOCUS_INBOUND` → `FOCUS_PLAN` → `FOCUS_PUBLISH`，`isMiui=1`，返回 `PostedTarget`）。
- **待实机验证**：
  - `v0.2.1` 运行态 `builder.mExtras` 验真、`FOCUS_PLAN` 完整 `pics` 与多应用/多订单并发 `activeEntities` 区分及取消清理；
  - 非小米 / 类原生 ROM（`isMiui=2`）下 `FOCUS_PRESERVED` 保留透传与 `FocusCapHooks` 虚拟能力探测。

---

## v0.2.0 (`versionCode=5`)

### 新增与改进
- **新增 `CH6_MIPUSH` 跨 ROM 超级岛观测与透传桥接原型（`magisk317/MiPushFramework` `com.xiaomi.xmsf`）**：
  - `META-INF/xposed/scope.list` 新增 `com.xiaomi.xmsf`；`AndroidManifest.xml` `<queries>` 新增 `com.xiaomi.xmsf`。**不在 Manifest 声明 `miui.statusbar.notification.public` Provider**，避免在小米 HyperOS 上与系统 `com.android.systemui` 冲突导致 `INSTALL_FAILED_CONFLICTING_PROVIDER`。
  - `VerifierConfig` 新增 3 个默认关闭（`false`）的开关：`mipush_hook_observe`（CH6 全链路观测）、`mipush_preserve_focus_extras`（在非 MIUI 上保留原始 `miui.focus.*` extras 供 `OHealthBridge` 使用）、`mipush_spoof_focus_cap`（为三方应用虚拟 HyperOS 超级岛能力探测并观测本地焦点通知）。
  - `MiPushDexKitResolver` 通过 DexKit 2.3.1 动态定位 `magisk317/MiPushFramework` 10 个核心方法（零硬编码混淆名，含 APK 时间戳缓存与失败降级）；在官方小米 `com.xiaomi.xmsf`（0/10 命中）上安全上报 `STOCK_OR_UNSUPPORTED_XMSF` 并直接返回，不做任何 Hook。
  - `MiPushHooks` 实现注册请求/结果观测（严格不读 `regSecret`、`regId` 强制脱敏）、`miui.focus.param` / `miui.focus.param.custom` / `miui.focus.pic_*` 载荷解析、订单 ID 映射与取消追踪、区分服务端下发与 `MiPushIslandPayloadBuilder` 合成岛卡；开启 `mipush_preserve_focus_extras` 时采用 **Fail-Closed** 校验（重建 `Plan` 前后双重核对 `toString()` 标记，仅改 `attachMiuiFocusExtras=true` 且保持 `allowIslandProxy=false`），确保无损保留原始超级岛 JSON 与图片 Bundle。
  - `FocusParamInspector`（纯 Java 零 Android 依赖）：支持 `param_v2` / `param_v1` / `flat` / `custom_only` 解析、`miui.focus.pic_*` URL 查询参数/片段脱敏（防签名 token 泄露）及 `Plan.toString()` 标记解析。
  - `FocusCapHooks`（纯 Android Framework Hook，无 DexKit、无 Manifest 冲突）：按需仅在原生缺失或返回 `<=0`/`false` 时虚拟 `Settings.System("notification_focus_protocol") = 3` 与 `ContentResolver.call("miui.statusbar.notification.public", "canShowFocus") -> true`，并只读观测三方应用本地 `NotificationManager.notify` 中的 `miui.focus.*` 通知。
  - `ControlProvider` 版本号升至 `0.2.0`，放行 `com.xiaomi.xmsf`，新增 `reportMipushEvent`，并按严格白名单允许三方应用在开启 `mipush_spoof_focus_cap` 时回传自身 `FOCUS_CAP_PROBE` / `LOCAL_FOCUS_NOTIFY`（强制绑定真实调用包名防伪造）。
  - `MainActivity` 与 `RegistryStore` 新增 `MiPush` 环境/原生焦点协议检测行、3 个 CH6 开关、强停/启动 `MiPush` 快捷按钮、`CH6` 筛选标签与颜色区分（紫色 `FOCUS_PRESERVED` / 翠绿 `FOCUS_*` & `LOCAL_FOCUS_*` / 天蓝常规）、`com.xiaomi.xmsf` 置顶卡片、Markdown 报告 `CH6` 章节及第 6 项通道自检（模拟 `param_v2` `FOCUS_PRESERVED`）。

### 测试状态
- **已验证（构建 / 主机单测 / 静态字节码校验）**：
  - `bash build.sh` 编译打包并签名校验通过（与 `v0.1.2` / `v0.1.3` 使用同一本地测试证书）。
  - 主机侧 JVM 单元测试 `TestFocusParamInspector`（`ALL_CH6_UNIT_TESTS_PASSED`）与 `TestProtoWireInspector`（`ALL_CH5_UNIT_TESTS_PASSED`）全部通过。
  - `arm64-v8a_normal_xmsf_v1.1.5_release.apk`（`magisk317/MiPushFramework` `v1.1.5`）静态字节码锚点交叉校验：`10/10` 唯一匹配（`ALL_10_MIPUSH_ANCHORS_UNIQUE_OK`）。
- **待实机验证**：
  - 在非小米/类原生 ROM 上安装 `magisk317/MiPushFramework` 后勾选 `com.xiaomi.xmsf` 及目标三方应用，验证运行态 DexKit 扫描、真实服务端 `miui.focus.param` 捕获与保留、以及 `OHealthBridge` 对接闭环；在小米 HyperOS 上验证 `STOCK_OR_UNSUPPORTED_XMSF` 安全退避及无 Manifest 冲突覆盖安装。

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
