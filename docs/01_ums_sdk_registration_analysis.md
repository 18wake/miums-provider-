# OPPO 流体云 / Pantanal UMS 注册与回调机制逆向分析报告

> **分析范围声明**：本次分析严格为只读静态逆向，未对 `18wake/OHealthBridge` 仓库做任何修改。两个上传样本均为 **OPPO 系统服务端 APK**（`com.oplus.pantanal.ums` 与 `com.coloros.sceneservice`），并非第三方业务 App APK，因此第三方 App 内部是否存在额外的云控、包名/ROM 开关或自定义签名校验，仍属于 **Unknown（待样本验证）**。
>
> **工具与方法说明**：当前远程 VM 未预装 `rea` MCP Server，因此按 `18wake/rea`（`reverse-engineer-anything`）的分阶段证据账本工作流执行，使用 `jadx 1.5.7`、`aapt2`、`apksigner`（build-tools `35.0.0`）与 Python/ripgrep DEX 静态分析完成。所有结论均严格区分 **Observed Static（静态观测）**、**Inferred（推断）** 与 **Unknown（待第三方 APK / 实机验证）**。

---

## 1. 核心结论（TL;DR）

**你的直觉是对的，但现实中 OPPO 流体云并不是“只有一条本地 SDK 注册回调通道”，而是三条并行的接入通道**：

| 通道 | 入口 / 协议 | 方向 | 能否做类 MiPush 的本地 `MiUMS` 接入？ | 关键限制 |
| :--- | :--- | :--- | :--- | :--- |
| **通道 1：本地 Seedling / CardWidget SDK ↔ UMS** | `content://com.oplus.pantanal.ums.IntentProvider` + `com.oplus.seedling.action.SEEDLING_CARD` + `ChannelClientProvider` ↔ `CardServiceServerProvider` | **双向**（App 触发意图；UMS 通过 `pull` / `notifyChange` 订阅，App 通过 `callback` 回传 `UIDataProto`） | **可行（最像 MiPush 模式）** | 1) SDK 本身**未见**对 `com.oplus.pantanal.ums` 的签名校验；2) 但 `OplusBuild.VERSION.SDK_VERSION >= 30`、`meta-data` 探测及部分 App 自身 Provider 的 `android:permission="com.oplus.permission.safe.ASSISTANT"` 仍需解决；3) 必须按第三方 APK 实测其内部业务门控 |
| **通道 2：OIntent（标准意图共享）→ SceneService** | `content://IntelligentIntent`（`shareIntent` / `deleteIntent` / `deleteEntity` / `queryFeature` / `getSid`） | **单向推送为主**（App 推 JSON 给 SceneService，后者落库并通过 `SeedlingTool.updateData()` 转推 UMS） | **高可行性（协议最轻量，甚至比通道 1 更简单）** | `IntelligentIntent` 是结构化 JSON（无 UPK 渲染负担）。但注意 `SceneService` 的 `IntelligentIntentProvider` 无 Manifest 权限，却在代码内校验**21 个预置包名 + SHA-1 签名白名单**（可云控 XML 覆盖）；而在**我们自己实现的 MiUMS** 中不需要校验第三方签名即可接收（仍需做安全隔离与限流） |
| **通道 3：云端到云端（OPPO Push MCS → SceneService）** | `SceneAppPushService` / `ScenePushService`（`RECEIVE_MCS_MESSAGE`）→ `ScenesPushManager` → 部分转为 `content://IntelligentIntent` | **云端下发**（第三方服务器 → OPPO 云 → MCS → SceneService → UMS） | **本地 `MiUMS` 无法直接截获** | 美团、饿了么、京东外卖、滴滴、大麦等部分业务主要/同时走 MCS 推送与 `host_less_card_config.json`（无宿主卡片动态更新）。因为流量不经第三方 App 本地调用 UMS，伪装本地 `MiUMS` 只能接管走通道 1/2 的场景，无法凭空拦截 OPPO 云端 MCS 通道 |

**一句话结论**：
- 想做“像 MiPush 一样让对应 APK 在我们的 `MiUMS` 注册/推送并拿到数据”，**技术上完全可行的是通道 1 和通道 2**，并且 `apk2` 内嵌的 OPPO 官方客户端 SDK **并未验证 UMS 签名**。
- 但 **OHealthBridge 当前的 `18wake/OHealthBridge:src/dev/ohealth/bridge/miums/VirtualUmsProvider.java`** 离承接第三方 App 还有明显差距：存在 **Bundle 返回键名不匹配**、**调用方权限拦截**、**缺少 `CardServiceServerProvider` / `IntelligentIntent` Authority**、以及 **Admin 方法与外部投递接口未隔离** 等关键问题（详见第 6 节）。

---

## 2. 样本身份、签名与静态覆盖度

### 2.1 样本清单

