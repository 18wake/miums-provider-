# 腾讯地图（国内官方版 `11.9.0`）OPPO 流体云逆向分析报告

> 分析对象：`com.tencent.map` `11.9.0`（`versionCode=6041`），国内官方渠道包（非 Google Play 版）  
> 结论分级约定：本文严格区分 **[Observed] 已确认静态证据**、**[Inferred] 合理推断** 与 **[Unknown] 待实机验证**。本次为只读静态逆向，未修改 `OHealthBridge` 与 `MiUmsVerifier` 任何源码。

---

## 1. 安装包来源与完整性校验

**[Observed]**

| 项目 | 值 |
| --- | --- |
| 渠道查询接口 | `https://channel.map.qq.com/api/v1/find_by_cids?cids=11166`（源自官方下载页 `https://mapdownload.map.qq.com/`） |
| 下载地址 | `https://qqmap-1251316161.file.myqcloud.com/mapCosApiUpload/apk/11.9.0.6041/5717/tencentmap_11.9.0.6041_android_64_11166.apk` |
| 本地缓存路径 | `tencentmap.apk` |
| 文件大小 | `193,643,488` bytes（`185M`，与官方 API 返回一致） |
| 文件 MD5 | `6f9845f727589aefcf5ed386ed9ab38f`（与官方 API 返回一致） |
| 文件 SHA-256 | `9e2458f225425b72e0ce85b4eec4d738cb056a6a4b37bfc6f0aa909663f442d7` |
| 包名 / 版本 | `com.tencent.map` / `versionName='11.9.0'` / `versionCode='6041'`（`minSdk=21`、`targetSdk=30`） |
| 渠道标记 | `assets/channel.ini`：`CHANNEL=23456` |
| 签名者 DN | `CN=tr` |
| 签名 SHA-256 | `852c4f6d5996886b93de51a8da8978774845ad08b1121ca2f161b8d8c2cf25e5` |
| 签名 SHA-1 | `ab4605ed18c7ba12bfd03743ce7ce897d73d142a` |
| 签名 MD5 | `9869a436a0eb352dc59c5f66b2ce7d46` |
| OPPO 白名单校验 | 与 OPPO `apk2` `SceneAppXmlParse.java` 中 `TENGXUN_MAP_PACKAGE` 的允许指纹 `AB:46:05:ED:18:C7:BA:12:BF:D0:37:43:CE:7C:E8:97:D7:3D:14:2A` **完全一致** |
| 国内版 Manifest 特征 | 声明 `com.coloros.intelligent.permission.SHARE_INTENT`、`intelligent.permission.SHARE_INTENT`、`QUERY_ALL_PACKAGES` 及国内推送 SDK（OPPO/小米/华为/vivo/荣耀/信鸽/Halley/MQTT），无 Play/GMS 变体 |
| DEX 情况 | 共 `26` 个未加壳 `classes.dex`–`classes26.dex`；全部流体云 / 超级岛核心类集中在 `classes17.dex` |

---

## 2. 核心结论速览

1. **[Observed] 100% 纯本地 CH2 IPC（`content://IntelligentIntent`）**：
   - `fkl`（`OppoStrategy`）仅通过 `getContentResolver().acquireUnstableContentProviderClient("IntelligentIntent")` 调用 `shareIntent` 和 `deleteEntity`。
   - **不调用** `queryFeature`（`fkl.java:27` 的 `e = "queryFeature"` 仅是未引用常量，已通过 `classes17` 全量检索确认）。
   - **不调用** `getSid`、**不使用** CH4 `sharedDataCentre`、**不校验** `com.coloros.sceneservice` 包名或签名、**不依赖**云端推送下发流体云卡片。
