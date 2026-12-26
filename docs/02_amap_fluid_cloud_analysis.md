# 高德地图（`com.autonavi.minimap` 17.06.0.2020）OPPO 流体云接入逆向分析报告

> **关联前置报告**：本报告承接 [ums_sdk_registration_analysis.md](01_ums_sdk_registration_analysis.md)（`com.oplus.pantanal.ums` `17.26.6` 与 `com.coloros.sceneservice` `17.13.6` 服务端分析），专门针对第三方业务客户端 **高德地图** 做端到端验证。
>
> **范围与方法声明**：本次分析严格只读，未修改 `18wake/OHealthBridge`（`git status` 干净）。遵循 `18wake/rea` 分阶段证据账本工作流，使用 `aapt2`、`apksigner`、`dexdump`（build-tools `35.0.0`）、`jadx 1.5.7` 与 Python DEX 扫描完成。所有结论严格区分 **Observed Static（静态观测）**、**Inferred（推断）** 与 **Unknown（AJX JS 脚本 / 真机云控待实测）**。

---

## 1. 核心结论（TL;DR）

**重大发现：高德地图根本没有使用“通道 1（`SEEDLING_CARD` + `IntentProvider` + `CardServiceServerProvider`）”接入 OPPO 流体云！**

对高德 `17.06.0.2020` 全部 8 个 DEX（45,834 个 Java 类）和 Manifest 完成扫描后，确认高德向 OPPO 输出流体云数据的**实际主力是两条本地单向 `ContentProvider.call()` JSON 推送通道**，且在 Java/DEX 层**完全不校验服务端签名**：

| 通道 | 目标 Authority / Action | 覆盖的高德业务与 `serviceId` | 是否校验服务端签名（Java/DEX） | 主要客户端门控 | MiUMS 接管难度 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **通道 2：OIntent** | `content://IntelligentIntent` (`queryFeature` / `shareIntent` / `deleteIntent`) | • **驾车导航** (`bizType=111`, `536878696`)<br>• **巡航红绿灯** (`bizType=112`, `536878516`)<br>• **通用模板** (`bizType=10200`：动态 `authority`/`intentName`，对应 `SceneService` 侧公交地铁 `536879316/536879317`、高德打车 `536879321`) | **否（0 签名校验）** | • 驾车：`NativesModuleWearable.areActivitiesEnabled()` 检查 `Build.BRAND`（`oppo`/`oneplus`/`realme`）+ 云控 `DriveLiveView.drive_liveview_switch == 1`<br>• 红绿灯：`Build.BRAND`（含 `vivo`）+ 云控 `external_traffic_light.oppo_switch != 0`<br>• 通用模板（`10200`）：Java 层**无品牌检查**（仅 `SDK_INT >= 26`），AJX 层未知 | **极低（最推荐）** |
| **通道 4（新发现）：快应用共享存储中心** | `content://com.nearme.instant.platform.sharedDataCentre` (`setOrUpdateSharedData`) | • **步行 / 骑行导航** (`bizType=101/102`, `536878018` / `536879317`)<br>• **高德打车** (`bizType=202`, `536877203`) | **否（0 签名校验）** | • 步骑行：Java 层**无 `Build.BRAND` 检查**！仅检查云控 `foot_ride_config.oppo_foot_ride == "1"`（**默认即 `"1"`**）<br>• 打车：Java 层**无 `Build.BRAND` 检查**，检查云控 `oppo_taxi_process.switch == 1` | **极低（最直接）** |
| **通道 5（非 UMS，直连健康 AIDL）** | `Intent("com.autonavi.minimap.wearable.action.connect")` → `com.heytap.health` | • 步行 / 骑行手表直连 (`bizType=101/102`, `amap_sdk_oppo_wearable`) | **否（仅按包名 `com.heytap.health` 匹配）** | 仅检查云控黑名单 `watch.wearable_black_list` 不含 `"OPPO"` | 已走 `com.heytap.health` 直连链路 |
| 负一屏卡片 / 闪回键（非流体云） | `HiBoardCardProvider` (`com.oplus.cardwidget`) / `FlashViewsManager` (`com.oplus.flashbacksdk`) | 负一屏桌面卡片（`com.coloros.assistantscreen`）与老式闪回键/AOD（`bizType=103/201`） | 仅反向 `OppoContentProvider`（`amap_adiu`）校验调用方 SHA-256 | 非流体云通道，无需接管 | 不适用 |

