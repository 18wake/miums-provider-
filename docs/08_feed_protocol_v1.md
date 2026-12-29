# 08 · MiUMS Feed Protocol v1 双端端口与模块化模板规范

> 对应版本：`MiUmsVerifier v0.3.2` (`versionCode=9`)，Phase 1（提供方模块化导出端口）已实现并通过宿主机 JVM 单测、APK 构建校验以及 `v0.3.1` 淘宝闪购 CH6 与高德 CH2 驾车实机验证；Phase 2（`OHealthBridge` `experiment/only_miums` 分支接收端接入）待推进与实机联调。

---

## 1. 设计目标与架构分工

为解决多通道异构载荷（CH2 `IntelligentIntent`、CH4 `sharedDataCentre`、CH6 `MiPushFramework` 与本地焦点通知）在跨进程传递时的三类核心问题：

1. **单宿主包名并发混淆**：`com.xiaomi.xmsf` 下同时到达多个三方 App 或同一 App 的多笔订单时，必须给出确定性的 `(effectivePkg, sessionKey, idStrategy, notificationId)` 隔离键。
2. **发送端 / 接收端解耦**：提供方负责协议解析、HTML 清洗、嵌套字段归一化、资产去重缓存与生命周期追踪；消费方（`OHealthBridge`）只对接稳定、强类型的标准信封与回调接口，无需感知各厂商私有格式差异。
3. **跨进程可靠传输**：采用 **「推信号 + 拉增量/快照 + 文件描述符传图」三平面混合协议**，兼顾 ~1 Hz 导航低延迟、突发并发有序不丢帧、强杀/蓝牙重连全量对账，以及避免 Binder 1 MB `TransactionTooLargeException`。

```text
提供方 (MiUmsVerifier / MiUmsProvider)
  CH2 IntelligentIntentProvider ─┐
  CH4 SharedDataCentreProvider  ─┼─> FeedNormalizer ─> FeedSessionRegistry (LRU + Ring Log)
  CH6 ControlProvider (MiPush/  ─┘          │                    │
      FocusCapHooks)                        └─> AssetVault       │
                                                (SHA-256 落盘)   ▼
                                                         LiveFeedProvider
                                                  content://dev.miums.provider.feed
                                                    │          │            │
                                  1. notifyChange ──┘   2. call() RPC   3. openFile() PFD
                                     (+ 无载荷广播)        (增量/快照)     (零拷贝 PNG/WebP)
                                                    ▼          ▼            ▼
消费方 (OHealthBridge · experiment/only_miums)
  ExternalFeedClient ─> AssetCache ─> ExternalCardRouter (LiveCardSink)
                                         │
                                         ├─> 官方 Lite / 快递 / 12306 / 导航 (Layer 2)
                                         ├─> 单槽位官方卡同 App 第 2 笔并发 ─> 溢出至 CompatFluidChannel (536878999)
                                         └─> activeSbnKeys ∪ ext:miums:<sessionKey> ─> VirtualUmsProvider 对账
```

---

## 2. 端口规范（发送端 `LiveFeedProvider`）

- **Provider 类**：`dev.miums.verifier.provider.LiveFeedProvider`（与内部遥测 `ControlProvider` 完全隔离）
- **Authority**：`dev.miums.provider.feed`（`android:exported="true"`，**严禁**注册 `miui.statusbar.notification.public`）
- **URI 空间**：
  - `content://dev.miums.provider.feed/sessions`：变更通知锚点（每次 `UPSERT` / `REMOVE` / `CLEAR_ALL` 触发 `ContentResolver.notifyChange`）
  - `content://dev.miums.provider.feed/asset/<sha256_hex16>`：二进制图片流（`openFile` 只读 `mode="r"`，返回 `ParcelFileDescriptor`）
- **辅助唤醒广播**：`dev.miums.provider.action.FEED_CHANGED`（显式 `setPackage("com.heytap.health")`，仅携带 `latestSeq`、`eventType`、`sourceChannel`，无任何业务或个人隐私载荷）

### 2.1 `ContentProvider.call()` 标准 RPC 接口

