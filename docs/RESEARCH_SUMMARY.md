# OPPO 流体云 / Pantanal UMS 与 MiUMS 调研总览归纳

> 本文档将本阶段对 OPPO 系统服务端（`com.oplus.pantanal.ums` / `com.coloros.sceneservice`）、第三方业务应用（高德地图、腾讯地图、淘宝闪购等）、开源 `OPush`（`com.coloros.mcs`）以及非 ColorOS 实机测试的全部核心结论统一归纳，供后续 `OHealthBridge` 集成与独立 `MiUmsProvider` 演进参考。
>
> **证据分级**：严格区分 **已实测通过**、**已静态确认**、**主机单测/静态校验通过** 与 **待实机验证**。

---

## 1. 六通道全景图（CH1 ~ CH6）

OPPO 流体云并非只有“App 集成 SDK 在 UMS 注册并回调”这一条路径，实际由本地直连与云侧下发共同构成；此外新增基于开源 `MiPushFramework` 的跨厂商超级岛桥接验证通道（CH6）：

| 通道 | 入口 / 组件 | 方向与载荷 | 是否校验服务端签名（客户端静态） | 非 ColorOS（如小米 HyperOS / 类原生）接管现状 |
| :--- | :--- | :--- | :--- | :--- |
| **CH1**：Seedling / CardWidget SDK ↔ UMS | `com.oplus.pantanal.ums.IntentProvider` + `SEEDLING_CARD` Provider + `CardServiceServerProvider` | **双向**：App 声明 Provider 并调 `start_intents`；UMS 发现后反向 `pull` / `notifyChange`；App 回传 `UIDataProto` | **否**（`apk2` 内嵌 `seedling-support v4000011` 未见对 UMS 签名校验，但检查 `SDK_INT>=33`、`OplusBuild.SDK_VERSION>=30` 及 `meta-data`） | **可行但较重**；已分析清楚，因高德与腾讯地图均未使用 CH1，暂未在 `MiUmsVerifier` 实现 |
| **CH2**：OIntent 标准意图共享 → SceneService | `content://IntelligentIntent`（`queryFeature` / `shareIntent` / `deleteIntent` / `deleteEntity` / `getSid`） | **单向推送为主**：结构化 JSON，轻量无 `UIDataProto` 负担 | **否**（高德、腾讯均零服务端签名校验；注：原版 `SceneService` 在自身代码内用 21 包 SHA-1 白名单限制调用方，但自建 `MiUMS` 无需模仿该限制） | **最推荐，已实测跑通**（高德驾车 `111`、高德公交地铁 `10200`、腾讯驾车 `536879303`） |
| **CH3**：OPPO 云端 Push MCS → SceneService | `SceneAppPushService` / `ScenePushService`（`RECEIVE_MCS_MESSAGE`）→ `ScenesPushManager` | **云端下发**：第三方业务云 → OPPO 云 → MCS → `SceneService` → 部分转为 `content://IntelligentIntent` | 不经本地三方 App 调用 UMS（受服务端 `RegId` / 设备生态约束） | **本地 `MiUMS` 无法直接截获**；须结合 CH5 观测确认真实下行帧 |
| **CH4**：快应用共享存储中心 | `content://com.nearme.instant.platform.sharedDataCentre`（`setOrUpdateSharedData`） | **单向推送**：`__target` / `__key` / `__data`（JSON ≤ 2048B）/ `__expired`，期望返回 `result=200` | **否**（`org.hapjs.storage.StorageImpl` 零签名、零品牌校验） | **极高可行性，已实测跑通**（高德步行 `101`、骑行 `102`） |
| **CH5**：`OPush`（`com.coloros.mcs`）长连接只读观测层 | `walkonbothsides/OPush` `v1.0.15` 进程内 16 个 DexKit 目标 | **纯只读观测**：在帧层/解密/Protobuf/日志层拦截，不改变 OPush 行为 | N/A（仅观测） | **已实现于 `MiUmsVerifier v0.1.3`**（主机单测 + 16/16 锚点校验通过，**待装 OPush 实机测试**） |
| **CH6**：`MiPushFramework` 超级岛桥接（`com.xiaomi.xmsf`） | `magisk317/MiPushFramework` `v1.1.5` 进程内 10 个 DexKit 目标 + 三方应用 Framework Hook | **观测 + 原始 extras 透传 + 虚拟能力探测 + 并发会话区分**：抓取/保留 `miui.focus.param` / `custom` / `pics`，虚拟 `notification_focus_protocol=3` 与 `canShowFocus=true` | 走公开 MiPush 扩展协议（仅按 `regId` 下发） | **已实现于 `MiUmsVerifier v0.2.1`**；已在 HyperOS 实测 `10/10` (66ms) 捕获淘宝闪购 `param_v2` (`isMiui=1`, `PostedTarget`)，**待非小米/类原生与多应用并发实测** |

