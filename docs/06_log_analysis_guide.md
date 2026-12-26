# MiUmsVerifier 日志分析指南（可直接发给其他 AI）

> **使用方式**：把本文件**全文**连同你的 `MiUmsVerifier` 诊断报告（或 `adb logcat -s MiUmsVerifier` 日志）一起发给任意 AI。分析完成后，只需把对方按文末「回传结论模板」生成的简短结论发回来即可，大幅节省上下文与额度。

> **版本更新说明（v0.1.1 ~ v0.1.3）**：本文初版面向 `v0.1.0` 编写。`v0.1.1` 起已支持完整 **Markdown 报告导出**（历史事件折叠 Base64 大图，最后一条保留完整原文，不再受 50 条与 8192 字符截断限制）；`v0.1.2` 新增腾讯地图（`com.tencent.map`）`CH2` 观测；`v0.1.3` 新增 `OPush`（`com.coloros.mcs`）只读 `CH5_OPUSH` 观测（详见 [`RESEARCH_SUMMARY.md`](RESEARCH_SUMMARY.md) 与 [`05_real_device_test_findings.md`](05_real_device_test_findings.md)）。

---

## 一、给分析 AI 的任务说明

请你作为 Android IPC / LSPosed / 高德地图流体云协议分析助手，阅读用户提供的 `MiUmsVerifier` 诊断报告或 logcat 日志，判断高德地图（`com.autonavi.minimap`）在 Xiaomi HyperOS 上是否成功连接并回调了模拟的 OPPO 通道，提取关键协议字段，定位被门控拦截的环节，并**严格按第六节「回传结论模板」输出精简结论**。

**分析约束**：
1. 只能依据日志中**实际出现**的字段、计数和事件下结论；没出现的标记为「未触发/未观测」，严禁猜测补全。
2. 输出时必须**脱敏**个人隐私：真实道路名/位置、订单号、司机姓名、车牌号等请替换为 `<road>` / `<orderId>` / `<plate>` 等占位符；超长 Base64 图片字段请折叠为 `<base64 len=N prefix=...>`。
3. 不要重复粘贴原始日志全文，最终输出要足够精简，便于直接回传给开发侧 Agent 继续迭代。

---

## 二、背景与通道契约

项目目标是在 **Xiaomi HyperOS** 上构建类似 MiPush 的独立接收通道（MiUMS），捕获高德等 App 通过 OPPO 原生流体云/意图 SDK 主动推送的数据，最终供 `OHealthBridge` 转发到 OPPO Watch。

验证工具 **`MiUmsVerifier` (`dev.miums.verifier`, v0.1.0)** 独立于 `OHealthBridge`，**未实现**通道 1（`SEEDLING_CARD` / `com.oplus.pantanal.ums.IntentProvider`），仅实现高德实际调用的两个通道：

### 1. 通道 2：`content://IntelligentIntent`（`CH2_INTENT`）
- 无客户端签名校验；高德主包已声明 `QUERY_ALL_PACKAGES` 与 `<queries><provider android:authorities="IntelligentIntent"/>`。
- 支持的方法与返回契约：
  - `queryFeature`（`arg`: `querySupportIntent` / `enableIntelligentIntent` / `querySupportIntentByPackage`）：返回 `Bundle("result")` = `{"code":0,"message":"call method success","data":"{\"querySupportIntent\":true}"}`（**注意**：`data` 必须是 JSON **字符串**，不能是嵌套对象）。
  - `shareIntent`（`extras["intentData"]` JSON）：返回 `{"code":0,"message":"success"}`。
  - `deleteIntent` / `deleteEntity`（`intentName`, `entityIds` 或兼容 Vivo 的 `identifiers`）：返回 `{"code":0,"message":"success"}`。
  - `getSid`：返回 `data` JSON 字符串含 `sid="miums_verifier_sid"`。