2. **[Observed] 仅支持驾车导航与巡航红绿灯两个场景**：
   - 全部 26 个 DEX 中，`IntelligentIntent`、`Navigation.NotifyDrivingNavigationStatus`、`Navigation.NotifyCruiseTrafficLightStatus`、`536879303`、`536879383`、`shareIntent`、`deleteEntity`、`queryFeature`、`miui.focus.*`、`notification_focus_protocol` 仅出现在 `classes17.dex`。
   - 跨 DEX 引用扫描（`classes4` / `classes6` / `classes16` / `classes18` / `classes21` / `classes22`）证实：**没有任何步行、骑行、公交地铁或打车业务调用 `fkc`/`fkd`/`fkl`/`fkm`**。
3. **[Observed] 小米设备上零 Hook 不会触发 OPPO 通道**：
   - `fkd`（`DynamicIslandStrategyFactory`）按 `Build.MANUFACTURER` 严格分支：在小米/Redmi（且 `notification_focus_protocol >= 3`）上会实例化 `fkm`（`XiaomiStrategy`）走原生小米超级岛焦点通知，**不会调用 `IntelligentIntent`**。
   - 若要让 `MiUmsVerifier` 接收腾讯地图的 CH2 数据，需通过 Xposed/DexKit Hook 切换策略为 `OppoStrategy`（且视 Apollo 下发情况可能需放行 `IslandApolloConfig`）。

---

## 3. 完整门控链与全 DEX 调用图

### 3.1 调度与门控流程

```mermaid
flowchart TD
    A["MapApplication.onCreate() (classes4)"] --> B["fkd.a().a(context) 初始化策略工厂"]
    C["驾车/巡航启动 (kke.a / NavViewDataManager / TrafficLight*Presenter)"] --> D["fkc.a(sessionId) 启动 DynamicIslandDataManager"]
    D --> E["门控 1: IslandApolloConfig (fkf)\nApollo dynamicIslandConfig\ndrivingBrandList / cruiseBrandList"]
    E -- "默认空数组 / 未命中 Build.MANUFACTURER" --> X1["跳过启动 (不创建策略)"]
    E -- "命中驾车或巡航白名单" --> F["门控 2: DynamicIslandStrategyFactory (fkd.b())\n按 Build.MANUFACTURER 分发"]
    F -- "oppo/oneplus/realme & SDK>=34" --> G1["OppoStrategy (fkl) -> CH2 IntelligentIntent"]
    F -- "xiaomi/redmi & focus_protocol>=3" --> G2["XiaomiStrategy (fkm) -> miui.focus.* 通知"]
    F -- "honor & SDK>=34 & MagicOS>=8" --> G3["HonorStrategy (fkk)"]
    F -- "其他" --> G4["StubStrategy (fkd$a 空实现)"]
    G1 --> H["门控 3: fkc.g() 前后台/PiP 抑制\n前台且非 PiP 且 Activity 存活 -> hide() 静默 deleteEntity(false)"]
    H -- "后台或 PiP 或无活跃 Activity" --> I["门控 4: fkc.j() 1000ms 节流"]
    I -- "驾车数据" --> J1["fkl.b(fkb) 就绪校验:\n非空 distanceStr 且非空 navigationIcon Base64"]
    J1 --> K1["CH2 shareIntent (536879303)"]
    I -- "巡航红绿灯" --> J2["门控 5 (OppoStrategy c/d 均为 true):\nCruiseSpeedGate (fka): >10km/h 持续 >=3s 拦截并删卡\nCruiseDistanceGate (fjy): >200m 拦截并删卡"]
    J2 -- "有灯" --> K2["CH2 shareIntent (536879383)"]
    J2 -- "无灯且已展示" --> K3["CH2 deleteEntity (reportClose=true)"]
```

### 3.2 关键门控源码明细（`[Observed]`）