### 关键纠偏（已对齐 `apk1` & `apk2` 与 `OPush v1.0.15` 源码）
1. **`com.oplus.pantanal.ums` 的 `PushService` 不是云侧流体云入口**：它仅是 `HLog.PushService`（远程日志收集）。
2. **`com.coloros.sceneservice` 才是唯一的云侧流体云 OPush 接收端**：`SceneAppPushService` + `ScenePushService` → `ScenesPushManager.a(content)`，识别并路由 4 类云侧 JSON 协议：
   - `standard_intent`：`method` ∈ `{shareIntent, deleteIntent, deleteEntity}` + `eventBody` / `provider[]`（转发回 `content://IntelligentIntent`）
   - `takeout_push`：含 `appPkg`（美团外卖）
   - `legacy_intent`：`eventBody` + `serviceProvider` / `serviceType`（饿了么 / 淘宝 / 京东 / 滴滴 / 大麦 / 12306）
   - `express`（`express_bind` / `express_event`）与 `trip`（`acc_dev_change`）
3. **`walkonbothsides/OPush` `v1.0.15` 没有通用流体云优化**（DEX 静态检索确认）：未见任何 `fluid` / `sceneservice` / `pantanal` / `seedling` 适配类；唯一相关的是实现 heytap 下载进度回调 `ILiquidApiService` / `ILiquidCallback` 的 `LiquidTasks` / `LiquidService`（Android 16 `ProgressStyle` + `setRequestPromotedOngoing` 通知渠道 `mcs_live_updates`）。因此跨品牌拿云侧卡片数据应优先评估 **CH6（`magisk317/MiPushFramework` 超级岛通道）**（详见 `07_mipush_ch6_focus_bridge.md`）。
4. **云侧流体云在 `OPush` 上的 6 大盲区**（已在 `MiUmsVerifier v0.1.3` 中针对性补齐只读观测）：
   1. `channelId != 1` 的下行 PUBLISH 帧（OPush 默认直接丢弃）；
   2. `IPushMessageList` 中的 `field 1`（`BROADCAST_NOTIFICATION`）、`field 2`（`BROADCAST_PUSH`）、`field 4`（`INSTANT_PUSH`）及未知 oneof 变体；
   3. `push.type` 不在 `{"1", "4", "6", "21"}` 集合内；
   4. `McsDataMessage` 的 `field 22/23`（OPush 立即 `Arrays.fill(..., 0)` 仅置 `specialPayload=true`）；
   5. `McsDataMessage` 的 `field 15` / `McsNotificationMessage` 的 `field 39`（非空直接抛 `*_ROUTING_UNSUPPORTED`）；
   6. `PUSH_TARGET_UNAVAILABLE`（云端下发 `appPackage = "com.coloros.sceneservice"` 等未安装系统包导致直接跳过）。

---

## 2. 第三方应用接入方式汇总矩阵