### 2. 通道 4：`content://com.nearme.instant.platform.sharedDataCentre`（`CH4_SHARED`）
- 基于 `org.hapjs.storage.StorageImpl.setSharedData`，客户端字节码无签名或品牌校验。
- `setOrUpdateSharedData`：读取 `__target`、`__key`、`__data`（JSON 字符串，≤2048 字符）、`__expired`（`long`），返回 `Bundle.putInt("result", 200)`（`200` = `CODE_WRITE_SHARED_SUCCESS`）。

### 3. 双模 LSPosed 开关（`config={...}`，默认全关）
通过内部 `content://dev.miums.verifier.control` 同步开关与回传轨迹（无需 Root）：
- `observe`：观测模式，Hook `NativesModuleWearable`（`areActivitiesEnabled`、`bizBegin`、`bizBeginWithData`、`sendMessage`、`sendMessageWithSessionId`、`sendLockScreenMessage`、`bizEnd`、`bizEndWithSessionId`）及 5 个 OPPO 设备 `isSupport`，上报 `HOOK_TRACE`。
- `driveTraffic`：放行驾车 (`111`) 与巡航红绿灯 (`112`) 门控（`areActivitiesEnabled` 返 `true`、`TrafficLightConnectDevice.isSupport` 旁路 `Build.BRAND` 检查并回调 `client != null`、云控 `DriveLiveView.drive_liveview_switch` 与 `external_traffic_light.oppo_switch` / `switch` 返 `1`）。
- `footRideTaxi`：放行步骑行 (`101/102`) 与打车 (`202`) 云控（`foot_ride_config.oppo_foot_ride` 返 `1`、`oppo_taxi_process` JSON 强制 `switch=1`）。
- `ajxBrand`（实验性）：将 `AjxModuleOs.brand` 设为 `"OPPO"`（用于排查 `10200` 通用模板是否在 JS 层检查品牌）。

> **零 Hook 待机逻辑**：4 个开关全为 `false` 时，即使 LSPosed 勾选了高德，[`HookEntry`](../src/dev/miums/verifier/xposed/HookEntry.java) 也会在 `attachBaseContext` 后直接上报 `hookMode=STANDBY_ZERO_HOOK`、`dexKit=SKIPPED_ZERO_HOOK` 并退出，不加载 `libdexkit.so`、不挂任何业务 Hook。如果用户从「全关」切换到「开启」，必须**强停并重启高德**才会挂载 Hook。

---

## 三、高德 `17.06.0.2020` 业务场景对照表

| 场景 | `bizType` | 预期通道 | 关键标识（`intentName` / `__target` + `__key`） | `serviceId` | 已知门控 / 当前状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 驾车导航 | `111` | `CH2_INTENT` | `Navigation.NotifyDrivingNavigationStatus` | `{"default":"536878696"}` | **已实测零 Hook 跑通**（HyperOS 上无 Hook 主动每秒推送 `shareIntent`）；`areActivitiesEnabled()` 含品牌+云控判断 |
| 巡航红绿灯 | `112` | `CH2_INTENT` | `Navigation.NotifyCruiseTrafficLightStatus` | 待实测确认 | `TrafficLightConnectDevice.isSupport` 检查 `Build.BRAND`（oppo/oneplus/realme/vivo）；`TrafficLightNewService.onBind` 检查 `external_traffic_light.oppo_switch` |
| 步行导航 | `101` | `CH4_SHARED` | `__target=com.autonavi.minimap.quick.navigation`, `__key=navigation` | `536878018`（或 `536879317`） | `OPPOFootRideSharedStorageDevice.isSupport` 默认 `foot_ride_config.oppo_foot_ride="1"`，待零 Hook 实测 |
| 骑行导航 | `102` | `CH4_SHARED` | `__target=com.autonavi.minimap.quick.navigation`, `__key=navigation` | `536878018`（或 `536879317`） | 同步行（`route_type=1` 区分骑行），待零 Hook 实测 |
| 打车/网约车 | `202` | `CH4_SHARED` | `__target=com.nearme.quickapp.taxi`, `__key=rideHailingData` | `536877203` | `send()` 检查云控 `oppo_taxi_process.switch == 1`，待实测 |
| 通用意图模板 | `10200` | `CH2_INTENT` | 由 `bizBeginWithData` 传入 `authority` / `intentName` | 动态 | 需观察 `LiveCardOppoIntelligentTemplate` 是否触发及 JS 是否检查 `os.brand` |