| 序号 | 门控点 | 源码位置 | 精确行为 |
| --- | --- | --- | --- |
| 1 | Apollo 远程白名单 | `fkf.java` | 读取 `ApolloPlatform.e().a("8", fjd.a.b, "dynamicIslandConfig")` 中的 `drivingBrandList` 与 `cruiseBrandList`；**默认均为空数组 `new String[0]`**（无配置时 `c()` 与 `d()` 均返回 `false`，直接阻止 `fkc.a()` 启动）；命中规则为 `Build.MANUFACTURER.toLowerCase(Locale.ROOT).contains(entry.trim().toLowerCase(Locale.ROOT))` |
| 2 | 厂商策略工厂 | `fkd.java` | 依次判断：`oppo`/`oneplus`/`realme`（`SDK_INT >= 34`）→ `fkl`；`xiaomi`/`redmi`（`Settings.System.getInt("notification_focus_protocol", 0) >= 3`）→ `fkm`；`honor`（`SDK_INT >= 34` 且 MagicOS `>= 8`）→ `fkk`；其余 → 空实现 `StubStrategy`（`fkd$a`） |
| 3 | 前后台与 PiP 抑制 | `fkc.java` | 当非 PiP、`currentActivity` 非空未销毁、非 `isInPictureInPictureMode()` 且 `!TMContext.isAppBackground()` 时返回 `true`（前台抑制），触发 `fke.b()`（OPPO 为静默 `deleteEntity(false)`）。**实测时必须将腾讯地图退到后台或切入画中画（PiP）** |
| 4 | 推送节流 | `fkc.java` / `j()` | 基于 `SystemClock.elapsedRealtime()`，最小推送间隔 `1000 ms`（切前后台或 PiP 变化时会清零 `this.j`） |
| 5 | 巡航车速门控 | `fka.java` | 仅当策略 `c()` 返回 `true` 时生效（`OppoStrategy` 返回 `true`、`XiaomiStrategy` 继承默认，需另核对接口默认实现）；车速 `> 10.0f` km/h 持续 `>= 3000 ms` 进入 `UNSATISFIED` 状态，阻止巡航红绿灯并回调删卡 |
| 6 | 巡航距离门控 | `fjy.java` | 仅当策略 `d()` 返回 `true` 时生效（`OppoStrategy` 返回 `true`）；仅放行 `distanceToLightM < 0` 或 `<= 200.0f` m，超出 `200 m` 拦截并删卡 |
| 7 | 驾车首帧就绪校验 | `fkl.java` | `fkb.f`（`distanceStr`）非空且对应转向图标（或 `spEnhance` 图标）Base64 非空时才发送首帧 |
| 8 | 设置页开关 `"car_menu_item_island_mode_smart"` | `fkm.java` & `classes22` `CarNavSettingSupportView` | **仅影响 `XiaomiStrategy` 的 `enableFloat` 智能弹岛**（默认 `true`，在距路口 `0 < dist < 200 m` 时允许浮窗展开）；`OppoStrategy` 不读取该设置项 |

### 3.3 全 DEX 跨文件调用点（`task-1032` `dexdump` 实扫 `[Observed]`）

除 `classes17.dex` 与 `classes6.dex` 外，其余全部涉及 `fkc`/`fkd`/`fkl`/`fkm` 引用的 5 个 DEX 已逐一确认（日志见 `task-1032.log`）：