| 应用 / 包名 | 场景 / `bizType` | 通道与关键标识 / `serviceId` | 主要门控（非 ColorOS） | 当前状态 |
| :--- | :--- | :--- | :--- | :--- |
| **高德地图**<br>`com.autonavi.minimap` `17.06.0.2020` | 驾车导航 (`111`) | **CH2** `Navigation.NotifyDrivingNavigationStatus`<br>`{"default":"536878696"}` | `areActivitiesEnabled()` 实测原始为 `false`（品牌+云控），需 `driveTraffic=true` 放行 | **已实测通过** |
| 高德地图 | 巡航红绿灯 (`112`) | **CH2** `Navigation.NotifyCruiseTrafficLightStatus`<br>`{"default":"536878516"}` | 品牌检查 + `external_traffic_light.switch`（实测 int 原始为 `0`，需旁路） | 静态确认 + 已观测检查点；待纯巡航实测 |
| 高德地图 | 步行 (`101`) / 骑行 (`102`) | **CH4** `com.autonavi.minimap.quick.navigation` / `navigation`<br>`536878018`（`route_type=0/1`区分） | Java 层无品牌检查，云控 `oppo_foot_ride` 默认 `"1"` | **已实测通过**（~1 Hz，`result=200`） |
| 高德地图 | 公交地铁 (`10200`) | **CH2** `Navigation.NotifyPublicTransportStatus`<br>`{"default":"536879317"}` | **JS 层门控**：未开 `ajxBrand` 时仅走内部 `biz=103`；开启 `ajxBrand=true`（`os.brand="OPPO"`）后立即推 CH2 | **已实测通过**（~1 Hz，`status="9"`/`arrived=true` 结束） |
| 高德地图 | 打车 (`202`) | **CH4** `com.nearme.quickapp.taxi` / `rideHailingData`<br>`536877203` | 云控 `oppo_taxi_process.switch == 1`（默认 `0`） | 静态确认；待实测 |
| **腾讯地图**<br>`com.tencent.map` `11.9.0` (`6041`) | 驾车导航 | **CH2** `Navigation.NotifyDrivingNavigationStatus`<br>`{"map":{"default":"536879303"}}` | 策略工厂按 `Build.MANUFACTURER` 分流小米焦点通知；需 `tmapForceOppo=true` 切换 `OppoStrategy`；**仅退后台/PiP 推送** | **已实测通过**（含 `deleteEntity` 销毁闭环） |
| 腾讯地图 | 巡航红绿灯 | **CH2** `Navigation.NotifyCruiseTrafficLightStatus`<br>`{"default":"536879383"}` | 同上 + 车速（`>10 km/h` 持续 `3s`）与距离（`>200m`）门控 | 静态确认；待实测 |
| 腾讯地图 | 步行 / 骑行 / 公交 / 打车 | 全 26 个 DEX 扫描：**未接入** OPPO 动态岛（CH2/CH4 均无引用） | — | **已实测负结果**（公交/骑行 0 事件）+ 静态确认 |
| **淘宝 / 淘宝闪购**<br>`com.taobao.taobao` | 外卖 / 闪购订单 | Manifest：`IntelligentIntent=0`、`sharedDataCentre=0`、`SEEDLING_CARD=0`；含 `Agoo=16`、`coloros.mcs=3`、`heytap.mcs=2`（`host_less_card` `536878642` / `536878973`） | 走云侧 Push MCS 链路 | Manifest 静态确认；待配合 CH5 实测 |
| **SceneService 内置白名单（21 包）** | 停车/充电/换电/排队/团购等 | **CH2** `IntelligentIntent`（Koin `zc0.b`）：支付宝、大众点评、哈啰、朴朴、抖音、拼好饭、高德、腾讯地图、美团系、同程、飞猪、大麦、猫眼、微信、美的等 | 依赖各三方 APK 自身是否校验品牌/云控 | 源自 `apk2` `SceneAppXmlParse.java:97` 静态确认 |
| **SceneService 云侧列表** | 外卖/打车/票务/快递/火车 | **CH3** `PKG_LIST_DATA_FROM_CLOUD` & `ScenesPushManager`：美团/外卖、饿了么、京东外卖、滴滴、大麦、12306、淘宝、快递、携程/同程 | 需服务端下发；注：美团同时在 `apk2` 中被引用 `content://com.sankuai.meituan.oppofanzaiprovider`（`TAKEOUT_SCENE_SEEDLING_PROVIDERS`），是否为纯云侧仍需结合美团 APK 本身确认 | 源自 `apk2` 静态确认 |

---

## 3. 协议差异与 `OHealthBridge` 集成注意事项