**对 OHealthBridge（`MiUMS`）的直接利好**：
1. **高德声明了 `android.permission.QUERY_ALL_PACKAGES`**（Manifest L490）且 `<queries>` 已声明 `authorities="IntelligentIntent"`（L156），因此在 Android 11–16（`targetSdk=36`）上，只要 `dev.ohealth.bridge` 在非 ColorOS 设备上注册独立的 `IntelligentIntent` 与 `com.nearme.instant.platform.sharedDataCentre` 两个 Provider，高德就能**直接看到并调用**，**不需要**在 `MiUMS` 中实现 `CardServiceServerProvider`、`UIDataProto` 解析或反向 `pull` 通道！
2. 相比解析通知栏文本，这两条通道输出的是**完整结构化 JSON**（包含转向图标编号、剩余距离/时间、红绿灯倒计时与方向、是否抵达、打车订单状态、甚至 Base64 WebP 图标等）。

---

## 2. 样本身份与静态覆盖度

| 字段 | 观测值（Observed Static） |
| :--- | :--- |
| Drive 文件 ID / 原名 | `<redacted-drive-id>` / `高德地图_17.06.0.2020.apk` |
| 包名 / 版本 | `com.autonavi.minimap` / `versionName=17.06.0.2020` / `versionCode=170600` |
| SDK 版本 | `minSdk=21`, `targetSdk=36`, `compileSdk=36` |
| 文件大小 / SHA-256 | `172.1 MiB` / `2ebeaac9c952e67ba034398044c589208ad0506e752b418f3e0c3c9d6d827a12` |
| 签名证书 | DN：`CN=minimap, OU=mobile department, O=autonavi, L=beijing, ST=beijing, C=cn`<br>SHA-1：`edd04a696a0dcd4129820a1c03ab16943ec6c53f`（**与 `apk2` `SceneAppXmlParse.java:97` 预置白名单完全一致**）<br>SHA-256：`b36c0b80cb2417e7fe4c3df01a2d163a7d8443604dd276a2bc1ab0d325102e3e` |
| DEX 与反编译覆盖 | `classes.dex`–`classes8.dex`（8 个 DEX），JADX 1.5.7 反编译 45,834 个 `.java` 文件；`StorageImpl.setSharedData` 反编译失败处已用 `dexdump -d` 完整还原字节码 |
| JNI/Native 检查 | `com/amap/bundle/wearable/` 与 `org/hapjs/storage/` 下 **0** 个 `native` 方法 |
| 未覆盖边界（Unknown） | `assets/ajx.bundle/bundles.oajx`（71.2 MiB 专有打包 AJX JS 业务脚本）未解包；云控下发值（`DriveLiveView`、`external_traffic_light`、`foot_ride_config`、`oppo_taxi_process`、`watch`）需真机运行期确认 |

### 2.1 高德内嵌 OPPO 相关 SDK 清单（Observed Static）

在全部 8 个 DEX 中按包名统计：
- **`com/oplus/pantanal/*`：0 个类**（高德未集成 Pantanal Seedling SDK，Manifest 中也无 `SEEDLING_CARD` Provider）
- `com/oplus/cardwidget`（126 类）、`com/oplus/channel`（45 类）、`com/oplus/assistantscreen`（26 类）、`com/oplus/smartenginehelper`（51 类）：仅用于负一屏卡片 `HiBoardCardProvider`（`android.appcard.action.APPCARD_UPDATE`，搭配 `com.oplus.ocs.card.AUTH_CODE` 与 `cardwidget.support.client.version.code=10200`）
- `com/oplus/flashbacksdk`（74 类）：仅用于旧式闪回键/AOD `OPPOAodConnectDevice`
- `org/hapjs/storage`（12 类）：OPPO 快应用共享存储 SDK，用于推送步行/骑行与打车实时状态至 `com.nearme.instant.platform.sharedDataCentre`
- `com/heytap/mcssdk`（42 类）、`com/heytap/msp`（19 类）、`com/heytap/health`（9 类）、`com/oplus/ocs`（16 类，含卫星通信 `satellite.AUTH_CODE`）

---

## 3. 高德 OPPO 流体云完整通道与分发架构