| 字段 | 样本 1 (`apk1.apk`) | 样本 2 (`apk2.apk`) |
| :--- | :--- | :--- |
| Drive 文件 ID | `<redacted-drive-id>` | `<redacted-drive-id>` |
| 包名 | `com.oplus.pantanal.ums` | `com.coloros.sceneservice` |
| `versionName` / `versionCode` | `17.26.6` / `17026006` | `17.13.6` / `17013006` |
| `minSdk` / `targetSdk` / `compileSdk` | `31` / `36` / `36` | `30` / `36` / `36` |
| 文件大小（字节） | `119,417,217`（113.9 MiB） | `57,768,989`（55.1 MiB） |
| SHA-256 | `ca84839ad3303fad3ca119acd9acbdac4e4c859eb4dbe77aca9ee371f8143db5` | `0b36fcb4b261a72b49786b7012e660cd6ed218e45ef9f593e4fefce9e6e3be28` |
| 角色定位 | Pantanal UMS 核心平台（服务端） | ColorOS 智慧场景服务（既是 `IntelligentIntent` / MCS 的**服务端**，也是 UMS 的**客户端**，内嵌 `seedling-support v4000011`） |
| JADX 反编译规模 | `classes.dex`–`classes6.dex`，17,642 顶层类（274 方法异常） | `classes.dex`–`classes5.dex`，13,076 顶层类（248 方法异常） |

### 2.2 签名证书（密钥轮换）

两个 APK 共享相同的 OPPO ColorOS 签名轮换链（DN：`EMAILADDRESS=oppo@oppo.com, CN=AndroidTeam, OU=ColorOS, O=OPPO, L=DongGuan, ST=GuangDong, C=CN`）：

- **新密钥**（`apk1`: minSdk 33+；`apk2`: minSdk 37+）
  - SHA-256：`159e6f37c336f2f41272542dbc1dc85721dd567ed4ac68ac13f2e43003ce0dce`
  - SHA-1：`39bad40aa2730a1914e27939c1c04529df320c98`
- **旧密钥**（`apk1`: minSdk 24–32；`apk2`: minSdk 24–36）
  - SHA-256：`64aafaf1d5bc9155a9e417a849e4f8eda1d0d1341667c28ed7c443c76f820b9a`
  - SHA-1：`16ecbd5bfa0c9601d5d469dc2ae49939c5406cfc`

### 2.3 REA 阶段检查表

| 阶段 | 状态 | 说明 |
| :--- | :--- | :--- |
| 样本校验（SHA-256 / badging / cert） | ✅ Observed Static | 已验证双样本完整性与签名轮换链 |
| Manifest 组件、权限与 meta-data 提取 | ✅ Observed Static | 已解析全部 provider/service/receiver/meta-data/queries |
| 关键 Assets 配置解析 | ✅ Observed Static | `service_info_config_v2.json`（216 服务）、`host_less_card_config.json`（16 服务）、`card_cloud_config.json`、`intent_config.json`、`support_pkg.json`、`seedlingsdk_plugin/config.json`（`170260004`） |
| 通道 1（SDK ↔ UMS 双向）追踪 | ✅ Observed Static | 已完整追踪探测、意图触发、发现、拉取/通知、回传 `UIDataProto` |
| 通道 2（`IntelligentIntent`）追踪 | ✅ Observed Static | 已完整追踪入口鉴权、硬编码 SHA-1 白名单、XML 云控、Delegate 分发、转推 `SeedlingTool.updateData()` |
| 通道 3（OPPO Push MCS）追踪 | ✅ Observed Static | 已追踪 `SceneAppPushService` → `ScenesPushManager` → `standard_intent` 转发 `IntelligentIntent` 及旧协议分发 |
| Java/Kotlin 层 JNI/Native 扫描 | ✅ Observed Static | 关键 IPC 包（`cardservice`、`ums/content`、`channel`、`intentshare`、`seedling`、`cardwidget`）**0** 个 `native` 方法、**0** 处 `System.loadLibrary`/`System.load` |
| `libuleflutter.so` 汇编逆向 | ⚪ 未覆盖（非 IPC 范围） | 位于 `apk1/assets/seedlingsdk_plugin/standard/lib_so/`，属 Flutter/UPK 渲染引擎插件，非注册通道 |
| 第三方业务 APK 内部调用逻辑 | ❓ Unknown | 需额外上传至少 1–2 个目标第三方 APK 实测验证 |
| 真机动态 Hook / IPC 抓包 | ❓ Unknown | 当前环境无真机连接 |

---

## 3. 总体架构与三条数据通道

### 3.1 通道 1：本地 App Seedling / CardWidget SDK ↔ UMS（双向 DataChannel）

这是最接近“App 集成 SDK → 向 UMS 暴露入口 → UMS 回调订阅 → App 推送卡片数据”的传统路径（样本 2 中的 `SceneSeedlingCardWidgetProvider` 本身就是这套客户端 SDK 的真实使用方）。