### 3.1 高德 vs 腾讯地图（同为 `CH2` `Navigation.NotifyDrivingNavigationStatus`）
| 维度 | 高德地图（驾车 `111`） | 高德地图（公交 `10200`） | 腾讯地图（驾车） |
| :--- | :--- | :--- | :--- |
| `serviceId` 结构 | `{"default":"536878696"}` | `{"default":"536879317"}` | **`{"map":{"default":"536879303"}}`**（多一层 `map` 嵌套） |
| 会话 ID 策略 | `identifier` / `entityId` **每帧变**（毫秒时间戳） | `identifier` 每帧新 UUID，**`entityId` 固定 UUID** | `identifier` / `entityId` **全程固定** |
| 图标格式与体积 | `navigationIcon` WebP Base64（变更帧携带）；每帧带 `brandLogo`（~10 KB） | 线路/站点结构化字段，无大图 | `navigationIcon` **PNG Base64**（每帧携带）；**无 `brandLogo`** |
| `distance` 文案 | 纯数字字符串 + `distanceUnit` | 结构化 `totalDistance` 等 | `spEnhance` 激活时可能直接放引导文案（`distanceUnit=""`） |
| 结束 / 清卡方式 | 未测到结束帧（持续观察 `deleteIntent`） | **无 `deleteIntent`**，末帧发送 `status="9"`、`arrived=true` 并调 `bizEndWithSessionId` | 回前台与结束导航均主动调 **`deleteEntity`** 闭环 |
| 推送时机 | 前后台均观测到（变更驱动） | ~1 Hz | **仅退后台或画中画（PiP）时推送** |

> **给 `OHealthBridge` 的解析建议**：
> 1. `serviceId` 需兼容 `serviceId.map.default` / `serviceId.default` 双路径取值；
> 2. `navigationIcon` 需兼容 WebP 与 PNG 两种 Base64 解码；
> 3. 会话去重键统一使用 `intentEntity.entityId`（高德驾车还需结合固定会话映射防卡片堆积）；
> 4. 结束清卡同时监听 `deleteIntent` / `deleteEntity` 与公交 `status=="9"` / `arrived==true`；
> 5. **`VirtualUmsProvider` 必须与外部接收 Provider 彻底隔离**，严禁向第三方 App 放开 `miumsSetState` / `miumsSetUpk` 等内部管理接口；同时修正 `IntentProvider` 探测键名（见 `01_ums_sdk_registration_analysis.md` 第 6 节）；
> 6. 对接 `CH6` 开源 MiPush 时，若通知发件包名为 `com.xiaomi.xmsf`，需优先从 `extras` 的 `target_package` / `miui.targetPkg` / `xmsf_target_package` 还原真实目标包名后喂给 `HyperOsFocusParser`；同时按四元组 `(effectivePkg) + (sbn.getKey()/notificationId) + (scene或business + orderId或notifyId) + (sequence/cancel)` 区分多应用与同应用多订单并发卡片（已在 `MiUmsVerifier v0.2.1` 的 `resolveSessionIdentity` 中验证原型）。

---

## 4. 小米 / 非 ColorOS 上应用不在 OPush 注册怎么办？

> 适用场景：安装开源 `walkonbothsides/OPush`（包名 **`com.coloros.mcs`**）后，希望观测淘宝/美团/滴滴等 App 注册与云侧推送。

1. **先确认 `OPush` 自身已就绪**：打开 `OPush`「状态」页，确认已完成设备登记且长连接在线。检查 AdGuard、去广告模块、私人 DNS 或 `hosts` 未拦截 OPPO Push 域名（尤其是 `httpdns-push-cn.heytapmobi.com`、`short.push.heytapmobi.com`、`long.push.heytapmobi.com`）。
2. **必须配置 OPush Zygisk 按应用伪装目标列表**：`OPush v1.0.15` 源码中，Zygisk 伪装模块的默认目标名单为**空**（不会自动对所有应用生效）。需要在 OPush 目标编辑器中显式加入要测试的包名（如 `com.taobao.taobao` 等）并确保 Zygisk 已生效（模块读取 `/data/adb/opush_zygisk/device.conf`）。
3. **排查环境隐藏模块冲突**：确认未在 HMA（隐藏应用列表）或其他“一键隐藏环境”模块中对目标应用隐藏了 `com.coloros.mcs`。
4. **重新触发注册**：很多 App 仅在首次安装或清数据后初始化 Push SDK 并向 MCS 发起注册；配置好目标列表后，需**卸载重装**（或清除数据）目标应用再启动，随后回到 OPush「应用」页及 `MiUmsVerifier` 的 `CH5` 标签页确认是否出现 `REG_CB`。

