# OPush 与 MiUmsVerifier 流体云回调调研与集成设计汇总报告

- **整理时间**：2026-12-26（UTC）
- **当前阶段**：只读调研完成，**未修改** `OHealthBridge` 及 `MiUmsVerifier` 任何源码，暂缓编码等待对齐另一个会话中的 UMS 相关应用反编译实测结论。
- **涉及仓库与资产**：
  - 上游项目：[`walkonbothsides/OPush`](https://github.com/walkonbothsides/OPush)（最新 Release `v1.0.15`，发布于 `2026-12-25T06:19:36Z`）
  - 独立验证器：`MiUmsVerifier`（`dev.miums.verifier`，云端硬盘最新版 `v0.1.2`）
  - 参考仓库：`18wake/OHealthBridge`（保持干净未改动）

---

## 文档概述与当前进度

### 背景与目标
1. 探索在非 ColorOS / 类原生设备上，借助 `OPush`（OPPO/HeyTap Push 兼容服务 + Zygisk 按应用属性伪装）获得 OPPO 流体云（尤其是云侧流体云）消息回调的可行性。
2. 遵循用户的架构方向：将信息获取与注册管理能力逐步从 `OHealthBridge` 剥离，集中集成到独立应用 `MiUmsVerifier`（注册管理器）中，为类原生 ROM 环境做准备。

### 已完成内容（全部只读）
- 完成 `walkonbothsides/OPush`（`v1.0.15`）核心源码排查：构建配置、Release Manifest、Zygisk 属性表、注册与 `RegId` 回调链路、MCS 长连接帧层、加解密、Protobuf 信封与业务解码、消息过滤/丢弃盲区、`LiquidTasks`、`ServiceEventLog`。
- 完成 OPPO 开放平台公开文档索引（`id=13875`、`id=13558`、`id=13564`、`id=13590`）机制梳理。
- 完成 Google Drive 上 `MiUmsVerifier-v0.1.2-src.zip` 的下载与只读源码盘点（临时解压于 `<temp-extract>/MiUmsVerifier`，未改动源码）。
- 完成 `CH5_OPUSH` 集成方案、DexKit 2.3.1 匹配目标表及工程避坑清单设计。

### 证据分级说明
本文严格区分三类信息：
- **【源码已核实】**：直接读取自 `walkonbothsides/OPush` 或 `MiUmsVerifier-v0.1.2-src.zip` 源文件。
- **【公开文档】**：来自 OPPO 开放平台公开开发文档（非端侧逆向）。
- **【待验证假设】**：基于协议形态与 OPush 丢弃路径推测，需结合另一会话的 UMS 反编译结论与实机抓包验证。

---

## 一、`walkonbothsides/OPush` 项目源码深度分析（`v1.0.15`）

### 1.1 基本形态与进程模型【源码已核实】
来源：`app/build.gradle`、`app/src/main/AndroidManifest.xml`、`app/src/release/AndroidManifest.xml`。

- `applicationId`: `com.coloros.mcs`（`namespace 'com.coloros.mcs'`）
- 伪装 MCS 版本号：`BuildConfig.MCS_VERSION_CODE = 53604`，`BuildConfig.MCS_VERSION_NAME = "5.36.4"`
- SDK 范围：`minSdk 31`，`targetSdk 36`，Java 17 编译
- **未混淆**：`release` buildType 中 `minifyEnabled false`、`debuggable false`，类名与方法名在正式版 APK 中保留原样。
- **单进程模型**：在 `app/src/release/AndroidManifest.xml`（及主 Manifest）中，`CompatibilityService`、`CnSessionService`、`ReleaseResumeReceiver`、`ReleaseActivity` 均未声明 `android:process` 属性，全部运行在主进程 `com.coloros.mcs`。
- **注意**：虽然正式版未混淆，按仓库规范与 `MiUmsVerifier` 架构要求，后续 LSPosed Hook 仍须通过 DexKit 2.3.1 动态定位并提供失败降级，不能仅依赖硬编码名称。

### 1.2 Zygisk 设备 / ROM 属性伪装【源码已核实】
来源：`zygisk/magisk/defaults/device.conf`（参考机：OnePlus 15 / `PLK110` / ColorOS 16.1 CN）。

该模块按目标应用列表（per-app）覆写系统属性，使三方 App 认为自身运行在国行 ColorOS/OnePlus 设备上并初始化 OPPO Push SDK：

| 属性键 | 默认值 | OPush 注释说明 |
| --- | --- | --- |
| `ro.build.version.opporom` | `V16.1.0` | 参考固件提取 |
| `ro.build.version.oplusrom` | `V16.1.0` | `my_manifest_build.prop` |
| `ro.build.display.id` | `PLK110_16.0.10.502(CN01)` | `my_manifest_build.prop` |
| `ro.build.version.ota` | `PLK110_11.A.75_0750_202609100021` | `my_manifest_build.prop` |
| `ro.oplus.pipeline.region` | `CN` | `my_region.img` |
| `ro.oplus.regionmark` | `CN` | `adb shell getprop` |
| `ro.oppo.regionmark` | `CN` | 参考固件值 |
| `ro.vendor.oplus.regionmark` | `CN` | `my_region.img` |
| `ro.oplus.image.my_region.type` | `CN_all` | `my_region.img` |
| `persist.sys.oppo.region` | `CN` | `adb shell getprop` |
| `ro.product.brand` | `OnePlus` | `my_manifest_build.prop` |
| `ro.product.manufacturer` | `OnePlus` | `my_manifest_build.prop` |
| `ro.product.model` | `PLK110` | `my_manifest_build.prop` |
| `ro.product.name` | `PLK110` | `my_manifest_build.prop` |
| `ro.product.device` | `OP60FFL1` | `my_manifest_build.prop` |
| `persist.sys.oppo.regionrise` | `1` | **OPush 标注 UNVERIFIED**（MCS 5.36.4 未读取，为其他区域感知 App 保留） |

### 1.3 客户端注册与 `RegId` 回调链路【源码已核实】
涉及文件：`GenericAppRegistration.java`、`ClientRegistrationStore.java`、`AppRegistrationResponse.java`、`SdkRegistrationCallback.java`、`RegistrationCallbackFrame.java`。

1. **入口与校验**：`GenericAppRegistration.registerAndCallback(Context context, Bundle request)` 在单线程 `sdk-enrollment` 线程池中执行：
   - 构造 `SdkRequest(request)`，调用 `verifyCaller(context, -1)` 校验调用方签名及凭证指纹。
   - 通过 `ClientRegistrationStore.state(context, app, mini)` 读取分区 SharedPreferences（存储名为 `client_registration_<SHA256(appPackage)前24位hex>`，若含小程序再拼 `_<SHA256(mini)前24位hex>`）。
   - 若已为 `APP_REGISTRATION_ACCEPTED` 且凭证/签名匹配（且未请求重注册），直接清掉 `target_missing` 并调用 `SdkRegistrationCallback.deliverFromService(context, new Bundle(request))` 回传已有 `registrationId`。
   - 否则读取 `enrollment_state` 中的 `device_id`，组装 `PushInputs.application(...)`，经 HTTPDNS 路由向 **`/api/push/client/register`** 发起 POST 请求（如需重注册且未确认注销，先 POST `/api/push/client/unregister`）。
2. **响应解析**：`AppRegistrationResponse.parse(int status, String response)` 读取 JSON 的 `data.registrationId`，校验 `200 <= status < 300 && code == 0 && validId(id)`（非空、非 `"null"`、无首尾空白、长度 `<= 8192`、无 ISO 控制字符），写入分区 SP 并记 `result = "APP_REGISTRATION_ACCEPTED"`。
3. **回调编码与派发**：`SdkRegistrationCallback.deliverFromService(Context context, Bundle input)`（线程名 `callback-service-delivery`）调用 `RegistrationCallbackFrame.encode(...)` / `encodeCommand(...)`：
   - 成功注册：`command = 12289`、`code = 0`、`content = registrationId`；
   - 失败回调：`command = 12287`、`code = serverCode > 0 ? serverCode : 1002`、`content = "APP_REGISTRATION_FAILED"`；
   - 字段表：`type = "4105"`、`command`、`code`、`appPackage`、`content`、`appKey`、`appSecret`，逐项加密后放入 `Intent` extra；若 `extra` 中有非空 `miniProgramPkg` 则明文附加；
   - 投递 Action：`com.coloros.mcs.action.RECEIVE_MCS_MESSAGE`（代码亦定义 `HEYTAP_ACTION = "com.heytap.mcs.action.RECEIVE_MCS_MESSAGE"`），并记录 `ServiceEventLog.recordRegistration(...)` 与 `ServiceEventLog.recordDiagnostic(...)`。

### 1.4 MCS 长连接与下行解包链路（含 OPush 的丢弃/跳过盲区）【源码已核实】

```text
Socket InputStream
  └─ McsInboundFrame.read(...) -> McsDownlinkCodec.readPublish(input, maxPayloadLength)
       └─ Publish { header, channelId, messageType, payload[] }   (close() 时清零 payload)
            ├─ isCursorRequest(publish) -> 发送 cursorReply (cursor==-1 时触发 CURSOR_BOOTSTRAP_RECONNECT)
            ├─ channelId != 1           -> 【盲区1】ignoredChannelPublishes++ 直接丢弃，不解密、不记录
            ├─ channelId==1 && msgType==1 -> 控制帧，仅回 pubAck(1, cursor)
            └─ channelId==1 && msgType!=1 -> McsDownlinkInspection.inspect(...) & CnNotificationReceipt.receive(ctx, key, enc, cursor)
                 └─ SessionCrypto.decrypt(key, key, encrypted)    (AES/CBC/PKCS5Padding; finally 清零 plaintext)
                      └─ CnNotificationReceipt.receivePlaintext(ctx, plaintext, cursor)
                           └─ McsPushEnvelope.decode(plaintext)   (IPushMessageList protobuf)
                                ├─ field 1 -> 【盲区2】跳过并记 skippedVariants += "BROADCAST_NOTIFICATION"
                                ├─ field 2 -> 【盲区2】跳过并记 skippedVariants += "BROADCAST_PUSH"
                                ├─ field 4 -> 【盲区2】跳过并记 skippedVariants += "INSTANT_PUSH"
                                ├─ 其他未知 field -> 跳过
                                └─ field 3 -> PushMessage { sequence, messageId, taskId, type, content[], supportMcsVersion }
                                     └─ consumeReason(push)
                                          ├─ supportMcsVersion > 53604 -> VERSION_NOT_SUPPORTED
                                          ├─ type ∉ {"1","4","6","21"} -> 【盲区3】UNSUPPORTED_TYPE_<type> 跳过
                                          └─ 其余进入解析:
                                               ├─ McsDataMessage.decode(bytes)
                                               │    ├─ 【盲区4】field 22/23 读出后立即 Arrays.fill(..., 0)，仅设 specialPayload=true
                                               │    └─ 【盲区5】field 15 非空抛 DATA_ROUTING_UNSUPPORTED
                                               ├─ McsNotificationMessage.decode(bytes)
                                               └─ 【盲区6】目标包未安装 -> targetMissing=true -> PUSH_TARGET_UNAVAILABLE 跳过
```

#### (a) 帧层：`McsDownlinkCodec.java`
- `static Publish readPublish(InputStream input, int maxPayloadLength)`：校验固定头高 4 位为 `PUBLISH_TYPE = 3`（否则抛 `"PUBLISH_TYPE_" + (header >>> 4)`）及 flags `(header & 6) != 6`（否则抛 `"PUBLISH_HEADER_FLAGS"`），读取剩余长度（`< 4` 抛 `"PUBLISH_LENGTH"`，`payloadLength > maxPayloadLength` 抛 `"PUBLISH_PAYLOAD_LIMIT"`），再读取两个无符号短整型 `channelId`、`messageType` 与 `payload`。
- `Publish implements AutoCloseable`：`close()` 执行 `Arrays.fill(payload, (byte) 0)`。
- 关键错误锚点：`PUBLISH_HEADER_FLAGS`、`PUBLISH_LENGTH`、`PUBLISH_PAYLOAD_LIMIT`、`PUBLISH_REMAINING_LENGTH`。

#### (b) 会话分发：`CnSessionConnection.java`
- 行 214–234：先处理 `isCursorRequest(inbound.publish)`。
- 行 235–240：**`if (inbound.publish.channelId != 1)` 直接 `ignoredChannelPublishes++` 并 `continue`**，不会进入 `SessionCrypto.decrypt`，也不会记录 payload 长度或内容。
- 行 241–251：`messageType == 1` 作为控制 publish，仅当 `cursor >= 0` 时发送 `pubAck(1, cursor)`。
- 行 252–260：其余 `channelId == 1` 帧进入 `McsDownlinkInspection.inspect(current.key, inbound.publish.payload, ...)`。

#### (c) 加解密：`SessionCrypto.java`
- `decrypt(byte[] key, byte[] iv, byte[] ciphertext)` → 调用 `private static byte[] aes(int mode, byte[] key, byte[] iv, byte[] input)`，使用 `Cipher.getInstance("AES/CBC/PKCS5Padding")` 与 `SecretKeySpec(key, "AES")`。
- `CnNotificationReceipt.receive(Context context, byte[] key, byte[] encrypted, int cursor)` 中直接传 `(key, key, encrypted)`（即 IV 等于 key），并在 `finally` 中 `Arrays.fill(plaintext, (byte) 0)`。

#### (d) 信封解包：`McsPushEnvelope.java`
- `MAX_BYTES = 65536`，`MAX_MESSAGES = 128`。
- `IPushMessageList` 外层只处理 `field 1`（repeated item）；item 内是 oneof：
  - `field 1` → `"BROADCAST_NOTIFICATION"`（仅跳过并计数 `skippedItems++`）
  - `field 2` → `"BROADCAST_PUSH"`（仅跳过并计数 `skippedItems++`）
  - `field 3` → `parsePush(item.child())`（解析 `1=sequence`, `2=messageId`, `3=taskId`, `4=type`, `5=content`, `9=supportMcsVersion`；校验必需字段掩码 `(seen & 50) == 50`，即字段 `1, 4, 5`）
  - `field 4` → `"INSTANT_PUSH"`（仅跳过并计数 `skippedItems++`）
  - 其他字段直接 `skip()`。
- `Push.close()` 清零 `content` 并清空字符串。

#### (e) 过滤条件：`CnNotificationReceipt.java`
- `consumeReason(McsPushEnvelope.Push push)`（行 496–502）：
  - `push.hasSupportMcsVersion && push.supportMcsVersion > BuildConfig.MCS_VERSION_CODE`（当前 `53604`）→ `"VERSION_NOT_SUPPORTED"`；
  - `!Set.of("1", "4", "6", "21").contains(push.type)` → `"UNSUPPORTED_TYPE_" + typeCode(push.type)`。
- 校验 `targetMissing = !ClientRegistrationStore.verifyInstalled(c, app, mini)`；未安装时记录 `ServiceEventLog.recordTargetUnavailable`（`PUSH_TARGET_UNAVAILABLE`）并跳过。
- 被跳过的信封变体与类型分别记入 `recordEnvelopeSkipped`、`recordPushSkipped`；被拒记录入 `recordPushRejected`。

#### (f) 透传消息字段：`McsDataMessage.java`
- `static McsDataMessage decode(byte[] input)` 解析的字段编号：

| Field | 字段名 / 含义 | OPush 处理方式 |
| --- | --- | --- |
| `1` | `appPackage` | 字符串 |
| `2` | `appId` | 字符串 |
| `3` | `content` | UTF-8 字节数组（`close()` 清零） |
| `4` | `description` | 字符串 |
| `8` | `distinctByContent` | bool |
| `13` | `hostPackage` | 字符串（非空时 `targetPackage()` 取它） |
| `15` | routing 字段 | **非空直接抛 `DATA_ROUTING_UNSUPPORTED`** |
| `16` | `verifyRegistrationId` | bool |
| `17` | `registrationId` | 字符串 |
| `18` | `notifyId` | int32 |
| `19` | `messageType` | 默认 `4`；非负 int32（`1`=转通知，`10`=前台非目标时转通知） |
| `20` | `notificationCondition` | JSON 字符串（检查 `app_version` / `mcs_version`） |
| `21` | `notification` | 嵌套 `McsNotificationMessage`（解完清零临时字节） |
| **`22, 23`** | **未知/特殊 payload** | **立即 `Arrays.fill(special, (byte) 0)` 并仅设 `specialPayload = true`** |
| `24` | `keepAliveTtl` | int32（范围异常抛 `DATA_KEEP_ALIVE`） |

- 必需字段校验：`(seen & 30) != 30`（即字段 `1, 2, 3, 4`）→ 抛 `DATA_PROTO_REQUIRED_FIELD`。

#### (g) 通知消息字段：`McsNotificationMessage.java` & `McsMessageRouting.java`
- 主要字段：`1=appPackage`、`2=appId`、`3=title`、`4=content`、`5/13=必选文本(丢弃)`、`6=clickActionType`、`7=clickActionActivity`、`8=clickActionUrl`、`9=actionParameters`、`10/23=非负数字`、`14=logoUrl`、`19=distinctByContent`、`24=hostPackage`、`30=channelId`、`39=routing(非空抛 NOTIFICATION_ROUTING_UNSUPPORTED)`、`40=verifyRegistrationId`、`41=registrationId`、`42=notifyId`、`49=appNotificationVerify`、`56-59=secondaryAction*`、`63=firstClassify`、`64=secondClassify`、`65=option`（含 `1=optionIconUrl`, `18=imageTypes`）、`67=isCommercial`、`72=classifyChannelId`、`74=filterMessagesContent`、`79=serviceChannelId`。
- 必选字段：`{1, 2, 3, 4, 5, 6, 10, 13, 23}`。
- `McsMessageRouting.notification(...)`：当 `messageType == 1` 或（`messageType == 10` 且前台进程是其他 App）且 `notification != null`、通过 `appNotificationVerify` 和 `notificationCondition`（`app_version` / `mcs_version`）时，转换为通知展示。

#### (h) 实时下载任务：`LiquidTasks.java`
- 仅实现下载实时任务接口 `com.heytap.mcs.liquid.service.download.result.ILiquidCallback`（通道 `mcs_live_updates`，SP `liquid_tasks`）。
- 入口：`static synchronized void update(Context c, String app, int loading, String target, String trace, int status, String description, Action action, Action manager, int percent, IBinder callback)`（11 参数）。
- Android 16（SDK 36 / `BAKLAVA_1`）使用 `Notification.ProgressStyle` 与 `setRequestPromotedOngoing(true)`；**并非通用流体云模板/卡片协议引擎**。

#### (i) 统一日志：`ServiceEventLog.java`
- Tag：`OPlusPush`。关键静态方法：`recordRegistration`、`recordPushReceived`、`recordPushRejected`、`recordPushSkipped`、`recordEnvelopeSkipped`、`recordTargetUnavailable`、`recordPushRevoke`、`recordMessageRetry`、`recordMessageIsolated`、`recordQueueBlocked`、`recordQueueReset`、`recordBatchOrder`、`recordNotification`、`recordNotificationSuppressed`。
- 默认带隐私控制选项（`OPTION_MESSAGE_BODY`、`OPTION_AUTH_INPUTS`、`OPTION_REGISTRATION_ID`、`OPTION_DEVICE_ID`）。

---

## 二、OPPO 开放平台流体云机制调研结论【公开文档】

已查阅公开文档编号：
- `id=13875`：账号关联（云侧）
- `id=13558`：意图共享（端侧）
- `id=13564`：代码示例（云侧）
- `id=13590`：环境搭建

### 核心结论
1. **端侧通道 vs 云侧通道**：
   - **端侧直连**（高德/腾讯地图已验证）：三方 App 直接调用本机 `ContentProvider`（通道 2 `IntelligentIntent` / 通道 4 `com.nearme.instant.platform.sharedDataCentre`）。
   - **云侧推送**（外卖、打车、行程等部分场景）：应用端优先通过 **OPush `RegId`**（或 `IntelligentIntent.getSid`，或加密手机号哈希）完成账号关联，随后由业务服务端推给 OPPO 智慧云，再下行到设备。
2. **公开文档提及的端侧系统组件**（**具体内部实现与调用关系待与用户另一个会话的反编译结论对齐，不重复推测**）：
   - `com.coloros.sceneservice`（智慧数据增强服务）
   - `com.oplus.metis`（智慧决策服务）
   - `com.oplus.pantanal.ums`（智慧建议服务）
3. **OPush 能否直接拿到云侧流体云回调？【待验证假设】**
   - OPush 本身**不实现**流体云卡片渲染，也未解析未知消息形态；但**只要云端仍走 MCS 长连接（`com.coloros.mcs`）向设备下发**，OPush 的下行流就是最接近真实帧层的观测点。
   - 若直接只看 OPush 自身UI/通知，以下 **6 种可能路径**都会被悄悄漏掉或丢弃：
     1. 下发在 `channelId != 1` 的 PUBLISH 帧（被 `CnSessionConnection` 直接丢弃）；
     2. 位于 `McsPushEnvelope` 的 `field 1 / 2 / 4`（`BROADCAST_NOTIFICATION` / `BROADCAST_PUSH` / `INSTANT_PUSH`）或其他未知 oneof 变体；
     3. `push.type` 不在 `{"1", "4", "6", "21"}` 集合内（被 `consumeReason` 跳过）；
     4. 载荷藏在 `McsDataMessage` 的字段 `22` / `23`（被 OPush `Arrays.fill` 清零仅置 `specialPayload = true`）；
     5. 下发 `appPackage` 指向 `com.oplus.pantanal.ums` / `com.coloros.sceneservice` 等类原生未安装的系统包（被 `PUSH_TARGET_UNAVAILABLE` 跳过）；
     6. 云端要求端侧组件（如 UMS / `sceneservice`）先向云端完成额外注册或上报 `getSid`/token，仅靠 OPush 自身 `RegId` 并不会触发云端向该设备投递。

---

## 三、现有 `MiUmsVerifier-v0.1.2`（注册管理器）架构与代码盘点【源码已核实】

### 3.1 云端硬盘资产与构建/签名环境
| 文件 | Google Drive ID | 大小 | 备注 |
| --- | --- | --- | --- |
| `MiUmsVerifier-v0.1.2-src.zip` | `<redacted-drive-id>` | 72,752 B | 父目录 `<redacted-drive-id>`；**不含** `verifier-debug.keystore` |
| `MiUmsVerifier-v0.1.2.apk` | `<redacted-drive-id>` | 1,635,434 B | 此前会话核实签名主体 `CN=MiUmsVerifier, O=StandaloneTest, C=CN`，SHA-256 `38ed017df68875d20b4cdaf309c033722f5d298a2b16269cbdbc7fc2f4cf67d7` |

- **签名注意**：因 `src.zip` 不包含 `verifier-debug.keystore`，`build.sh` 在缺失时会自动生成新测试 keystore（证书指纹将与 `v0.1.2.apk` 不同），若直接安装需先卸载旧版 `v0.1.2`，或由维护者提供原 keystore。
- **构建脚本 (`build.sh`)**：无 Gradle，Linux Bash + `aapt` + `javac -source 8 -target 8` + `d8.jar`（`--min-api 26`）+ `zipalign` + `apksigner.jar`。
- **依赖（含 SHA-256 校验）**：
  - `org.luckypray:dexkit:2.3.1`（`da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373`），打包 4 个 ABI 的 `libdexkit.so`（`arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`）
  - `com.google.flatbuffers:flatbuffers-java:23.5.26`（`8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b`）
  - `kotlin-stdlib-2.1.0.jar`（来自 Android SDK `cmdline-tools`）
  - `apistub/`（compile-only）：`libxposed` API `101`/`102` + `androidx.annotation` 桩
- **xposed 配置 (`META-INF/xposed/`)**：
  - `module.prop`：`minApiVersion=101`, `targetApiVersion=102`, `staticScope=true`
  - `scope.list`：当前仅含 `com.autonavi.minimap`、`com.tencent.map`

### 3.2 源码文件与职责清单（共 14 个业务 Java 文件）
| 文件路径 | 核心职责 |
| --- | --- |
| `AndroidManifest.xml` | 包名 `dev.miums.verifier`，`versionCode="3"`，`versionName="0.1.2"`，`minSdk=26` / `targetSdk=34`，`<queries>` 含高德与腾讯地图；注册 4 个 Provider + `MainActivity` |
| `src/dev/miums/verifier/VerifierApp.java` | `Application.onCreate()` 初始化 `RegistryStore.get(this)` |
| `src/dev/miums/verifier/model/VerifierConfig.java` | SharedPreferences `verifier_config` 双模开关；**全部默认 `false`（零 Hook 待机模式）**；当前含高德 4 项、腾讯 3 项开关 |
| `src/dev/miums/verifier/model/RegistryStore.java` | 线程安全持久化存储 `registry_state.json`；定义 `CH2_INTENT` / `CH4_SHARED` / `HOOK_TRACE`；`MAX_EVENTS = 200`；自动折叠 >256 字符 Base64（最后一条保留原样）；输出完整 Markdown 报告 |
| `src/dev/miums/verifier/provider/IntelligentIntentProvider.java` | 通道 2 `content://IntelligentIntent`（`queryFeature`、`shareIntent`、`deleteIntent`、`deleteEntity`、`getSid`；外层 `data` 序列化为 JSON 字符串） |
| `src/dev/miums/verifier/provider/SharedDataCentreProvider.java` | 通道 4 `content://com.nearme.instant.platform.sharedDataCentre`（`setOrUpdateSharedData`，成功返回 `200`） |
| `src/dev/miums/verifier/provider/ControlProvider.java` | 内部控制与遥测 `content://dev.miums.verifier.control`（`ping` / `getConfig` / `reportHookHeartbeat` / `reportHookEvent`）；**白名单目前仅允许自身 UID、`com.autonavi.minimap`、`com.tencent.map`** |
| `src/dev/miums/verifier/provider/ExportProvider.java` | 私有只读 `dev.miums.verifier.export`，用于分享 `files/exports/*.md` |
| `src/dev/miums/verifier/ui/MainActivity.java` | 纯 Android SDK 卡片 UI（无 AndroidX）：环境与归属、应用注册状态（高德/腾讯置顶）、双模 Hook 开关、快捷操作（自检/强停/启动/导出 MD/清空）、实时事件流筛选 |
| `src/dev/miums/verifier/xposed/HookEntry.java` | libxposed 入口；仅处理高德/腾讯主进程；全关时停留 `STANDBY_ZERO_HOOK` / `SKIPPED_ZERO_HOOK`，不加载 `libdexkit.so` |
| `src/dev/miums/verifier/xposed/Xp.java` | libxposed 轻量封装（`Class.forName(..., false, cl)` 防提前 `<clinit>`、`MethodHook`、`hookExecutable`） |
| `src/dev/miums/verifier/xposed/AmapDexKitResolver.java` | 高德 DexKit 2.3.1 定位器与 APK 时间戳缓存（`miums_verifier_dexkit_v1`）；同时提供可复用静态方法（`Target`、`ensureLibLoaded`、`findSingleClass`、`findSingleMethod`、`findMethodInClass`、`putMethod`、`loadMethod`、`loadClass`） |
| `src/dev/miums/verifier/xposed/AmapHooks.java` | 高德双模 Hook 与 2s TTL 配置缓存 |
| `src/dev/miums/verifier/xposed/TencentMapDexKitResolver.java` | 腾讯地图 DexKit 2.3.1 定位器（`miums_verifier_tmap_dexkit_v1`），复用 `AmapDexKitResolver` 辅助方法 |
| `src/dev/miums/verifier/xposed/TencentMapHooks.java` | 腾讯地图双模 Hook（切换 `OppoStrategy` / 放行 Apollo / 观测生命周期） |

---

## 四、已设计的 CH5（`CH5_OPUSH`）集成方案与工程避坑清单（暂缓实施）

> 本节为**集成前设计草案**，将待与 UMS 反编译结论合并后再最终落地编码（原计划目标版本 `0.1.2` → `0.1.3` / `versionCode=4`）。

### 4.1 架构与开关设计
- **配置开关（`VerifierConfig.java`，全部默认 `false`）**：
  - `KEY_OPUSH_OBSERVE = "opush_hook_observe"`：纯只读观测 OPush 注册、全通道下行 PUBLISH、解密信封、DataMessage/Notification、跳过/拒绝原因及 LiquidTasks；**不修改 OPush 任何行为**。
  - `KEY_OPUSH_DECRYPT_NON_CH1 = "opush_decrypt_non_ch1"`：实验性开关；仅在内存中暂存当前会话 AES key，尝试只读解密 `channelId != 1` 的 PUBLISH 帧以探测隐藏通道。
- **跨进程授权与作用域**：
  - `META-INF/xposed/scope.list` 增加 `com.coloros.mcs`
  - `AndroidManifest.xml` 的 `<queries>` 增加 `com.coloros.mcs`（可选 `com.heytap.mcs`）
  - `ControlProvider.isAuthorized()` 放行 `com.coloros.mcs`
- **数据模型（`RegistryStore.java`）**：
  - 新增 `OPUSH_PKG = "com.coloros.mcs"`、`CH5_OPUSH = "CH5_OPUSH"`。
  - 新增 `reportOpushEvent` 方法（鉴权来源仍为 `com.coloros.mcs`，但允许携带真实三方业务包名 `targetPkg`，使美团/饿了么/滴滴等三方 App 的 OPush 注册与下行次数各自成卡展示）。
  - `AppRecord` 向后兼容扩展 OPush 计数与脱敏 `RegId` 摘要；UI 筛选栏增加 `CH5·OPush` 标签。
- **新增 Xposed 模块**：
  - `OPushDexKitResolver.java`（独立缓存 `miums_verifier_opush_dexkit_v1`）
  - `OPushHooks.java`（纯 Java 轻量 Protobuf wire parser + 纯观察 Hook）

### 4.2 候选 OPush DexKit 2.3.1 匹配目标表（14 项）
> **关于 `StringConcatFactory` 陷阱**：Java 17 下 `"PUBLISH_TYPE_" + x`、`"PUSH_PROTO_" + x` 等拼接经 `invokedynamic` 生成，运行时常量池未必有独立字面量；DexKit 锚点应优先选取**纯字面量字符串**。

| 目标 Key | 目标类 / 方法签名 | 推荐 DexKit 字符串 / 签名锚点 | 观测目的 |
| --- | --- | --- | --- |
| `read_publish` | `McsDownlinkCodec.readPublish(InputStream, int)` | `"PUBLISH_HEADER_FLAGS"`, `"PUBLISH_LENGTH"`, `"PUBLISH_PAYLOAD_LIMIT"` | 在 `channelId != 1` 丢弃前捕获所有下行帧 |
| `session_aes` | `SessionCrypto.aes(int, byte[], byte[], byte[])` | `"AES/CBC/PKCS5Padding"`, `"AES"`（`paramCount=4`, `returnType="byte[]"`） | 仅内存捕获会话 key（严禁输出/落盘），供实验性试解非 1 通道 |
| `session_decrypt` | `SessionCrypto.decrypt(byte[], byte[], byte[])` | 同类中 `paramTypes("byte[]","byte[]","byte[]")`, `returnType="byte[]"` | 辅助确认解密调用与长度 |
| `receive_encrypted` | `CnNotificationReceipt.receive(Context, byte[], byte[], int)` | 调用 `session_decrypt` 与 `receive_plaintext` 且 `paramCount=4` | 获取当前 `key` 与 `cursor` 关联 |
| `receive_plaintext` | `CnNotificationReceipt.receivePlaintext(Context, byte[], int)` | `"NOTIFICATION_EMPTY_OR_CURSOR"`, `"NOTIFICATION_BATCH_CONFLICT"`, `"NOTIFICATION_SEQUENCE_RANGE"` | 在 `Arrays.fill(plaintext, 0)` 前抓取解密明文 |
| `envelope_decode` | `McsPushEnvelope.decode(byte[])` | `"BROADCAST_NOTIFICATION"`, `"BROADCAST_PUSH"`, `"INSTANT_PUSH"`, `"DUPLICATE_PUSH"`（或先定位类再匹配 `decode(byte[])`） | 用轻量 wire parser 全量解析 `field 1/2/3/4` 及未知字段 |
| `data_decode` | `McsDataMessage.decode(byte[])` | `"DATA_PROTO_DUPLICATE"`, `"DATA_PROTO_REQUIRED_FIELD"`, `"DATA_ROUTING_UNSUPPORTED"`, `"DATA_KEEP_ALIVE"` | 在清零 `field 22/23`（`specialPayload`）前抓取原始 protobuf 字段 |
| `notif_decode` | `McsNotificationMessage.decode(byte[])` | `"NOTIFICATION_DUPLICATE"`, `"NOTIFICATION_REQUIRED_FIELD"`, `"NOTIFICATION_CLICK_TYPE"` | 提取通知分类、channelId、actionParameters 等完整元数据 |
| `reg_parse` | `AppRegistrationResponse.parse(int, String)` | `"registrationId"`, `"data"`, `paramTypes("int","java.lang.String")` | 捕获云端真实返回的 `RegId`（脱敏记录） |
| `reg_callback` | `SdkRegistrationCallback.deliverFromService(Context, Bundle)` | `"ENCODE_CALLBACK"`, `"START_CALLBACK"`, `"CALLBACK_DISPATCHED"` | 捕获三方 App 完成 OPush 注册回调 |
| `record_push_rejected` | `ServiceEventLog.recordPushRejected(Context, String, int, int, String)` | `"PUSH_MESSAGE_REJECTED"`, `"REJECT_MESSAGE"` | 记录本地校验拒绝原因 |
| `record_push_skipped` | `ServiceEventLog.recordPushSkipped(Context, int, String, String)` | `"PUSH_MESSAGE_SKIPPED"`, `"SKIP_MESSAGE"` | 记录 `UNSUPPORTED_TYPE_*` / `VERSION_NOT_SUPPORTED` |
| `record_envelope_skipped` | `ServiceEventLog.recordEnvelopeSkipped(Context, Set)` | `"PUSH_ENVELOPE_SKIPPED"` | 记录被跳过的信封变体 |
| `record_target_unavailable` | `ServiceEventLog.recordTargetUnavailable(Context, String, int)` | `"PUSH_TARGET_UNAVAILABLE"`, `"TARGET_MISSING"` | 记录目标包未安装（如系统服务缺失）导致跳过 |
| *（可选第 15 项）* `liquid_update` | `LiquidTasks.update(...)`（11 参数） | `"LIQUID_FIELD"`, `"mcs_live_updates"`（类中 `paramCount=11`） | 观测下载实时任务通道 |

### 4.3 4 个关键工程坑与安全约束
1. **`AmapDexKitResolver.loadType()` 不支持数组类型**：DexKit 对 `byte[]` 返回 `"byte[]"`，而现有 `Class.forName("byte[]", false, cl)` 会抛 `ClassNotFoundException`。必须在 `AmapDexKitResolver.loadType()` 或 `OPushDexKitResolver` 中处理数组类型（如 `"byte[]"` → `byte[].class`，或通用 `[]` → JVM 描述符 `[B` / `[L...;`）。
2. **OPush 激进清零内存**：`Publish.close()`、`Push.close()`、`McsDataMessage.close()`、`CnNotificationReceipt.receive` 的 `finally` 块以及 `McsDataMessage` 的 `case 22, 23` 都会执行 `Arrays.fill(..., (byte) 0)`。Hook 必须在 `before` 或返回前立即拷贝/解析字节，不能异步引用原数组。
3. **敏感信息与密钥隔离**：
   - `registrationId` 严禁原样落盘/导出，仅保留脱敏格式（例如前 6 位 + `...` + 后 4 位 + 总长度）。
   - AES 会话密钥仅允许在进程内内存中临时使用，**严禁写入日志、Bundle、SharedPreferences、UI 或 MD 报告**。
4. **注意 `StringConcatFactory` 与 Lambda 拆分**：例如 `GenericAppRegistration.registerAndCallback` 内部逻辑在 Lambda 中，`SdkRegistrationCallback.deliverFromService` 真正逻辑在 `"callback-service-delivery"` 线程 Lambda 中；匹配字符串锚点时需确认字符串所在的是外层方法还是编译生成的 `lambda$...` 合成方法（上述 `reg_callback` 若锚点落在 Lambda，则应先定位类再按签名匹配 `deliverFromService`）。

---

## 五、下一步：与另一会话 UMS 反编译结论的对齐清单

为避免重复造轮子，在动手修改 `MiUmsVerifier` 代码之前，请对照你已有的 UMS 反编译结论确认以下 5 点：

1. **真实下发通道归属**：云侧流体云业务（外卖/打车/航旅/高铁等）究竟是通过 **OPush `com.coloros.mcs`** 下发给 UMS/sceneservice，还是走了独立的长连接 / 系统服务通道？
2. **端侧注册与绑定协议**：三方 App 与 `com.oplus.pantanal.ums` / `com.coloros.sceneservice` / `com.oplus.metis` 之间，除了已验证的 CH2（`IntelligentIntent`）和 CH4（`sharedDataCentre`）外，还存在哪些 `ContentProvider` / AIDL / 广播 / `RegId` 上报契约？
3. **MCS 载荷具体格式**：如果确实经过 `com.coloros.mcs`，流体云 payload 具体落在哪个 `channelId`、哪个 `IPushMessageList` oneof 变体、哪个 `push.type`、以及是否使用了 `McsDataMessage` 的字段 `22` / `23` 或 `15`（routing）？
4. **伪装与剥离范围**：在类原生 ROM 上，除了 `OPush` 的 `device.conf` 属性与 `com.coloros.mcs` 外，还需由 `MiUmsVerifier` 模拟/接管哪些包名、Authority 或 Binder 服务，才能真正替代 `OHealthBridge` 中的信息获取模块？
5. **版本与签名策略**：后续交付 `MiUmsVerifier-v0.1.3.apk` 时，是否有原 `verifier-debug.keystore` 用于覆盖安装，还是直接换新测试签名（卸载重装）？

---

## 附注：v0.1.3 落地与 5 项对齐结论（更新）

上述第 5 节的 5 项待对齐问题已完成与 `apk1` / `apk2` 源码及 `OPush-1.0.15.apk` 字节码的对齐，**`CH5_OPUSH` 只读观测层现已落地于本仓库 `v0.1.3` (`versionCode=4`)**：
- `com.oplus.pantanal.ums` 的 `PushService` 仅是 `HLog.PushService` 远程日志收集；**`com.coloros.sceneservice` 才是唯一云侧流体云 OPush 接收端**。
- `OPushDexKitResolver.java` 已修正报告草案中的 5 处 DexKit 常量池/Lambda 锚点差异，并通过 `receive_encrypted` 调用链限定类消歧 `SessionCrypto.decrypt`；静态字节码交叉校验达 `16/16` 唯一匹配。
- `ProtoWireInspector.java` 已完成主机侧 JVM 单元测试，支持 5 类 `SceneService` 云侧 JSON 协议识别与 `registrationId` 强制脱敏。
- 完整总结请见 [`RESEARCH_SUMMARY.md`](RESEARCH_SUMMARY.md)。