```mermaid
sequenceDiagram
    participant App as 第三方 App (含 seedling-support/cardwidget SDK)
    participant PM as PackageManager / Android 系统
    participant UMS as com.oplus.pantanal.ums (或未来的 MiUMS)

    Note over App,UMS: 阶段 A：环境与能力探测
    App->>App: OplusBuild.VERSION.SDK_VERSION >= 30 && API >= 33
    App->>PM: getApplicationInfo("com.oplus.pantanal.ums", GET_META_DATA)
    PM-->>App: isSeedlingCardSupport / isFluidCloudSupport / isSeedlingIntentSupport / abnormalModeSupport / isSupportMessenger / isCardServiceSupport
    opt abnormalModeSupport=true 或多实例查询
        App->>UMS: call(IntentProvider, "isFluidCloudSupport" / "isSeedlingSupport" / "isSystemSendIntentSupport" / "isUmsSupportMultiInstance" / "isServiceSupportMultiInstance")
        UMS-->>App: Bundle (is_fluid_cloud_support, is_seedling_support, is_system_send_intent_support, ...)
    end

    Note over App,UMS: 阶段 B：UMS 发现与注册（非 App 主动 register）
    UMS->>PM: queryIntentContentProviders(action="com.oplus.seedling.action.SEEDLING_CARD")
    PM-->>UMS: ProviderInfo + meta-data("oplus.seedling.provider" = "*.upk;*.package")

    Note over App,UMS: 阶段 C：App 触发意图（上线/状态变更/销毁）
    App->>UMS: call(IntentProvider, "start_intents" / "cancel_intents", intentValue JSON, reply Messenger / result_callback PendingIntent)
    UMS->>UMS: IntentProviderManager.checkPackageIsIllegal() (Entrance 枚举 OR 本地 ServiceInfo 表)
    UMS-->>App: 同步 result=0/1 + 异步 Messenger(what=0, resultCode) 或 PendingIntent.send(resultCode)

    Note over App,UMS: 阶段 D：双向数据回调（observe / pull / callback）
    UMS->>App: CallPuller: call(AppProvider, "pull", clientName, encodedCommands) 或 DefaultPuller: notifyChange(content://<server>/pull/<clientName>)
    App->>App: ChannelClientProvider -> observe / unObserve / request -> 业务生成 UI JSON
    App->>UMS: call(CardServiceServerProvider, "callback" / "batch_callback", RESULT_CALLBACK_ID(_LIST), RESULT_CALLBACK_DATA=UIDataProto[])
```

**关键认知修正**：
- 通道 1 **并不是** App 调用 `ums.register(callbackBinder)` 来主动注册！
- 真实机制是**声明式发现 + 反向拉取 + 主动回写**：
  1. App 在自身 `AndroidManifest.xml` 导出带 `com.oplus.seedling.action.SEEDLING_CARD` 的 `ContentProvider`（以及 `oplus.seedling.provider` meta-data）；
  2. UMS 通过 `Scanner.java` 和 `Scanner.h()` 扫描这些 Provider；
  3. App 在业务开始时调用 `IntentProvider` 的 `start_intents`（或 `cancel_intents`）通知 UMS“我有流体云事件”；
  4. UMS 通过 `CallPuller`（直接 `call("pull", ...)`）或 `DefaultPuller`（`ContentResolver.notifyChange`）唤醒 App 的 `ChannelClientProvider` 并下发 `observe` / `request` 命令；
  5. App 再通过 `CardServiceServerProvider` 的 `callback` / `batch_callback` 方法把 `UIDataProto` 字节流推回 UMS。

---

### 3.2 通道 2：OIntent（标准意图共享）→ SceneService → UMS

大量国内三方 App（特别是美团/支付宝停车/哈啰/朴朴/抖音团购/拼好饭等）接入的是更轻量的 **OIntent** 协议，把业务 JSON 直接投递到 `content://IntelligentIntent`。

```mermaid
flowchart LR
    A["第三方 App (OIntent SDK)"] -->|"call(content://IntelligentIntent, shareIntent / deleteIntent / deleteEntity)"| B["IntelligentIntentProvider (SceneService)"]
    B --> C{"隐私开关 + 鉴权<br/>isCallerSelf || 签名白名单 || ASSISTANT/COMPONENT_SAFE"}
    C -->|通过| D["IntentShareDataProcessor.j()<br/>解析 IntelligentIntent JSON"]
    D --> E["按 callingPkg#intentName 路由<br/>Koin Delegate (com.oplus.sdp.zc0.b)"]
    E --> F["Room DataCenterDatabase<br/>(27 个 support_data_center_domain)"]
    F --> G["UpkWidgetProviderDelegate<br/>SeedlingTool.updateData(card, json, options)"]
    G --> H["UMS (CardServiceServerProvider)"]
```

---

### 3.3 通道 3：OPPO 云端 Push MCS → SceneService → IntelligentIntent / UMS

部分头部服务（及 `host_less_card_config.json` 中列出的“无宿主卡”）走的是**云到云**路线：

```mermaid
flowchart LR
    Cloud["第三方业务云 / OPPO 云"] -->|"MCS 下发"| MCS["SceneAppPushService / ScenePushService<br/>(perm: SEND_PUSH_MESSAGE)"]
    MCS -->|"com.oplus.sdp.k70.a"| Mgr["ScenesPushManager.a() -> I()"]
    Mgr -->|"standard_intent: ScenesPushManager.K()"| II["acquireContentProviderClient('IntelligentIntent').call(...)"]
    Mgr -->|"legacy_intent / takeout_push / express_*"| Old["Koin Delegate (pc0.a / sc0.a)<br/>如 eleme / jingdong / damai / train"]
    II --> DC["SceneService DataCenter -> SeedlingTool.updateData()"]
    Old --> DC
    DC --> UMS["UMS (含 host_less_card 动态更新)"]
```

**已从 `apk2` 静态确认的 Koin 业务路由对比（Observed Static）**：