| `method` | 入参 (`arg` / `extras`) | 返回 `Bundle` 字段 | 用途 |
| --- | --- | --- | --- |
| `ping` | 无 | `ok`, `protocolVersion=1`, `latestSeq`, `uptimeMs` | 存活探测 |
| `getCapabilities` | 无 | `ok`, `protocolVersion=1`, `providerPkg`, `providerVersion`, `channels[]`, `currentSeq`, `activeCount`, `assetCount` | 版本协商与能力发现 |
| `getEventsSince` | `sinceSeq` (long), `limit` (int) | `ok`, `protocolVersion=1`, `latestSeq`, `resetRequired` (bool), `eventsJson` (JSONArray) | 有序增量拉取；环形日志溢出时返回 `resetRequired=true` 触发消费方全量快照同步 |
| `listActiveSessions` | 可选 `channel` (String), `pkg` (String) | `ok`, `protocolVersion=1`, `latestSeq`, `activeCount`, `sessionsJson` (JSONArray) | 冷启动、蓝牙重连与孤儿卡全量对账 |
| `getSession` | `arg` 或 `extras.sessionKey` | `ok`, `protocolVersion=1`, `sessionJson` (JSONObject) | 单会话精确查询 |

### 2.2 访问控制（双向鉴权）

- **提供方侧**（已实现）：`LiveFeedProvider.enforceConsumerAllowed()` 基于 `Binder.getCallingUid()` 与 `PackageManager.getPackagesForUid()` 白名单校验，仅放行：
  - 自身 UID
  - root (`0`) / adb shell (`2000`)
  - `com.heytap.health`
  - `dev.ohealth.bridge`
  其余调用方一律抛出 `SecurityException`；`insert` / `update` / `delete` 与非 `"r"` 模式的 `openFile` 全部拒绝。
- **消费方侧**（Phase 2 契约）：通过 `resolveContentProvider("dev.miums.provider.feed")` 校验提供方包名（`dev.miums.verifier` / 未来 `dev.miums.provider`）及可选签名证书 SHA-256 指纹。

---

## 3. 统一信封规范（`FeedEnvelope`）

所有协议契约类均位于纯 Java 8 包 `dev.miums.verifier.feed`（`FeedProtocolV1` / `FeedEnvelope` / `FeedNormalizer` / `FeedSessionRegistry`），**零 `android.*` 依赖**，可直接镜像到 `OHealthBridge` 并在宿主机 JVM 单测。

```json
{
  "protocolVersion": 1,
  "eventSeq": 42,
  "eventType": "UPSERT",
  "sourceChannel": "CH6_MIPUSH",
  "hostPkg": "com.xiaomi.xmsf",
  "effectivePkg": "com.taobao.taobao",
  "sessionKey": "ch6:com.taobao.taobao:foodDelivery:order:ORDER_ID",
  "idStrategy": "orderId",
  "templateType": "FOCUS_PROGRESS",
  "serviceIdHint": "536878642",
  "lifecycle": {
    "state": "ACTIVE",
    "sequence": "101",
    "postTimeMs": 1735263400000,
    "updatedAtMs": 1735263400000,
    "ttlMs": 7200000
  },
  "dedupHint": {
    "notificationId": 1001,
    "orderId": "ORDER_ID",
    "notifyId": "n1",
    "postOwner": "PostedTarget",
    "nativePostedToTarget": true
  },
  "payload": {},
  "assets": {
    "mainIcon": {
      "hash": "0123456789abcdef",
      "mime": "image/png",
      "w": 96,
      "h": 96,
      "bytes": 2048,
      "uri": "content://dev.miums.provider.feed/asset/0123456789abcdef",
      "sanitizedUrl": "https://cdn.example.com/icon.png"
    }
  },
  "summary": "FOCUS_PROGRESS com.taobao.taobao | ..."
}
```

### 3.1 `sessionKey` 与 `idStrategy` 归一化规则