```mermaid
flowchart TD
    AJX["高德 AJX JS 业务层 / TrafficLightState<br/>(assets/ajx.bundle/bundles.oajx)"] -->|"NativesModuleWearable / WearableService"| Mgr["AMapDeviceManager / AMapDeviceSessionManager<br/>BizDeviceConfigManager + DeviceFactory"]

    Mgr -->|"bizType=111 (驾车)<br/>third_sdk_oppo_drive_live_view"| D1["OppoDriveLiveViewDevice<br/>536878696"]
    Mgr -->|"bizType=112 (巡航红绿灯)<br/>third_sdk_oppo_traffic_light"| D2["TrafficLightConnectDevice<br/>536878516"]
    Mgr -->|"bizType=10200 (通用模板)<br/>thid_sdk_template_oppo_intelligent"| D3["LiveCardOppoIntelligentTemplate<br/>动态 authority / intentName"]
    Mgr -->|"bizType=101/102 (步/骑行)<br/>third_sdk_oppo_foot_ride_storage_sdk"| D4["OPPOFootRideSharedStorageDevice<br/>536878018 / 536879317"]
    Mgr -->|"bizType=202 (打车)<br/>third_sdk_oppo_storage_sdk"| D5["OPPOSharedStorageDevice<br/>536877203"]
    Mgr -->|"bizType=101/102 (手表直连)<br/>amap_sdk_oppo_wearable"| D6["WearableSdkConnectDevice<br/>com.heytap.health"]

    D1 -->|"queryFeature / shareIntent / deleteIntent"| P1["content://IntelligentIntent<br/>(原 SceneService，可由 MiUMS 接管)"]
    D2 -->|"shareIntent / deleteIntent"| P1
    D3 -->|"queryFeature / shareIntent"| P1
    D4 -->|"setOrUpdateSharedData (__key=navigation)"| P2["content://com.nearme.instant.platform.sharedDataCentre<br/>(原快应用中心，可由 MiUMS 接管)"]
    D5 -->|"setOrUpdateSharedData (__key=rideHailingData)"| P2
    D6 -->|"bindService(com.autonavi.minimap.wearable.action.connect)"| P3["com.heytap.health (IConnectContract AIDL)"]
```

> **关于 `AMapImmerseNaviService` 的澄清**：在 `apk2` 的 `GaoDeNaviHelper.java:950-957` 与高德 `AMapImmerseNaviService.java` 中已证实，该 Service 仅用于 ColorOS 手机流体云大卡通过 `SurfaceControlViewHost` 嵌入实时矢量地图画面及切换全览模式（`what=11..14, 10000003, 10000004`），**不承担导航文字/状态数据的上报**，手表侧 `MiUMS` 无需对接该 Service。

---

## 4. 两大可接管通道的精确 IPC 契约（Observed Static）

### 4.1 通道 2：`content://IntelligentIntent`

高德的 `OppoDriveLiveViewDevice.java`、`TrafficLightConnectDevice.java` 和 `LiveCardOppoIntelligentTemplate.java` 均通过 `acquireUnstableContentProviderClient("IntelligentIntent")`（或动态 `authority`）调用以下 3 个方法：

1. **能力查询 `call("queryFeature", "querySupportIntent", extras)`**
   - 入参：`extras.getString("intentName")`（如 `"Navigation.NotifyDrivingNavigationStatus"`、`"Navigation.NotifyPublicTransportStatus"`、`"Navigation.NotifyGaoDeTaxiStatus"`）。
   - **必须返回的格式**（对照 `apk2` `QueryFeatureUtil.java:128-137` 与高德 `OppoDriveLiveViewDevice.java:128-136`）：
     ```json
     // Bundle.putString("result", <below JSON string>)
     {
       "code": 0,
       "message": "call method success",
       "data": "{\"querySupportIntent\":true}"
     }
     ```
     > 注意 `data` 是一个 **JSON 字符串**（不是嵌套对象），高德解析逻辑为 `new JSONObject(jSONObject.optString("data")).optBoolean("querySupportIntent")`！