| DEX | 类与方法 | 调用 | 结论 |
| --- | --- | --- | --- |
| `classes4.dex` | `com.tencent.map.launch.MapApplication.onCreate()` | `fkd.a().a(context)` | 应用启动时初始化策略工厂 |
| `classes4.dex` | `com.tencent.map.launch.SilentCruiseEntryActivity.a()` | `fkc.a().c()` | 静默巡航入口停止/重置上一段会话 |
| `classes16.dex` | `-$$Lambda$fkl$AxPudKgpSzZVnT-Qj5GjXWTzF4U`、`-$$Lambda$fkm$twhyHIxN1S2YbDYWVqkWtMs3yWg` | 转发至 `fkl`/`fkm` 的红绿灯优先级比较 lambda | 仅为 D8 合成 `Comparator` 类，无独立业务通道 |
| `classes18.dex` | `com.tencent.map.navisdk.a.kke.a(...)` / `b()` | `fkc.a().b()` / `fkc.a().c()` | `navisdk` 驾车/巡航会话启停 `[Inferred: 基于包名及成对调用 b()/c() 推断]` |
| `classes21.dex` | `com.tencent.map.ama.launch.ui.MapApi.e()` | `fkc.a().c()` | 页面/导航退出路径调用停止 |
| `classes22.dex` | `NavViewDataManager`：`updateCarAction`、`updateDirectionIcon`、`updateLaneInfo`、`updateLaneVisible`、`updateLeftTurnDistance`、`updatePip`、`updateRoadName` | 全部写入 `fkc.a()` | 驾车导航数据实时流入 |
| `classes22.dex` | `NavCarDataInterceptor.a(NavCarViewDataType, NavData)` | `fkc.a().a(int, String)` | 驾车 `spEnhance` 增强提示注入 |
| `classes22.dex` | `TrafficLightCruisePresenter`：`notifySDTrafficLightCountDown` → `updateDynamicIslandCruiseTrafficLight`、`destroy()` | `fkc.a().a(fkj[], float)` | 巡航红绿灯唯一入口及销毁清空 |
| `classes22.dex` | `TrafficLightPresenter`：`notifySDTrafficLightCountDown` → `updateDynamicIslandDrivingTrafficLight` | `fkc.a().a(fkj[])` | 驾车导航态路口红绿灯入口 |
| `classes22.dex` | `CarNavSettingSupportView`：`b(boolean)`、`e()`、`f(boolean)` | 引用 `"car_menu_item_island_mode_smart"`、`"island_mode_smart"`、`"island_mode_simple"` | 灵动岛智能/简约模式 UI 开关 |

> **排除确认**：未在任何 DEX 中发现腾讯地图为步行、骑行、公交或打车接入 OPPO `IntelligentIntent` / `sharedDataCentre` / UMS 的代码。

---

## 4. CH2 协议、Payload Schema 与 OPPO `apk2` 交叉验证

### 4.1 IPC 调用契约（`[Observed]`）

- Authority：`IntelligentIntent`（`acquireUnstableContentProviderClient("IntelligentIntent")`）
- `shareIntent`（`fkl.java:362-401`）：
  - 入参 `extras`：`bundle.putString("intentData", json.toString())`（`arg = null`）
  - 返回解析：读取 `bundle.getString("result")` → JSON `optInt("code", -1)`；`code == 0` 或 `bundle == null` 或 `result == null` 均视为成功（`0`）。失败时调用 `f()` 清空图标缓存以强制下帧重传。
- `deleteEntity`（`fkl.java:455-537`）：
  - 入参 `extras`：`intentName`（`this.F == 2` 时为巡航 intent，否则为驾车 intent）、`entityIds`（单元素 `ArrayList<String>` `[this.w]`）。
  - **JADX 反编译缺陷修正（已用 `dexdump` 核验）**：`fkl.java:486-514` 中 JADX 将返回值分支反编译倒置了（显示 `if (iOptInt == 0) return false;`）。实际 `classes17.dex` 字节码在偏移 `25c2ca` 为：
    ```text
    25c2ca: 3901 0e00  |00b1: if-nez v1, 00bf
    25c2ce: 3809 0500  |00b3: if-eqz v9, 00b8
    25c2d2: 7100 b55c  |00b5: invoke-static {}, Lcom/tencent/map/navisdk/a/fkh;.I:()V
    25c2d8: 1219       |00b8: const/4 v9, #int 1
    ...
    25c2e4: 0f09       |00be: return v9   // code == 0 或 null 时返回 true
    25c2e6: ...        |00bf: ...
    25c2f0: 0f02       |00c4: return v2   // 否则返回 false
    ```
  - `stop()` 调用 `a(true)`（上报关闭埋点）；`hide()`（App 回前台）调用 `a(false)`（静默删卡）。

### 4.2 驾车导航 Payload（`Navigation.NotifyDrivingNavigationStatus`）

源自 `fkl.c(fkb)`：