| 通道 | 策略 (`idStrategy`) | `sessionKey` 格式 | 说明 |
| --- | --- | --- | --- |
| CH6 (MiPush / 本地焦点) | `orderId` | `ch6:<effectivePkg>:<scene\|biz>:order:<orderId>` | 优先区分同 App 多订单 |
| CH6 | `notifyId` | `ch6:<effectivePkg>:<scene\|biz>:notify:<notifyId>` | 无 `orderId` 时次选 |
| CH6 | `notificationId` | `ch6:<effectivePkg>:<scene\|biz>:nid:<notificationId>` | 兜底按通知 ID 隔离 |
| CH2 (腾讯驾车等固定 ID) | `entityId` | `ch2:<pkg>:<mode>:<entityId>` | 支持 `deleteEntity` 精准关闭 |
| CH2 (高德驾车/公交/巡航红绿灯) | `singleton_scene` | `ch2:com.autonavi.minimap:<driving\|transit\|cruise_traffic>:default` | 屏蔽高德每帧变化的临时时间戳 ID；巡航红绿灯（`536878516`）与驾车导航（`536878696`）相互隔离 |
| CH4 (高德步骑/打车) | `entityId` / `singleton_scene` | `ch4:<pkg>:<walk\|ride\|taxi>:<instanceId\|default>` | `eventType=2` 触发 `REMOVE` |

### 3.2 `eventType`、`lifecycle.state` 与 TTL 语义（`v0.3.2`）

- `eventType`：`UPSERT` | `REMOVE` | `CLEAR_ALL`
- `lifecycle.state`：`ACTIVE`（进行中）| `DELIVERED`（已送达保留）| `TERMINAL`（取消/退款等短终态）| `CANCELLED`（已撤卡）
- **滑动过期窗口**：同一 `sessionKey` 刷新时保留首次创建的 `postTimeMs`，仅推进 `updatedAtMs`，过期判据为 `nowMs > updatedAtMs + ttlMs`。
- **HyperOS 焦点字段单位区分**：
  - `miui.focus.param.timeout`：单位为 **分钟**（默认 `720` min），对应通知/会话消失时间，独立透传为 `payload.timeoutMin`。
  - `param_island.islandTimeout`：单位为 **秒**（默认 `60` s），仅控制顶部胶囊收起，**不**作为会话 TTL 兜底，保留在 `payload.islandTimeoutSec` 仅作胶囊提示。

| 场景 / 模板 / 状态 | 默认 TTL | 说明 |
| --- | --- | --- |
| CH2 / CH4 驾车与步骑导航（`NAVI_TURN`） | `2m` (`120_000ms`) | 高频刷新场景 |
| 公交/地铁与 CH6 导航（`NAVI_TRANSIT` / CH6 `NAVI_TURN`） | `10m` (`600_000ms`) | 站点间低频更新 |
| `DELIVERED`（已送达未传 `timeout`） | `5m` (`300_000ms`) | 若传 `timeout`（分钟）则按 `timeout * 60_000ms` 计算 |
| 进行中外卖 / 打车 / 单车 / 通用焦点（`FOCUS_PROGRESS` / `FOCUS_GENERIC`） | `2h` (`7_200_000ms`) | 覆盖慢出餐/长配送静默期 |
| 取件码 / 取餐码 / 票务 / 12306 / 航班（`FOCUS_ACCESS_CODE` / `FOCUS_TRAVEL`） | `12h` (`43_200_000ms`) | 对齐 HyperOS 默认 `720` min（亦为 `MAX_TTL_MS` 上限） |
| `TERMINAL`（已取消/订单关闭/已退款） | `5s` (`5_000ms`) | 短终态自动收尾 |

---

## 4. 六大标准业务模块（`templateType` + `payload`）