| 协议层 | Koin 接口 | 已观测到的具体业务模块 / 键名 |
| :--- | :--- | :--- |
| **OIntent (`content://IntelligentIntent`)** | `com.oplus.sdp.zc0.b` | `AliPayParkingIntentShareDelegate`（`com.eg.android.AlipayGphone#Mobility.NotifyParkingStatus`）、`AliPayChargeIntentShareDelegate`、`AlipayExpirationReminderIntentShareDelegate`、`AlipayStoreRecoModuleKt`、`HelloBatteryCharge/ReplaceIntentShareDelegate`（`com.jingyao.easybike#Mobility.NotifyBattery*Status`）、`PuPuIntentShareDelegate`（`pupu`）、`DouyinIntentShareDelegate`（`douyin_groupon`）、`PinHaoFanIntentShareDelegate`（`takeout_pinhaofan`） |
| **MCS Push（`standard_intent`）** | 转发回 `IntelligentIntent` | `ScenesPushManager.K()` 第 541–547 行将 `shareIntent` / `deleteIntent` / `deleteEntity` 直接 `call("IntelligentIntent", ...)` |
| **MCS Push（独立 / 旧协议）** | `com.oplus.sdp.pc0.a` / `sc0.a` | `TakeoutModuleV2`（`takeout_push`）、`EleMeModule`（饿了么）、`TakeoutJDModule`（京东外卖）、`ExpressModule`（`express_bind` / `express_event`）、`BusinessDaMaiModuleKt`（`cn.damai_show_ticket`）、`BusinessTrainModuleKt`（`com.MobileTicket_train_status`） |

> **关键发现**：`apk1` 的 `assets/host_less_card_config.json`（version `202512011421`）列出了 **16 个无宿主卡片 `serviceId`**，在 `ServiceDecisionManager.p()` 中通过 `[filterNoHostService]` 参与 `doUmsDynamicUpdateData` 动态数据更新，覆盖：支付宝外卖(`536875052`)、支付宝网约车(`536875051`)、支付宝自提(`536875050`)、饿了么外卖(`536877201`)、高德打车(`536877203`)、滴滴打车(`536877202`)、携程(`536875263`)、同程(`536874732`)、高德骑行(`536878018`)、快递流体云(`536878265`)、淘票票(`536878360`)、大麦桌面/流体云(`536878299`/`536878300`)、淘宝闪购(`536878642`)、饿了么更名淘宝闪购(`536878973`)、支付宝地铁乘车码(`536879034`)。

---

## 4. 关键 IPC 契约与鉴权细节（Observed Static）

### 4.1 `IntentProvider`（`com.oplus.pantanal.ums.IntentProvider`）

- **Manifest 权限**：**无**（`exp=true`，无 `android:permission`）。
- **源码**：`IntentProvider.java`、`SupportHelper.java`。
- **支持探测方法与精确返回键名**（**注意与 OHealthBridge 当前实现不一致！**）：

| `call()` 的 `method` | 入参 `extras` | 返回 `Bundle` 键名与类型 | 真实计算来源（`SupportHelper`） |
| :--- | :--- | :--- | :--- |
| `isFluidCloudSupport` | 无 | `is_fluid_cloud_support` (`boolean`) | `metaData.isSeedlingCardSupport && isFluidCloudSupport` |
| `isSeedlingSupport` | 无 | `is_seedling_support` (`boolean`) | `metaData.isSeedlingCardSupport` |
| `isSystemSendIntentSupport` | 无 | `is_system_send_intent_support` (`boolean`) | `metaData.isSeedlingCardSupport && isSeedlingIntentSupport` |
| `isUmsSupportMultiInstance` | 无 | `isUmsSupportMultiInstance` (`boolean`) | `metaData.isUmsSupportMultiInstance` |
| `isServiceSupportMultiInstance` | `key_service_ids` (`ArrayList<String>`) | `isServiceSupportMultiInstance` (`HashMap<String, Boolean>`) | `isSupportMultiInstance() && ...` 且在多实例白名单内 |

- **意图触发方法**：`start_intents` / `cancel_intents`
  - **`extras` 字段**：
    - `intentValue`：`JSONArray` 字符串，单条元素字段由 `nl/d.java:840-846` 与 `StaticAndDecisionSdk$sendIntents$1.java` 解析，包含：`timestamp` (`long`), `action` (`String`), `flag` (`int`), `data` (`String`), `options` (`String`), `card_options` (`String`), `instance_id` (`long`), `serviceInstanceId` (`String`), `isSupportMultiInstance` (`boolean`)。
    - `reply`：`IBinder`（`Messenger`，当 `com.oplus.pantanal.ums` 的 `isSupportMessenger=true` 时使用）。
    - `result_callback`：`PendingIntent`（降级回调通道）。
  - **同步返回值**：`Bundle { "result": 1 }`（成功接收）或 `{ "result": 0 }`（被拒）。
  - **异步回执**（`nl/d.java:853-899`）：
    - 若存在 `reply` Binder：发送 `Message(what=0)`，`data` 含 `resultCode` (`int`), `action`, `flag`, `timestamp`, `serviceInstanceId`, `isSupportMultiInstance`。
    - 否则若存在 `result_callback`：调用 `pendingIntent.send(resultCode)`（已知错误码如 `3`=空/无效、`7`=时间戳过旧）。