2. **状态推送 `call("shareIntent", null, extras)`**
   - 入参：`extras.getString("intentData")`（JSON 字符串）。
   - 返回：`Bundle.putString("result", "{\"code\":0}")`。
   - **已验证的具体 `intentData` 字段**：
     - **驾车导航**（`DriveLiveViewMsgFormatterForOppo.java:47-97`）：`intentName="Navigation.NotifyDrivingNavigationStatus"`, `serviceId={"default":"536878696"}`, `intentEntity` 含 `distance`, `distanceUnit`, `operation`, `subTitle`, `displayType`, `navigationIcon` (Base64), `directionIcons` (Base64 WebP 数组), `trafficLightStatus`/`Direction`/`RemainSeconds`, `deeplink`。
     - **巡航红绿灯**（`TrafficLightMsgFormatter.java:126-184`）：`intentName="Navigation.NotifyCruiseTrafficLightStatus"`, `serviceId={"default":"536878516"}`, `intentEntity` 含 `countDownTimestamp[]`, `trafficLightStatus[]`, `trafficLightDirection[]`, `deeplink`。
     - **公共交通 / 高德打车**（由 `LiveCardOppoIntelligentTemplate` 动态透传，结构在 `apk2` 的 `GaoDePtIntentEntity.java` 与 `GaoDeTaxiIntentEntity.java` 中已静态确认）：含 `originStation`, `destStation`, `totalDistance`, `totalDuration`, `naviInfo`, `guideInfo`, `exitName`, `arrived`（公交地铁）；以及 `orderStatus`, `title`, `content`, `shortTitle`, `shortContent`, `des`, `progress`, `carType`, `carColor`（打车）。

3. **状态撤销 `call("deleteIntent", null, extras)`**
   - 入参：`extras.getString("intentName")` + `extras.getStringArrayList("entityIds")`（注意 `TrafficLightConnectDevice.java:129` 在 `Build.BRAND=="vivo"` 时传 `"identifiers"`，其余传 `"entityIds"`）。
   - 返回：`Bundle.putString("result", "{\"code\":0}")`。

---

### 4.2 通道 4：`content://com.nearme.instant.platform.sharedDataCentre`

通过 `dexdump -d` 完整还原 `StorageImpl.setSharedData`（`classes8.dex` offset `0x434750`）字节码，确认其**零签名校验、零品牌校验**，协议极其简洁：

- **调用方法**：`acquireUnstableContentProviderClient(Uri.parse("content://com.nearme.instant.platform.sharedDataCentre")).call("setOrUpdateSharedData", null, bundle)`
- **入参 `Bundle`**：
  - `__target` (`String`)：
    - `"com.autonavi.minimap.quick.navigation"` → 步行/骑行导航（`OPPOFootRideSharedStorageDevice.java:357`）
    - `"com.nearme.quickapp.taxi"` → 高德打车（`OPPOSharedStorageDevice.java:132`）
  - `__key` (`String`)：`"navigation"` 或 `"rideHailingData"`
  - `__data` (`String`)：JSON 字符串（经 `UtilsKt.a` 截断至 ≤2048 字符）
  - `__expired` (`long`)：最小 `43200000L`（12 小时，十六进制 `0x02932e00`）
- **返回值 `Bundle`**：`Bundle.putInt("result", 200)`（`200` 表示成功）。
- **步行/骑行 `__data` JSON 示例结构**（`OPPOFootRideSharedStorageDevice.java:234-301`）：
  ```json
  {
    "serviceProvider": "com.autonavi.minimap",
    "serviceId": "536878018",
    "serviceInstanceId": "1",
    "serviceType": "navigation",
    "eventType": 1,
    "eventBody": {
      "status": 2,
      "icon": "fnt_action1.png",
      "first_desc": "前方100米左转",
      "second_desc": "进入XX路",
      "route_type": 0,
      "remain_length": 100,
      "route_total_dist": 1200,
      "route_remain_dist": 850,
      "route_remain_time": 620,
      "isOverview": 0,
      "isArrived": false
    }
  }
  ```
  其中 `eventType`: `0`=START, `1`=ING, `2`=END；`route_type`: `0`=步行, `1`=骑行；当 `trigger_source == 1` 时 `serviceId` 切为 `"536879317"`。

---

## 5. 客户端门控清单与实机风险评估

在**非 ColorOS 手机（如小米/类原生）**上让高德自动把数据发给我们的 `MiUMS`，每一条通道面临的真实门控如下：