- **`serviceId` 嵌套差异（重要）**：`{"map":{"default":"536879303"}}`（比高德和巡航多一层 `"map"` 包装；与 OPPO `apk2` `TencentDrivingHelper.java` 与 `TencentDrivingProviderDelegate.java` 的 `"536879303"` 一致）。
- **会话 ID 策略（优于高德）**：`identifier` 与 `entityId` 在 `start()` 时同时设为 `String.valueOf(System.currentTimeMillis())`，**整次会话固定不变**（高德驾车为每帧递增新时间戳）。
- **`intentAction`**：`actionType="fact"`，`actionTime={"startTime": now, "endTime": -1}`，首帧 `actionStatus=0`，后续帧 `actionStatus=1`。
- **`intentEntity` 字段**：
  - `entityName="NAVIGATION"`、`entityId`、`isPublic=false`、`brandName="腾讯地图"`、`displayType=1`
  - `navigationIcon`：PNG Base64（按 icon ID 缓存；若 `fkb.q > 0` 则优先用 `spEnhance` 增强图标）
  - `isNavigationIconChanged`：与上一成功帧 Base64 对比
  - `directionIcons`：JSONArray，元素为车道箭头 PNG Base64；**仅在 `fkb.k == true`（可见）且 `arrow.length()` 位于 `2..6` 时填充**（`fkl.java:577-608`）
  - `isDirectionIconsChanged`：仅对比数量 `length != this.C`
  - `distance` / `distanceUnit`：常规态分别传 `fkb.f`/`fkb.g`；`spEnhance` 激活时 `distance` 优先用 `fkb.r` 且 `distanceUnit=""`
  - `mainTitle=""`、`subTitle=fkb.d`（道路名）
  - `operation`：白名单过滤，仅保留 `"进入"` / `"去往"` / `"到达"`，否则传 `""`（`spEnhance` 激活时固定 `""`）
  - 可选单灯字段（取 `fkb.a[0]`）：`trafficLightStatus`、`trafficLightDirection`、`trafficLightRemainSeconds`（`1..99` 传原值，否则 `-1`）
  - `deeplink="qqmap://map/bringtofront"`
  - 注意：**不携带 `brandLogo`**（相比高德大幅减少每帧 Base64 体积）。

### 4.3 巡航红绿灯 Payload（`Navigation.NotifyCruiseTrafficLightStatus`）