- **调用方鉴权**：`IntentProviderManager.checkPackageIsIllegal()` 允许以下任一条件通过：
  1. 位于 `Entrance.java` 枚举中（`com.coloros.assistantscreen`, `com.android.launcher`, `com.android.systemui`, `com.oplus.pantanal.ums`, `com.oplus.ocar`, `com.heytap.health`, `com.coloros.calendar`, `com.heytap.quicksearchbox`, `com.oplus.seedling.hostapp` 等）；
  2. **或** `callingPackage` 存在于本地 `ServiceInfo` 表（`support/d.java`）中。

### 4.2 `CardServiceServerProvider`、`CardDataProvider` 与 `ExternalProvider`

| Provider / Service | Authority / Action | Manifest 权限 | 角色与代码依据 |
| :--- | :--- | :--- | :--- |
| `CardServiceServerProvider` | `com.oplus.pantanal.ums.cardservice.provider.CardServiceServerProvider` | **无** (`exp=true`) | **生产者回写入口**。接收 App 的 `callback` / `batch_callback`（携带 `RESULT_CALLBACK_ID(_LIST)` 与 `RESULT_CALLBACK_DATA` 的 `UIDataProto` 字节流）。`CardServiceServerProviderProxy.java:121-200` 仅检查包名是否在 `cardRecordManager` / `cardCreatorRepository` 中 |
| `CardReqService` | `coloros.intent.action.ums.server.cardreq` | **无** (`exp=true`) | `Messenger` 卡片订阅请求服务（`CardSubscribeReqService.java`），鉴权配置来自 `assets/serverconfig/preset/card_cloud_config.json`（`packagesPermission` 位掩码与 `cardSubscriptionExtra` 卡片类型表，`CardReqConfigRepository.java:161-214`） |
| `ExternalProvider` | `com.oplus.pantanal.ums.statictis` | `com.oplus.permission.safe.ASSISTANT` | **消费者/宿主侧**（如健康、负一屏）查询 `upk/*`、`services`、`engine_version`、`queryFluidCloud`（`ExternalProvider.java:76-157`） |
| `CardDataProvider` | `com.oplus.pantanal.ums.cardService.provider` | `com.oplus.permission.safe.ASSISTANT` | 消费者/宿主侧的 `ChannelServerProvider`（`CardDataProvider.java:8-15`） |
| `DecisionService` | `com.oplus.ums.BIND_INTENT_SERVICE` | `com.oplus.permission.safe.ASSISTANT` | 系统意图决策绑定服务 |

- **`UIDataProto` 字段**（`UIDataProto.java:26-36`）：
  - `1: cardId` (`int32`), `2: data` (`bytes`, 业务 JSON 数据), `3: idMaps` (`map<string,int32>`), `4: name` (`string`), `5: version` (`int64`), `6: themeId` (`int32`), `7: value` (`bytes`), `8: forceChangeCardUI` (`bool`), `10: layoutName` (`string`), `11: extraMsg` (`string`).

### 4.3 客户端 SDK（`seedling-support v4000011` / `cardwidget` / `channel.client`）环境校验

对 `apk2` 中全部 4 个 SDK 包目录执行无截断正则扫描（`getPackageInfo|signingInfo|signatures|GET_SIGNING_CERTIFICATES|GET_SIGNATURES|checkSignatures|OplusBuild`），**总共仅命中 6 行**：

1. `AssistantScreenSelector.java:33`：仅读取 `com.oplus.smartengine` 的 `versionCode`；
2. `SeedlingClient.java:213` 与 `UtilsKt.java:33`：均检查 `Build.VERSION.SDK_INT >= 33 && OplusBuild.VERSION.SDK_VERSION >= 30`。
3. `BaseTool.java:311-387`：校验 `UserManager.isUserUnlocked()` 并读取 `com.oplus.pantanal.ums` 的 `meta-data`（`isSeedlingCardSupport`, `isFluidCloudSupport`, `isSeedlingIntentSupport`, `abnormalModeSupport`, `isSupportMessenger`, `isUmsSupportMultiInstance`）。
4. **未见**任何对 `com.oplus.pantanal.ums` 签名的校验（Observed Static，仅针对 `apk2` 内嵌的 SDK 版本）。
5. **重要差异/缺陷观测**：`BaseSeedlingCardStrategyProvider` 与 `BaseCardStrategyProvider` 内虽然写了调用方白名单（`assistantscreen`/`cardservice`/`FLAG_SYSTEM`），但在末尾存在无条件 `return true;`；不过单个应用仍可能在 Manifest 中为 Provider 声明 `android:permission="com.oplus.permission.safe.ASSISTANT"`（如 `apk2` 的 `SceneSeedlingCardWidgetProvider`），在 Binder/AMS 层拦截非系统签名调用方。因此未来若 `MiUMS` 需主动 `call("pull")` 第三方 App 的 `SEEDLING_CARD` Provider，可能需要通过 LSPosed 在目标 App 侧或 `system_server` 处理权限校验（取决于目标 App 是否在 Manifest 加了权限）。

### 4.4 `IntelligentIntentProvider`（`content://IntelligentIntent`）

