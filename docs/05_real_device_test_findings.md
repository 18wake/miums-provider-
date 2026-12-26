# 实机验证结论汇总（已脱敏）

> 本文档汇总 `MiUmsVerifier` 在 Xiaomi HyperOS（Android 17 / SDK 37）上完成的全部实机测试结果。所有真实道路名、站点名、线路名、定位坐标、设备型号序列号及长 Base64 图片字段均已脱敏。

---

## 一、高德地图（`com.autonavi.minimap` `17.06.0.2020` / `170600`）

- **Hook 与 DexKit**：`LSP_ACTIVE (17 hooks)`，`DexKit CACHE_HIT 18/18`（无 `MISSED`）。
- **通道归属**：`CH2 (IntelligentIntent)` 与 `CH4 (sharedDataCentre)` 均由 `dev.miums.verifier` 接管。

### 1.1 各场景实测结果总览

| 场景 | `bizType` | 实际通道 | `serviceId` | 关键配置 | 结果与关键发现 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **驾车导航** | `111`（伴随 `113`、`112` 检查） | `CH2_INTENT` | `{"default":"536878696"}` | `observe=true`, `driveTraffic=true` | **成功推送**（返回 `{"code":0,"message":"success"}`）。`areActivitiesEnabled(111)` 原始值为 `false`、`external_traffic_light.switch`（int）原始值为 `0`，需依赖 `driveTraffic=true` 放行。`identifier`/`entityId` 每帧变（毫秒时间戳）；变更驱动推送，偶见毫秒级连发；每帧带 ~10 KB WebP `brandLogo` |
| **巡航红绿灯** | `112` | `CH2_INTENT`（预期） | `536878516`（静态） | `driveTraffic=true` | 驾车期间已触发 `TrafficLight.isSupport(112)` 旁路回调 `true`，但该窗口未产生红绿灯 `CH2_INTENT`；待纯巡航场景补测 |
| **骑行导航** | `102` | `CH4_SHARED` | `536878018` | `footRideTaxi=true` | **成功推送**（`result=200`，稳定 ~1 Hz，`route_type=1`，`serviceInstanceId="1"` 会话内固定） |
| **步行导航** | `101` | `CH4_SHARED` | `536878018` | `footRideTaxi=true` | **成功推送**（`result=200`，稳定 ~1 Hz，`route_type=0`，`serviceInstanceId="2"` 较骑行自增） |
| **公交导航（未开 `ajxBrand`）** | `103`（伴随 `113`） | **无 CH2 / CH4 回调** | 无 | `ajxBrand=false` | 仅 `HOOK_TRACE` 捕获 `bizBegin(103)` 与 ~1 Hz `sendMessage(103)`（含 `cardData` 与 `BusDetailExternalSchemeService` scheme），无任何 `*.isSupport` 调用 |
| **公交地铁（开启 `ajxBrand`）** | `10200` | **`CH2_INTENT`** | `{"default":"536879317"}` | **`ajxBrand=true`** | **成功打通**！证明 `10200` 通用模板在 JS 层门控 `os.brand == "OPPO"`。`identifier` 每帧新 UUID，但 **`intentEntity.entityId` 全程固定同一 UUID**；稳定 ~1 Hz；末帧发送 `status="9"`、`arrived=true` 并调 `bizEndWithSessionId`（`10200_<seq>_<ts>`），**不发送 `deleteIntent`** |
| **打车** | `202` | `CH4_SHARED`（预期） | `536877203`（静态） | — | 仅在驾车启动清理阶段观测到 `bizEnd(202)`，尚未发起真实打车实测 |