| `templateType` | 典型来源 | 覆盖业务 | 核心标准化字段 | 对接 `OHealthBridge` (`experiment/only_miums`) |
| --- | --- | --- | --- | --- |
| `FOCUS_PROGRESS` | CH6 / CH4 | 外卖、打车、共享单车、配送进度 | `scene`, `business`, `brandName`, `title`, `subTitle`, `content`, `subContent`, `desc1`, `highlightTitle`, `highlightContent`, `islandLeft`, `islandRight`, `islandShort`, `progress` (`-1..100`), `progressPoints`, `progressColorHex`, `progressColorArgb`, `timeoutMin`, `islandTimeoutSec`, `plateNumber`, `stage`, `picSources` | `TaobaoSeedlingChannel` / `OfficialLiteSeedlingChannel` / `CompatFluidChannel` |
| `FOCUS_ACCESS_CODE` | CH6 | 快递取件码、取餐码、电影票/演出票 | 全部 `FocusData` 公共字段 + `codeCategory` (`express`/`food`/`ticket`), `code`, `storeOrStation` | `ExpressPickupChannel` (4 槽位 `536878933`) / `OfficialLite` / `CompatFluidChannel` (4 槽位 `536878999`) |
| `FOCUS_TRAVEL` | CH6 | 12306 火车/高铁、航班出行 | 全部 `FocusData` 公共字段 + `travelMode` (`train`/`flight`), `tripNo`, `gate`, `seat`, `status` | `TravelSeedlingChannel` (`536877079` / `536872751`) |
| `NAVI_TURN` | CH2 / CH4 / CH6 | 高德驾车/步骑/巡航红绿灯、腾讯驾车 | `intentName`, `serviceId`, `brandName`, `navMode` (`drive`/`walk`/`ride`/`cruise_traffic`), `title`（空 `mainTitle` 时自动合成）, `mainTitle`, `subTitle`, `roadName`, `operation`, `distanceText`（保留非纯数字引导文案）, `distanceUnit`, `distanceMeters`（非纯数字时为 `-1`）, `remainMeters`, `remainSeconds`, `progress`, `isNavigationIconChanged`, `trafficLightStatus`, `trafficLightDirection`, `trafficLightRemainSeconds`, `countDownTimestamp`, `assets.turnIcon` (PNG/WebP，增量帧未变时自动沿用) | `AmapSceneData` / `NavigationDelegate` (`536879184`) 及后续腾讯导航适配 |
| `NAVI_TRANSIT` | CH2 / CH6 | 公交/地铁实时到站与换乘 | `intentName`, `serviceId`, `brandName`, `navMode="transit"`, `mainTitle`, `subTitle`, `remainMeters`, `remainSeconds`, `progress` | 公共交通卡片 / `NavigationDelegate` |
| `FOCUS_GENERIC` | CH6 / CH2 / CH4 | 未归类新应用或扩展场景 | 完整 `FocusData` 公共字段 + `picSources` + 可选 `rawFocusParam` / `rawFocusCustom`（单字段上限 16,384 字符） | `FocusFluidCards` / `CompatFluidChannel` (`536878999`) |

---

## 5. 二进制资产缓存规范（`AssetVault`）

- 存储在提供方应用私有缓存目录 `cacheDir/feed_assets/<sha256_hex16>.bin`，采用 SHA-256 前 16 位十六进制内容寻址自动去重。
- 容量上限：单资产 `<= 512 KB`，总量 `<= 8 MB`，最多 `64` 个文件（LRU 淘汰）。
- Hook 进程内回传上限：`MiPushHooks` / `FocusCapHooks` 单次最多提取 3 张焦点图、缩放至 `<= 128px`、单图 `<= 32 KB`、总计 `<= 64 KB`，避免宿主机 IPC 阻塞。
- 支持通过魔数自动识别 `image/png`、`image/webp`、`image/jpeg`（兼容 CH2 Base64 Data URI 与裸 Base64）。

---

## 6. Phase 2 消费端接入约定（`OHealthBridge` · `experiment/only_miums`）

已与维护者确认的设计决策：

1. **接入目标分支**：基于 `18wake/OHealthBridge` 的 `experiment/only_miums` 分支新建功能分支实现接收端 `ExternalFeedClient` + `LiveCardSink` + `ExternalCardRouter`。
2. **同 App 多订单并发策略（单槽位官方卡）**：
   - 多槽位业务（如快递 `536878933` 4 槽位、兼容卡 `536878999` 4 槽位）直接按 `ext:miums:<sessionKey>` 分配独立槽位。
   - **单槽位官方 Lite 卡（如淘宝闪购 `536878642`、美团 `536878029` 等）**：第 1 笔活跃订单占用官方 slot 0；同 App 出现第 2 笔并发订单时，**自动溢出到 4 槽位 `CompatFluidChannel` (`536878999`)** 独立显示，不丢弃任何一笔实时单。
3. **双通道防重仲裁**：
   - `FILL_GAP`（默认）：通知栏已收到同 `(effectivePkg, notificationId)` 且带 `miui.focus.*` 时优先原生通知流；缺失焦点 extras 或走非通知通道（CH2 腾讯驾车、CH4 高德）时由 Feed 接管。
   - `PREFER_PROVIDER`（验证/统一模式）：由 Feed 统一接管并跳过匹配的 SBN，便于端到端回归测试。
4. **联合孤儿卡对账**：`NativeSeedlingClient.reconcileActiveNotifications` 的活跃集合合并为 `activeSbnKeys ∪ ext:miums:<sessionKey>`。