| 业务场景 | 目标 Provider | Java 层品牌检查 | Java 层云控检查 | AJX JS 层风险（Unknown） |
| :--- | :--- | :--- | :--- | :--- |
| **步行 / 骑行导航** (`101`/`102`) | `sharedDataCentre` | **无**（`OPPOFootRideSharedStorageDevice` 零检查） | `foot_ride_config.oppo_foot_ride == "1"`（**默认值 `"1"`**） | **低风险**（`FootBizDeviceConfigFactory` / `RideBizDeviceConfigFactory` 每次 `bizBegin(101/102)` 都无条件加入该设备，只需确认非 OPPO 机型下高德云端未将该开关置 `0`） |
| **高德打车** (`202`) | `sharedDataCentre` | **无** | `oppo_taxi_process.switch == 1`（**默认 `0`**） | 依赖高德云控是否为当前机型下发 `oppo_taxi_process.switch=1` |
| **驾车导航** (`111`) | `IntelligentIntent` | `NativesModuleWearable.areActivitiesEnabled()` 检查 `Build.BRAND` ∈ `{oppo, oneplus, realme}` | `DriveLiveView.drive_liveview_switch == 1`（**默认 `0`**） | 若 AJX 先调 `areActivitiesEnabled()`，非 OPPO 机型会被短路（需实测或按需 Hook） |
| **巡航红绿灯** (`112`) | `IntelligentIntent` | `TrafficLightConnectDevice.isSupport()` 检查 `Build.BRAND` ∈ `{oppo, oneplus, realme, vivo}` | `external_traffic_light.oppo_switch != 0`（**默认 `0`**） | 受品牌 + 云控双重限制 |
| **公共交通 / 新版打车** (`10200`) | `IntelligentIntent` | Java 层 **无**（仅 `SDK_INT >= 26`） | Java 层 **无** | **未知**：AJX 决定何时调用 `bizBeginWithData(10200, {authority, intentName})`（可能读设备品牌或云控） |

> **关键亮点**：**步行/骑行导航（`sharedDataCentre`）** 是唯一一条在 Java 层**既无品牌检查、又无签名检查、且云控默认开启（`"1"`）** 的通道！这意味着在非 ColorOS 手机上，**甚至可能完全不需要 Hook 高德进程**，只要 `OHealthBridge` 暴露 `com.nearme.instant.platform.sharedDataCentre` Provider，开启步行/骑行导航就能立刻验证是否收到高德的原生 JSON 推送！

---

## 6. 对 OHealthBridge（`MiUMS`）的落地建议

结合现有 `18wake/OHealthBridge:src/dev/ohealth/bridge/miums/VirtualUmsProvider.java` 与 `18wake/OHealthBridge:src/dev/ohealth/bridge/miums/NavigationBusiness.java`（已支持 `536879184` 标准导航卡与 `transit` 交通卡），建议按以下最小闭环推进：

1. **新增两个严格隔离的外部接收 Provider（切勿复用 `VirtualUmsProvider.permitted()`）**：
   - `ExternalIntelligentIntentProvider`：`android:authorities="IntelligentIntent"`，`exported="true"`，无 Manifest 权限；仅处理 `queryFeature` / `shareIntent` / `deleteIntent` / `deleteEntity`，按 `callingPackage` 白名单（先放行 `com.autonavi.minimap`）校验并记录日志/转发给内部状态机。
   - `ExternalSharedDataProvider`：`android:authorities="com.nearme.instant.platform.sharedDataCentre"`，`exported="true"`，无 Manifest 权限；仅处理 `setOrUpdateSharedData`，校验 `__target` / `__key` 后返回 `Bundle{ "result": 200 }`。
   - 两个外部 Provider **绝对禁止**暴露 `miumsSetState` / `miumsSetUpk` 等内部管理方法；仅通过进程内安全桥接把清洗后的结构化状态写入 `VirtualUmsProvider` 对应的 `ServiceState`（例如映射到现有 `NavigationBusiness` `536879184` 的 `ui_data` 格式，或新注册对应业务）。
2. **先做零 Hook 实机验证（非 ColorOS 设备）**：
   - 在非 ColorOS 设备启用这两个 Provider，先开一次高德**步行/骑行导航**与**驾车/公交导航**，抓日志观察：
     1. 高德是否无需任何 Hook 就自动命中 `sharedDataCentre`（预期极高概率直接命中）；
     2. 高德在非 OPPO 品牌下是否会主动调用 `IntelligentIntent`（用于验证 `bundles.oajx` 中的 AJX 门控与云控下发情况）。