源自 [`fkl.a(fjz, fkj[])`](file://<local-path>) 及 [`b(JSONObject, fkj[])`](file://<local-path>)：

- **`serviceId` 扁平结构**：`{"default":"536879383"}`（无 `"map"` 外层；与 OPPO `apk2` `trafficlight/a.java` 和 `TrafficLightReminderProviderDelegate.java` 一致）。
- **`intentAction`**：每帧固定 `actionStatus=0`；`identifier` 与 `entityId` 会话内固定。
- **筛选排序规则**（`fkl.java:683-727`）：仅保留 `k != -1 && l > 0` 的灯；按方向优先级降序排列（左转 `1→3` > 直行 `0→2` > 右转 `2→1`；掉头 `3/4→4` 最高）；按方向去重后**最多取 2 个灯**。
- **`intentEntity` 数组字段**：
  - `entityName="NotifyCruiseTrafficLightStatus"`、`entityId`、`isPublic=false`、`brandName="腾讯地图"`、`deeplink="qqmap://map/bringtofront"`
  - `trafficLightStatus`（数组）：腾讯 `fkj.k` 映射为 OPPO 枚举（`0→1` 红、`1→2` 绿、`2→3` 黄）——**与 OPPO `apk2` `com/oplus/sdp/da/a.java` `SHADOW_COLOR_MAP` 完全吻合**：`1 → "#FF0000"`（红）、`2 → "#04FF0D"`（绿）、`3 → "#FFFF04"`（黄）。
  - `trafficLightDirection`（数组）：`0(直行)→3`、`1(左转)→2`、`2(右转)/3/4(掉头)→1`。
  - `countDownTimestamp`（数组）：绝对毫秒时间戳 `remainSec * 1000 + System.currentTimeMillis()`（无倒计时时为 `-1`）。
- **清卡逻辑**：筛选后无有效灯且 `this.G == true` 时立即调用 `deleteEntity(true)`。

---

## 5. `XiaomiStrategy` 与 `OppoStrategy` 对比评估

`[Observed]` 源码对比（`fkm.java` vs `fkl.java`）：

| 维度 | `OppoStrategy` (`fkl`) | `XiaomiStrategy` (`fkm`) |
| --- | --- | --- |
| 触发条件（默认无 Hook） | `oppo`/`oneplus`/`realme` 且 `SDK>=34` | `xiaomi`/`redmi` 且 `notification_focus_protocol >= 3` |
| 传输通道 | CH2 `content://IntelligentIntent` (`shareIntent` / `deleteEntity`) | 原生通知（channel `tencent_map_xiaomi_island`，id `499714`）+ `miui.focus.param` (`param_v2`) / `miui.focus.pics` (`Icon`) |
| 权限/门控特点 | 无需 `canShowFocus`；依赖 `Apollo` + 前后台/PiP + 巡航车速/距离门控 | `canShowFocus`（`content://miui.statusbar.notification.public`）**仅记录日志，不阻断 `notify()`**；受 `car_menu_item_island_mode_smart` 控制 `enableFloat` 展开 |
| 车道指引箭头 | **有**：`directionIcons`（2–6 个车道 PNG Base64） | **无** |
| 导航文本结构 | **高度结构化**：分离 `distance` / `distanceUnit` / `operation` / `subTitle` | 预拼装进 `iconTextInfo.title`（如 `"500米 进入"`）与 `content` |
| 红绿灯数据 | 数值枚举 `trafficLightStatus` + `trafficLightDirection` + `countDownTimestamp`（毫秒时间戳，最多 2 灯） | 已渲染为小米 drawable `Icon` 资源键（`pic_traffic_light` / `_2` / `_capsule`）与文本倒计时字符串 |
| `brandLogo` 体积 | 不含（载荷极小，利于蓝牙/穿戴同步） | 作为 `Icon` 资源放入 `miui.focus.pics` |
| 跨端转发价值 | **极高**（适合 `OHealthBridge` 转发手表或任意自定义 UI） | 适合直接复用系统焦点通知显示，不适合无损解析车道图标 |

> 附注：`HonorStrategy`（`fkk.java`）采用 `businessType` + 在线图标前缀（`https://4gimg.map.qq.com/map/`）和荣耀专属 SDK，不涉及 `IntelligentIntent`。

---

## 6. `MiUmsVerifier v0.1.1` 兼容性与 DexKit 适配蓝图

### 6.1 现有 `MiUmsVerifier v0.1.1` 兼容性检查（`[Observed]`）

1. **Provider 协议层已可直接接收**：
   - [IntelligentIntentProvider.java](../src/dev/miums/verifier/provider/IntelligentIntentProvider.java#L49-L57) 已实现 `shareIntent` 与 `deleteEntity`，并返回 `{"code":0,"message":"success"}`，完全符合 `fkl` 契约。
   - **小缺陷提示**：[`extractServiceId(JSONObject)`](../src/dev/miums/verifier/provider/IntelligentIntentProvider.java#L163-L185) 在处理腾讯驾车嵌套 `{"map":{"default":"536879303"}}` 时，第 177 行 `sidObj.optString("map", "")` 会返回 JSON 字符串 `"{\"default\":\"536879303\"}"`，不会报错或丢包，但在摘要/聚合键中不够整洁。后续可在 `optJSONObject(k)` 分支递归取 `"default"`。
2. **作用域与包名目前硬编码为高德**：
   - [scope.list](../META-INF/xposed/scope.list#L1) 仅含 `com.autonavi.minimap`。
   - [RegistryStore.java](../src/dev/miums/verifier/model/RegistryStore.java#L43)、[HookEntry.java](../src/dev/miums/verifier/xposed/HookEntry.java#L48-L52)、[ControlProvider.java](../src/dev/miums/verifier/provider/ControlProvider.java#L82-L100) 及 [MainActivity.java](../src/dev/miums/verifier/ui/MainActivity.java#L402) 均绑定 `AMAP_PKG`。接入腾讯地图需按多包架构扩展作用域与控制鉴权。

### 6.2 强制 DexKit 动态定位蓝图（禁止硬编码混淆名 `fkd`/`fkl`/`fkf`）

> 遵循仓库 `AGENTS.md` 第 3 条 DexKit 强制规范：所有宿主类/方法定位必须基于稳定字符串与签名特征，并具备完整失败降级机制。

| 目标 | 稳定 DexKit 检索特征（类 / 方法） | Hook 行为 | 匹配失败降级 |
| --- | --- | --- | --- |
| **目标 1**：`DynamicIslandStrategyFactory`（当前 `fkd`） | 类字符串包含 `"DynamicIslandStrategyFactory"`、`"[createStrategy] manufacturer="`、`"notification_focus_protocol"`；方法签名：无参、返回值为非 `void` 接口类型（即 `IDynamicIslandStrategy`）；同时读取类内持有 `Context` 的唯一实例字段 | 在 `createStrategy()` 返回前/替换中，**直接 `new OppoStrategy(context)` 返回**（无需伪造全局 `Build.MANUFACTURER`，避免破坏系统或腾讯地图其他逻辑） | 不安装 Hook，保留腾讯地图原生策略（小米走 `XiaomiStrategy`），上报心跳 `dexKit=PARTIAL/MISS` |
| **目标 2**：`OppoStrategy`（当前 `fkl`） | 类字符串包含 `"OppoStrategy"`、`"Navigation.NotifyDrivingNavigationStatus"`、`"Navigation.NotifyCruiseTrafficLightStatus"`、`"536879303"`、`"536879383"`；构造方法签名 `(Landroid/content/Context;)V` | 供目标 1 反射实例化 | 若目标 2 未命中，则目标 1 一并放弃 Hook，避免抛出类加载/实例化异常 |
| **目标 3（按需）**：`IslandApolloConfig`（当前 `fkf`） | 类字符串包含 `"IslandApolloConfig"`、`"dynamicIslandConfig"`、`"drivingBrandList"`、`"cruiseBrandList"`；两个无参返回 `boolean` 的方法分别在方法体内使用字符串 `"driving"` 与 `"cruise"` | **仅当实机验证 Apollo 未将当前机型品牌加入白名单时启用**：强制返回 `true` | 未命中时不拦截，仅在诊断心跳中标注 `apolloHook=MISS`；先观察无目标 3 时是否已有 `shareIntent` 回调 |

### 6.3 实机验证注意事项与待验证项（`[Unknown]`）

以下行为无法仅靠静态分析定论，需在实机上验证：
1. **Apollo 实际下发白名单**：国内版小米/Redmi 机型在当前时间点，`dynamicIslandConfig` 的 `drivingBrandList`/`cruiseBrandList` 是否已放行 `"xiaomi"`/`"redmi"`（若已放行则无需 Hook 目标 3）。
2. **`content://IntelligentIntent` 解析与权限**：腾讯地图 `targetSdk=30` 且声明了 `QUERY_ALL_PACKAGES` 与 `SHARE_INTENT` 权限，但需在实机 HyperOS + LSPosed 环境下验证其 `acquireUnstableContentProviderClient("IntelligentIntent")` 是否被系统策略拦截、以及 `MiUmsVerifier` 能否正常接管该 Authority。
3. **前后台与 PiP 测试条件**：因 `fkc.g()` 在前台且非 PiP 时会主动抑制推送并删卡，实测时必须将腾讯地图**切入后台或画中画**。
4. **巡航门控与真实频率**：验证 `CruiseSpeedGate`（`>10 km/h` 持续 `3s`）和 `CruiseDistanceGate`（`200 m`）触发删卡行为、`spEnhance` 激活时 `distanceUnit=""` 的实际文案表现，以及 `directionIcons`（2–6 车道）在复杂路口下的实际 PNG Base64 尺寸与渲染效果。