- **Manifest 权限**：**无**（`exp=true`）。
- **方法**：`shareIntent`, `deleteIntent`, `deleteEntity`, `queryFeature`, `getSid`。
- **代码鉴权**（`IntelligentIntentProvider.java:481-578`）：先检查隐私开关 `getUserProfileProvider().a()`，再检查 `isCallerSelf() || isInSignedWhiteList() || hasSafePermission()`。
- **内置硬编码白名单**（`SceneAppXmlParse.java:97`，共 **21 个包名 + SHA-1 指纹**，并可通过 RUS XML 标签 `<intent_share_white_list>` 动态覆盖，见 `SceneAppXmlParse.java:1023-1055`）：
  - 含 `com.coloros.sceneservice`, `com.autonavi.minimap`（高德）, `com.eg.android.AlipayGphone`（支付宝）, `com.dianping.v1`（大众点评）, `com.jingyao.easybike`（哈啰）, `com.pupumall.customer`（朴朴）, `com.sankuai.meituan` / `com.sankuai.meituan.takeoutnew`（美团/外卖）, `com.sankuai.movie`（猫眼）, `com.tongcheng.android`（同程）, `com.taobao.trip`（飞猪）, `cn.damai`（大麦）, `com.tencent.map`（腾讯地图）, `com.tencent.mm`（微信）, `com.tencent.qqsports`, `com.midea.ai.appliances`, `com.ss.android.ugc.aweme`（抖音）, `com.heytap.speechassist`, `com.heytap.opluscarlink`, `com.teamtalk.im`, `com.teamtalk.ims`。
- **`IntelligentIntent` JSON Schema**（`IntentShareDataProcessor.java:192-249`）：
  - `intentName` (`String`), `intentVersion` (`String`), `identifier` (`String`), `timestamp` (`long`), `serviceId` (`JSONObject`), `intentAction` (`{ actionType, actionTime: { startTime, endTime }, actionStatus, actionPolicy }`), `intentEntity` (`JSONObject`), `extra` (`JSONObject`).

---

## 5. `apk1` 预置 `meta-data` 关键基线

第三方 SDK 探测 `com.oplus.pantanal.ums` 时实际读取的核心 `meta-data`（已从 `apk1` Manifest 验证）：

```text
isSeedlingCardSupport = true
isSeedlingIntentSupport = true
isFluidCloudSupport = true
isCardServiceSupport = true
abnormalModeSupport = true
isSupportMessenger = true
isUmsSupportMultiInstance = true
supportWatch = 1
supportWatchMultiInstance = true
seedlingEngineVersion = 3000022
PANTANAL_CARD_VERSION = 10030130
```

另：`apk1/assets/serviceId/service_info_config_v2.json` 共登记 **216 个服务**，按包名 Top 6 为：`com.coloros.sceneservice` (46), `com.oplus.seedlingdemomode` (27), `com.oplus.pantanal.ums` (15), `com.oplus.aimemory` (12), `com.oplus.linker` (9), `com.coloros.weather2` (6)。`apk1/assets/seedlingsdk_plugin/config.json` 中插件版本为 `170260004`（`minSupportVersion: 13001001`）。

---

## 6. 与 OHealthBridge 现有 `MiUMS` 的差距分析

当前仓库基线：`dev.ohealth.bridge` `2.105.5` / `versionCode=250`（`18wake/OHealthBridge:AndroidManifest.xml#L1-L42`、`18wake/OHealthBridge:src/dev/ohealth/bridge/miums/VirtualUmsProvider.java`）。

| 维度 | 真实 OPPO UMS / SceneService 要求 | OHealthBridge 现状 | 风险 / 缺口 |
| :--- | :--- | :--- | :--- |
| **Authority 声明** | 通道 1：`com.oplus.pantanal.ums.IntentProvider` + `com.oplus.pantanal.ums.cardservice.provider.CardServiceServerProvider`；通道 2：`IntelligentIntent` | 仅有 `decision;scenedecision;statictis;IntentProvider`（`VirtualUmsProvider`） | 缺少 `CardServiceServerProvider` 与 `IntelligentIntent` 两个关键接入入口 |
| **探测返回值键名（Bug）** | `is_fluid_cloud_support`、`is_seedling_support`、`is_system_send_intent_support`、`isUmsSupportMultiInstance`、`isServiceSupportMultiInstance` | `18wake/OHealthBridge:src/dev/ohealth/bridge/miums/VirtualUmsProvider.java#L816-L824` 返回的是 `is_seedling_card_support` 和 `is_seedling_intent_support`，缺失 `is_seedling_support`、`is_system_send_intent_support` 及多实例键值 | **直接导致**走 `abnormalModeSupport` / `IntentProvider` 探测能力的 SDK 判定不支持 |
| **调用方鉴权与安全隔离** | 外部入口（`IntentProvider` / `CardServiceServerProvider` / `IntelligentIntent`）面向三方 App 开放（无 Manifest 权限），靠业务白名单控制 | `18wake/OHealthBridge:src/dev/ohealth/bridge/miums/VirtualUmsProvider.java#L161-L169` 仅放行 `myUid`、`0`、`2000` 和 `com.heytap.health` | **严重架构耦合风险**：决不能简单放开 `VirtualUmsProvider.permitted()`！必须把面向三方 App 的外部接收 Provider 与内部 `miumsSetState` / `miumsSubscribe` / `miumsSetUpk` 管理 Provider **彻底拆分** |
| **包信息与 `meta-data` 伪装** | SDK 读取 `getApplicationInfo("com.oplus.pantanal.ums", GET_META_DATA)` 且检查 `OplusBuild.VERSION.SDK_VERSION >= 30` | 未针对三方 App 进程注入 `com.oplus.pantanal.ums` 的虚拟 `ApplicationInfo` / `meta-data` 或 `OplusBuild` | 在非 OPPO ROM 或未装真实 UMS 的设备上，三方 App 会在探测阶段直接短路退出 |
| **`UIDataProto` 解析** | App 通过 `callback`/`batch_callback` 推送 protobuf 字节数组 `UIDataProto` | 尚无 protobuf 解析与通道管理（`CallPuller` / `DefaultPuller`） | 通道 1 落地必需 |
| **真机冲突规避** | 若手机本身为 ColorOS（已安装 `com.oplus.pantanal.ums` / `com.coloros.sceneservice`），系统不允许两个 App 抢占同一 Authority | `VirtualUmsProvider` 通过 `android:enabled="false"` 实验开关切换，通常仅在非 ColorOS 或无真实 UMS 环境独占 Authority | 在 ColorOS 上无法直接注册同名 Authority，而在非 ColorOS（如小米/类原生）上才能实现“类 MiPushFramework”独占接管 |