### 1.2 实测确认的新增关键字段与现象
- **驾车 `CH2_INTENT/Navigation.NotifyDrivingNavigationStatus`**：`intentEntity` 包含 `brandName`, `navigationIcon`（变更帧 WebP Base64，其余为空）, `isNavigationIconChanged`, `isDirectionIconsChanged`, `displayType`, `distance`, `distanceUnit`, `operation`, `mainTitle`, `subTitle`（`<road>`）, `deeplink`, `brandLogo`。
- **驾车锁屏辅助轨迹 `sendLockScreenMessage (111)`**：捕获 `dataType=2`（`laneNum`, `laneCnt`, `roadClass`）、`dataType=3`（`nextAction`, `nextTarget`, `miniViewType`, `distance`, `unit`, `isSignalDeviation`）、`dataType=4`（空数组）、`dataType=5`（`iconType` 资源路径）。
- **步骑行 `CH4_SHARED`**：`__target="com.autonavi.minimap.quick.navigation"`, `__key="navigation"`, `__expired=Long.MAX_VALUE`；`eventBody` 含 `status`, `icon`（实测 `fnt_action1.png` 左转 / `fnt_action2.png` 右转 / `fnt_action4.png` 向右前方直行）, `first_desc`, `second_desc`, `route_type`, `remain_length`, `route_total_dist`, `route_remain_dist`, `route_remain_time`, `trigger_source`, `gpsSignalStatus`。
- **公交地铁 `CH2_INTENT/Navigation.NotifyPublicTransportStatus`**：顶层含 `bizType=10200`（`sendMessageWithSessionId` 不含），`intentEntity` 含 `status("1"→"9")`, `originStation`, `destStation`, `totalDuration`, `totalDistance`, `totalWalkingDistance`, `totalRideDistance`, `guideInfo`, `deepLink`, `exitName`, `offRoute`, `arrived(false→true)`, `gpsSignalStatus`, `naviInfo[]`（`transportType`, `lineName`, `on_station`, `via_st_list`, `off_station`, `inport`, `outport`, `duration`）。
- **未解释伴随值**：观测到 `bizBegin(113)`（驾车与公交均伴随触发）和 `bizEnd(201)`（驾车启动清理），均无独立 CH2/CH4 回调。
- **场景表修正**：`536879317` 此前在静态文档中列为步骑行备选 ID，现已实测同时归属公交地铁（`10200 / CH2_INTENT`）。

---

## 二、腾讯地图（`com.tencent.map` `11.9.0` / `6041`）

- **测试版本**：`MiUmsVerifier v0.1.2`
- **Hook 与 DexKit**：`LSP_ACTIVE (10 hooks)`，`DexKit SCANNED 14/14` → `CACHE_HIT 14/14`（无 `MISSED`）。
- **开关配置**：`tmapObserve=true`, `tmapForceOppo=true`, `tmapUnlockApollo=true`。

### 2.1 各场景实测结果

| 场景 | 结果 | 关键观测 |
| :--- | :--- | :--- |
| **驾车导航** | **成功推送且完整闭环** | `ch2Share=7`, `ch2Del=2`, `ch2Probe=0`, `hook=21`；`ApolloConfig.load` 中驾驶/巡航原始白名单已含 `oppo`/`xiaomi`/`redmi`/`honor` 等品牌；`createStrategy` 强制返回 `OppoStrategy`；**仅在退后台（`background=true`）期间 ~1 Hz 推送**；回前台触发 `deleteEntity(reportClose=false)`，结束导航触发 `deleteEntity(reportClose=true)`，均返回 `{"code":0,"message":"success"}` |
| **公交导航** | 无回调、无 Hook 轨迹 | 0 事件（与全 26 DEX 静态扫描结论一致：公交未接入动态岛） |
| **骑行导航** | 无回调、无 Hook 轨迹 | 0 事件（与全 26 DEX 静态扫描结论一致：骑行未接入动态岛） |

### 2.2 实测确认的协议特征（`Navigation.NotifyDrivingNavigationStatus`）
- `serviceId`：**`{"map":{"default":"536879303"}}`**（比高德多一层 `map` 包装）
- `intentVersion`：`"1.0.0"`
- ID 策略：全程固定同一 `identifier` 与 `entityId`
- `intentEntity`：`entityName="NAVIGATION"`, `brandName="腾讯地图"`, `displayType=1`, `navigationIcon`（PNG Base64，每帧携带）, `isNavigationIconChanged`（首帧 `true` / 后续 `false`）, `directionIcons=[]`, `isDirectionIconsChanged=false`, `distance`（实测出现 `"请先行驶到出口"` 等直接引导文案）, `distanceUnit=""`, `mainTitle=""`, `subTitle`（`<road>`）, `operation`, `deeplink="qqmap://map/bringtofront"`；**无 `brandLogo`**

---

## 三、待补测清单
1. 高德驾车结束时的 `deleteIntent` 闭环、步骑行结束时的 `eventType=2` 闭环。
2. 高德在 `ajxBrand=true` 条件下补测打车（`202`）与纯巡航红绿灯（`112`）。
3. 腾讯地图纯巡航红绿灯（`536879383`）实测。
4. 安装 `walkonbothsides/OPush`（`com.coloros.mcs`）并配置 Zygisk 目标名单后，使用 `MiUmsVerifier v0.1.3` 实测淘宝/美团/滴滴等的 `CH5_OPUSH` 注册与云侧下行帧（验证 `NON_CH1`、`ENV_ANOMALY`、`field 22/23`、`FLUID_TARGET_MISSING` 等）。