3. **按实测结果决定是否需要轻量 LSPosed 适配**：
   - 若实测仅被 `areActivitiesEnabled()` / `TrafficLightConnectDevice.isSupport()` 的 `Build.BRAND` 或云控挡住，可按 `AGENTS.md` 的 **DexKit 强制适配规则**（禁止硬编码混淆名，带失败降级），只在高德进程内精准适配对应判断点，而不是伪装整个系统属性。

---

## 7. 证据账本（Evidence Ledger）

| 编号 | 类别 | 事实描述 | 源码 / 字节码定位 |
| :--- | :--- | :--- | :--- |
| A1 | Observed Static | 高德 `17.06.0.2020` 声明 `QUERY_ALL_PACKAGES`、`<queries><provider authorities="IntelligentIntent"/>`、`<meta-data name="IntelligentIntentConfig" value="assets/intelligent_intent_config.json"/>`，无 `SEEDLING_CARD` Provider | `amap_manifest.txt` L156, L490, L917 |
| A2 | Observed Static | 高德 8 个 DEX 中无 `com.oplus.pantanal.*`；`com.oplus.cardwidget` 仅用于 `HiBoardCardProvider`（负一屏） | `amap_dex_hits.json`, `HiBoardCardProvider.java` |
| A3 | Observed Static | `DeviceFactory` 注册 7 个 OPPO 相关设备类型，统一由 `BizDeviceConfigManager` 按 `bizType`（101/102/103/111/112/201/202/10200）调度 | `DeviceFactory.java:43-131`, `BizDeviceConfigManager.java:32-45` |
| A4 | Observed Static | `OppoDriveLiveViewDevice`、`TrafficLightConnectDevice`、`LiveCardOppoIntelligentTemplate` 调用 `IntelligentIntent`（`queryFeature` / `shareIntent` / `deleteIntent`），Java 层均无服务端签名校验 | `OppoDriveLiveViewDevice.java`, `TrafficLightConnectDevice.java`, `LiveCardOppoIntelligentTemplate.java` |
| A5 | Observed Static | `StorageImpl.setSharedData` 直接向 `content://com.nearme.instant.platform.sharedDataCentre` 调用 `setOrUpdateSharedData`（`__target`, `__key`, `__data`, `__expired`），期望 `result=200`，零签名/品牌校验 | `dexdump -d classes8.dex` `StorageImpl.setSharedData` (`0x434750`–`0x434876`) |
| A6 | Observed Static | `OPPOFootRideSharedStorageDevice`（`536878018`/`536879317`）在 `isSupport()` 中无品牌检查且云控 `foot_ride_config.oppo_foot_ride` 默认 `"1"`；`OPPOSharedStorageDevice`（`536877203`）检查 `oppo_taxi_process.switch == 1` | `OPPOFootRideSharedStorageDevice.java:256,342-363`, `OPPOSharedStorageDevice.java:118-148` |
| A7 | Observed Static | `NativesModuleWearable.areActivitiesEnabled()` 与 `TrafficLightConnectDevice.isSupport()` 检查 `Build.BRAND`（`oppo`/`oneplus`/`realme`），`TrafficLightNewService` 检查云控 `external_traffic_light.oppo_switch` | `NativesModuleWearable.java:149-158`, `TrafficLightNewService.java:80-88` |
| A8 | Observed Static | `AMapImmerseNaviService` 仅负责手机侧 `SurfaceControlViewHost` 嵌入式地图渲染与全览控制 | `AMapImmerseNaviService.java`, `apk2` `GaoDeNaviHelper.java:950-957` |
| A9 | Observed Static | `WearableSdkConnectDevice`（`amap_sdk_oppo_wearable`）直连 `com.heytap.health` 的 `com.autonavi.minimap.wearable.action.connect` AIDL 服务 | `ServiceUnbindState.java:31-59` |
| A10 | Unknown | `assets/ajx.bundle/bundles.oajx` 中的 JS 业务代码在调用 `bizBegin(101/102/111/202/10200)` 前是否额外检查 `Build.BRAND` 或云端配置，以及高德服务器给非 OPPO 设备下发的云控开关值 | 需非 ColorOS 实机验证 |