---

## 7. 类 MiPush 的 `MiUMS` 落地架构蓝图

建议按**风险与收益由易到难**分三阶段演进（严格保持 `OHealthBridge` 只读隔离，本文仅做方案设计）：

### 阶段 1：独立拆分 Provider + 优先打通 **通道 2（`IntelligentIntent`）**
- **新增独立外部入口 Provider**（如 `ExternalIntelligentIntentProvider`，`authorities="IntelligentIntent"`），与 `VirtualUmsProvider`（内部管理与健康消费端）严格隔离，杜绝三方 App 越权调用 `miums*`。
- 实现 `shareIntent` / `deleteIntent` / `deleteEntity` / `queryFeature` / `getSid`：
  - 按 `callingPackage` + `intentName` 做白名单与限流校验；
  - 将标准 JSON 映射为 `OHealthBridge` 现有的 `UmsBusiness` / `ServiceState` 模型（无需反向 `call("pull")`，也无需解析 `UIDataProto`）；
  - 直接复用 `VirtualUmsProvider` 现有的决策/订阅/Watch 投递链路。
- **适用边界**：覆盖主动走 `content://IntelligentIntent` 的 App（支付宝停车/充电、哈啰换电/充电、朴朴、抖音团购、美团/高德等可能视客户端版本而定——需目标 APK 确认）。

### 阶段 2：补齐 **通道 1（`IntentProvider` + `CardServiceServerProvider` + 反向发现/拉取）**
- 将 `IntentProvider` 与 `CardServiceServerProvider` 也从 `VirtualUmsProvider` 拆出（或严格按 `getAuthority()` + 方法白名单隔离，禁止任何外部调用触达 `miums*`）。
- 修正探测方法的精确返回值键名（`is_fluid_cloud_support`, `is_seedling_support`, `is_system_send_intent_support`, `isUmsSupportMultiInstance`, `isServiceSupportMultiInstance`）并补齐 `start_intents` / `cancel_intents` 的 `Messenger("reply")` 与 `PendingIntent("result_callback")` 回执。
- 实现轻量化 `ChannelServer`：
  - 扫描目标 App 的 `com.oplus.seedling.action.SEEDLING_CARD` Provider；
  - 收到 `start_intents` 后，按 `CallPuller`（`call("pull", ...)`）或 `DefaultPuller`（`notifyChange`）下发 `observe` 命令；
  - 在 `CardServiceServerProvider` 接收 `callback` / `batch_callback`，解析 `UIDataProto` 中的 `data`（JSON 业务数据），映射为 `MiUMS` 卡片状态并推送手表。

### 阶段 3：针对性 LSPosed 适配（按目标 APK 实测结果最小化引入）
- 若在非 ColorOS 设备上运行：
  1. 针对目标三方 App 的 `PackageManager.getApplicationInfo("com.oplus.pantanal.ums", ...)` 返回包含第 5 节 `meta-data` 的虚拟信息；
  2. 若目标 App 内部检查 `Build.BRAND` / `OplusBuild.VERSION.SDK_VERSION`，按需在目标 App 作用域做最小适配（遵循 `AGENTS.md` 要求使用 DexKit 匹配并带失败降级）；
  3. 若目标 App 的 `SEEDLING_CARD` Provider 声明了 `android:permission="com.oplus.permission.safe.ASSISTANT"`，评估是否需要在目标 App 或宿主侧解决调用权限（非 ColorOS 下该权限本身通常未由系统定义，但实际行为须以实测为准）。
- **明确放弃的边界**：对于仅走 **通道 3（OPPO 云端 MCS → `SceneAppPushService`）** 且客户端完全不调用本地 `IntentProvider` / `IntelligentIntent` 的业务，无法仅靠本地 `MiUMS` 接管（除非改用通知解析/无障碍等既有路径）。

---

## 8. 证据账本（Evidence Ledger）