---

## 四、日志格式与 v0.1.0 已知现象

### 1. 报告头
```text
hookMode=<STANDBY_ZERO_HOOK | LSP_ACTIVE (N hooks) | INSTALL_ERROR | NO_HEARTBEAT>
proc=<进程名> amapVer=<高德版本> dexKit=<SKIPPED_ZERO_HOOK | SCANNED x/18 (...) | CACHE_HIT x/18 | LIB_LOAD_FAILED | SCAN_ERROR>
dexKitTargets={...}   # 每项为 类名#方法名(参数类型) 或 "MISSED"
config={observe=..., driveTraffic=..., footRideTaxi=..., ajxBrand=...}
```

### 2. 应用注册状态行
```text
com.autonavi.minimap [<状态>] ch2Probe=<N> ch2Share=<N> ch2Del=<N> ch4Push=<N> ch4End=<N> hook=<N>
intents=[...] targets=[...] serviceIds=[...] active=[...]
```
状态判定：`ACTIVE`（`ch2Share>0` 或 `ch4Push>0`）> `PROBED`（有探测/删除/结束）> `HOOK_ONLY`（仅 `hook>0`）> `IDLE`。

### 3. 事件类型
- `[CH2_INTENT/PROBE]`：`queryFeature` / `getSid`
- `[CH2_INTENT/SHARE]`：`shareIntent`（实时推送卡片）
- `[CH2_INTENT/DELETE]`：`deleteIntent` / `deleteEntity`（卡片销毁）
- `[CH2_INTENT/OTHER]` / `[CH4_SHARED/OTHER]`：未知方法兜底（**重点留意**，可能代表新版协议方法名）
- `[CH4_SHARED/PUSH]`：`setOrUpdateSharedData` 且 `eventType != 2`（`0`=START, `1`=UPDATE）
- `[CH4_SHARED/END]`：`setOrUpdateSharedData` 且 `eventType == 2`（END）
- `[HOOK_TRACE/TRACE]`：高德内部方法轨迹（`areActivitiesEnabled`、`bizBegin*`、`sendMessage*`、`sendLockScreenMessage`、`bizEnd*`、`*.isSupport`、`TripCloudUtils.*`、`OppoTaxi.cloudCfg`、`AjxModuleOs.<init>`）

### 4. v0.1.0 已知正常现象（不要误报为 Bug）
1. **`payload` 在 8192 字符处截断**：高德 `CH2_INTENT/SHARE` 的 `intentEntity.brandLogo` 内嵌了约 11 KB 的 WebP Base64 字符串，`RegistryStore` 的 8192 字符上限会把其后的字段截断（报告里显示 `...(truncated ...)`）。这不是高德丢字段。
2. **`serviceId` 显示为 JSON 对象**：例如 `{"default":"536878696"}`，属于高德真实格式（v0.1.0 未拆解 `.default`）。
3. **`identifier` 每秒变化**：驾车导航每秒产生新时间戳 ID，导致 `active=[...]` 列表快速增长；如果未收到 `deleteIntent` 且列表变长，需重点标注用户是否已经结束导航。
4. **`ch2Probe=0` 但 `ch2Share>0`**：通常是因为用户在点击「清空记录」前高德已完成 `queryFeature` 探测并缓存了连接；**不是**故障。
5. **`dexKitTargets` 全为 `MISSED` 或 `{}`**：先看 `dexKit` 字段——若为 `SKIPPED_ZERO_HOOK`，表示用户当时处于零 Hook 模式，属于预期行为。
6. **`hookMode=NO_HEARTBEAT`**：表示 LSPosed 未启用模块、未勾选高德、或高德尚未重启。
7. **`MiUmsVerifier` 报告最多只包含最近 50 条事件**：完整记录（最多 200 条）可查 `adb logcat -s MiUmsVerifier`（但 logcat 仅输出摘要，不含完整 JSON payload）。