---

## 5. 验证状态矩阵

| 项目 | 类别 | 当前状态 |
| :--- | :--- | :--- |
| `apk1`（UMS `17.26.6`）& `apk2`（SceneService `17.13.6`）协议分析 | 静态逆向 | ✅ 已静态确认 |
| `OPush v1.0.15` 流体云优化检索（仅下载进度 `LiquidTasks`） | 静态字节码校验 | ✅ 已静态确认 |
| 高德地图（`17.06.0.2020` / `16.16.6.2013`）驾车 `111`（CH2 + `deleteIntent` 闭环）、步骑行 `101/102`（CH4）、公交 `10200`（CH2 + `ajxBrand`） | 实机验证（Xiaomi HyperOS） | ✅ 已实测通过 |
| 高德地图 CH4 `eventType=2`、纯巡航红绿灯 (`112`)、打车 (`202`) | 实机验证 | ⏳ 待验证 |
| 腾讯地图（`11.9.0`）驾车（CH2 `OppoStrategy` + `deleteEntity`）及公交/骑行负结果 | 实机验证（Xiaomi HyperOS） | ✅ 已实测通过 |
| 腾讯地图 巡航红绿灯 (`536879383`) | 实机验证 | ⏳ 待验证 |
| `MiUmsVerifier v0.1.3` 构建、签名一致性、主机单测 `TestProtoWireInspector` | 构建 / 单测 | ✅ 已验证通过 |
| `OPushDexKitResolver` 16 项锚点对 `OPush-1.0.15.apk` 唯一匹配 | 静态字节码校验 | ✅ `16/16` 唯一匹配 |
| `MiUmsVerifier v0.1.3` `CH5_OPUSH` 运行态 Hook、真实三方注册与云侧推送捕获 | 实机验证 | ⏳ 待安装 `OPush` 后实测 |
| `MiUmsVerifier v0.2.1` 构建、签名一致性、主机单测 `TestFocusParamInspector`（含会话区分）+ `TestProtoWireInspector` | 构建 / 单测 | ✅ 已验证通过 |
| `MiPushDexKitResolver` 10 项锚点对 `xmsf_v1.1.5.apk` 唯一匹配 | 静态字节码校验 | ✅ `10/10` 唯一匹配 |
| `MiUmsVerifier v0.2.0` CH6 HyperOS 基线实测（`SCANNED 10/10 66ms`、捕获淘宝闪购 `param_v2` + 8 图、`PostedTarget`、`isMiui=1`） | 实机验证（Xiaomi HyperOS） | ✅ 已实测通过 |
| `MiUmsVerifier v0.2.1` `builder.mExtras` 验真、`FOCUS_PLAN` 图片口径、多应用/多订单并发 `sessionKey` 及取消清理 | 实机验证 | ⏳ 待实机复测（需重启 `com.xiaomi.xmsf`） |
| 非小米 / 类原生（`isMiui=2`）`FOCUS_PRESERVED` 保留透传与 `FocusCapHooks` 虚拟能力探测 | 实机验证 | ⏳ 待非小米/类原生设备实测 |
| `MiUmsVerifier v0.3.0` Feed v1 高德 CH2 驾车实测（`latestSeq=77`, `缓存资产数=1` WebP 去重, `deleteIntent` 闭环清零） | 实机验证（Android 17） | ✅ 已实测通过 |
| `MiUmsVerifier v0.3.1` 修复 CH2 `turnIcon` 沿用、`title` 合成、动态报告版本号、安全清日志与旧版进程提醒 | 构建 / 主机单测 | ✅ 已验证通过（待实机复测 CH6 与联调） |
| `OHealthBridge`（`experiment/only_miums`）接入 Feed v1 接收端（Phase 2，单槽位并发溢出至 `536878999`） | 主工程开发 | ⏳ 待推进（Phase 1 保持 `OHealthBridge` 零修改，详见 `08_feed_protocol_v1.md`） |