| 编号 | 类别 | 关键事实 | 证据定位 |
| :--- | :--- | :--- | :--- |
| E1 | Observed Static | `apk1` 为 `com.oplus.pantanal.ums` `17.26.6` (`17026006`)，含 `isSeedlingCardSupport/isFluidCloudSupport/isSeedlingIntentSupport/abnormalModeSupport/isSupportMessenger/isUmsSupportMultiInstance=true` | `apk1_badging.txt`, `apk1_components.txt` |
| E2 | Observed Static | `apk2` 为 `com.coloros.sceneservice` `17.13.6` (`17013006`)，内嵌 `seedling-support v4000011` 与 `SceneSeedlingCardWidgetProvider` | `apk2_badging.txt`, `apk2_components.txt`, `BaseTool.java` |
| E3 | Observed Static | `IntentProvider` 无 Manifest 权限，返回 `is_fluid_cloud_support`、`is_seedling_support`、`is_system_send_intent_support`、`isUmsSupportMultiInstance`、`isServiceSupportMultiInstance` | `IntentProvider.java:21-92`, `SupportHelper.java:21-138` |
| E4 | Observed Static | `IntentProviderManager.checkPackageIsIllegal()` 校验 `Entrance.values()` 或本地 `ServiceInfo` 表 | `IntentProviderManager.java:115-138`, `Entrance.java:23-57` |
| E5 | Observed Static | `start_intents` 接收 `intentValue` JSON 数组，并通过 `reply` Binder (`Messenger`) 或 `result_callback` (`PendingIntent`) 回传 `resultCode` | `StaticAndDecisionSdk$sendIntents$1.java`, `nl/d.java:840-899` |
| E6 | Observed Static | UMS 通过 `queryIntentContentProviders("com.oplus.seedling.action.SEEDLING_CARD")` 与 `oplus.seedling.provider` meta-data 发现卡片提供方 | `Scanner.java:189-228,706-756` |
| E7 | Observed Static | `CardServiceServerProvider` 无 Manifest 权限，接收 `callback` / `batch_callback` 与 `UIDataProto` 字节流；`ExternalProvider` 与 `CardDataProvider` 受 `ASSISTANT` 权限保护（供健康/负一屏等消费侧使用） | `CardServiceServerProviderProxy.java:121-200`, `UIDataProto.java:26-36`, `ExternalProvider.java:76-157` |
| E8 | Observed Static | `apk2` 客户端 SDK 4 个包目录内**未见**对 `com.oplus.pantanal.ums` 的签名校验，仅存在 `SDK_INT >= 33 && OplusBuild.VERSION.SDK_VERSION >= 30`、`com.oplus.smartengine` 版本读取与 `meta-data` 探测 | `SeedlingClient.java:213`, `UtilsKt.java:33`, `AssistantScreenSelector.java:33`, `BaseTool.java:311-387` |
| E9 | Observed Static | `IntelligentIntentProvider` 无 Manifest 权限，代码内按 21 包硬编码 SHA-1 白名单 + `<intent_share_white_list>` RUS XML 鉴权 | `IntelligentIntentProvider.java:481-578`, `SceneAppXmlParse.java:97,1023-1055` |
| E10 | Observed Static | `ScenesPushManager.K()` 将 MCS `standard_intent` 转发至 `content://IntelligentIntent`；`host_less_card_config.json` 定义 16 个无宿主动态更新 `serviceId` | `ScenesPushManager.java:457-563`, `ServiceDecisionManager.java:6120-6160` |
| E11 | Observed Static | 关键 Java/Kotlin IPC 包中无 `native` 方法及 `System.loadLibrary` / `System.load` 调用 | ripgrep 静态扫描结果 |
| E12 | Observed Static | `OHealthBridge` `VirtualUmsProvider` 存在键名不匹配及权限/Authority 缺口 | `18wake/OHealthBridge:src/dev/ohealth/bridge/miums/VirtualUmsProvider.java#L161-L169`, `18wake/OHealthBridge:AndroidManifest.xml#L38-L41` |
| E13 | Inferred | 若目标三方 App 未额外硬编码校验 `com.oplus.pantanal.ums` / `com.coloros.sceneservice` 签名，且非 ColorOS ROM 允许 `OHealthBridge` 独占对应 Authority，则阶段 1（`IntelligentIntent`）和阶段 2（`IntentProvider` + `CardServiceServerProvider`）可在无云端配合下完成本地接管 | 由 E3–E9 推导 |
| E14 | Unknown | 具体第三方业务 App（如高德、美团、支付宝、滴滴、哈啰、航旅纵横、铁路 12306 等）在当前版本中究竟：1) 走通道 1、2 还是 3；2) 是否自带独立签名/ROM/云控拦截；3) 是否存在额外私有 `OIntent` 加密字段 | 需上传目标第三方 APK 静态分析及真机验证 |

---

## 9. 下一步建议（验证客户端门控）

如果你希望继续验证**具体某个 App 能不能真的连上我们的 `MiUMS`**，建议优先上传 **1–2 个你最想接入的第三方业务 APK**（按优先级推荐）：
1. **走通道 2（`IntelligentIntent`）的典型代表**：`com.eg.android.AlipayGphone`（支付宝，停车/充电等）或 `com.jingyao.easybike`（哈啰）或 `com.pupumall.customer`（朴朴）——用于确认 OIntent SDK 客户端是否校验 `com.coloros.sceneservice` 签名或云控开关；
2. **走通道 1（`SEEDLING_CARD` + `IntentProvider`）的典型代表**：高德地图（`com.autonavi.minimap`）或航旅纵横（`com.umetrip.android.msky.app`）——用于确认客户端是否自带签名校验、是否读取 `OplusBuild`、以及其 `SEEDLING_CARD` Provider 是否加了 Manifest 权限。