---

## 五、分步分析清单

请按以下顺序检查日志：

1. **运行模式核对**：确认 `amapVer`、`hookMode`、`dexKit` 命中数（重点列出所有 `MISSED` 目标）以及 `config` 四个开关状态。
2. **各场景回调核对**：
   - `CH2_INTENT` 是否收到 `queryFeature` / `shareIntent` / `deleteIntent` / `OTHER`？频率是否正常（如 ~1 Hz）？
   - `CH4_SHARED` 是否收到 `setOrUpdateSharedData`（`PUSH` / `END`）？`__target`、`__key`、`serviceId`、`eventType` 是否符合对照表？
   - 有没有出现对照表之外的 `intentName`、`__target`、`serviceId` 或未知 `method`？
3. **字段提取与完整性**：
   - 列出已捕获的非 Base64 业务字段键名与典型值类型（脱敏）。
   - 若 `payload` 含 `...(truncated`，明确记录「因 Base64 图标/超长文本导致尾部字段被 v0.1.0 截断」，并列出截断前可见的最后几个键。
4. **生命周期闭环检查**：
   - 驾车/红绿灯结束导航时是否收到 `deleteIntent` / `deleteEntity`？
   - 步骑行/打车结束时是否收到 `eventType=2`（`CH4_SHARED/END`）？
   - `identifier` / `serviceInstanceId` 是固定会话 ID 还是每帧变化？
5. **失败/无回调根因排查（结合 `HOOK_TRACE`）**：
   - 若某场景无 `CH2`/`CH4` 回调，检查 `HOOK_TRACE` 中：
     - `bizBegin` / `bizBeginWithData` 是否触发（`bizType` 是什么）？
     - `areActivitiesEnabled` 是否返回 `false`？
     - `*.isSupport` 是否被调用？`TrafficLight.isSupport` 是否被旁路？
     - `TripCloudUtils.int/str` 或 `OppoTaxi.cloudCfg` 原始值 (`orig=`) 是否为 `0` / `null`？
   - 若 `dexKit` 报错（`LIB_LOAD_FAILED` / `SCAN_ERROR` / 关键目标 `MISSED`），明确列出具体失败项与目标名。
   - 若完全没有 `HOOK_TRACE` 且开关已开，提示检查是否忘记「强停并重启高德」。

---

## 六、回传结论模板（请分析 AI 严格按此格式输出）

```markdown
### MiUmsVerifier 日志分析结论
- **测试环境/模式**：amapVer=<...> | hookMode=<...> | config=<obs/dt/frt/ajx> | dexKit=<状态, 命中数>
- **DexKit 未命中**：<无 或 列出 key>
- **通道与场景结论**：
  - 驾车 (111 / CH2)：<成功推送 / 仅探测 / 无回调 / 未测>（约 <N> 条/频率，deleteIntent：<有/无/未测>）
  - 红绿灯 (112 / CH2)：<...>
  - 步骑行 (101/102 / CH4)：<...>
  - 打车 (202 / CH4)：<...>
  - 通用模板 (10200 / CH2)：<...>
  - 未预期/新方法/新标识：<无 或 列出>
- **已确认协议字段（已脱敏）**：
  - <channel/intentName 或 target+key>：`serviceId=<...>`, `id策略=<固定/每帧变>`, 可见关键字段=`[...]`, 是否被8192截断=`<是(原因)/否>`
- **阻断/异常点**：
  - <仅列有日志证据的项：如 orig=0 云控拦截、未触发 bizBegin、deleteIntent 缺失、DexKit 报错等>
- **建议下一步（最多 3 条）**：
  1. ...
  2. ...
  3. ...
```
