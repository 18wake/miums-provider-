package dev.miums.verifier.xposed;

import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import dalvik.system.InMemoryDexClassLoader;
import dev.miums.verifier.model.VerifierConfig;
import dev.miums.verifier.provider.ControlProvider;
import dev.miums.verifier.provider.IntelligentIntentProvider;
import io.github.libxposed.api.XposedInterface;

/**
 * Dual-mode Amap hooks driven exclusively by DexKit-resolved targets.
 * Config is refreshed from ControlProvider with a 2s TTL cache.
 * All IPC telemetry is dispatched on a background single-thread executor.
 */
final class AmapHooks {

    private static final long CONFIG_TTL_MS = 2000L;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean NAVI_OBSERVER_REGISTERED = new AtomicBoolean(false);
    private static final Set<Class<?>> HOOKED_NAVI_RECEIVERS =
            Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>());
    private static final ExecutorService TELEMETRY_EXEC = Executors.newSingleThreadExecutor();

    private static volatile Context sAppCtx;
    private static volatile VerifierConfig sCachedConfig = VerifierConfig.disabled();
    private static volatile long sLastConfigFetchMs = 0L;
    private static volatile Method sNaviMgrGetInstance;
    private static volatile Method sNaviMgrRegister;
    private static volatile long sLastNaviMetricsSentMs = 0L;
    private static volatile int sLastNaviRemainDist = -1;
    private static volatile int sLastNaviRemainTime = -1;
    private static volatile long sLastLaneInfoSentMs = 0L;

    private AmapHooks() {
    }

    static VerifierConfig fetchConfig(Context ctx) {
        if (ctx == null) {
            return VerifierConfig.disabled();
        }
        try {
            Bundle b = ctx.getContentResolver().call(ControlProvider.URI, ControlProvider.METHOD_GET_CONFIG, null, null);
            if (b != null && b.getBoolean("ok", false)) {
                VerifierConfig cfg = VerifierConfig.fromBundle(b);
                sCachedConfig = cfg;
                sLastConfigFetchMs = SystemClock.elapsedRealtime();
                return cfg;
            }
        } catch (Throwable t) {
            Xp.log("getConfig failed: " + t.getClass().getSimpleName());
        }
        return VerifierConfig.disabled();
    }

    static VerifierConfig currentConfig() {
        long now = SystemClock.elapsedRealtime();
        if (now - sLastConfigFetchMs < CONFIG_TTL_MS) {
            return sCachedConfig;
        }
        sLastConfigFetchMs = now;
        Context ctx = sAppCtx;
        if (ctx != null) {
            // Refresh asynchronously to avoid stalling Amap's main/AJX thread
            TELEMETRY_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    fetchConfig(ctx);
                }
            });
        }
        return sCachedConfig;
    }

    static void reportHeartbeatAsync(final Context ctx, final String processName, final String mode,
                                     final String dexKitStatus, final String targetsJson) {
        final String amapVer = getAmapVersion(ctx);
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("pkg", dev.miums.verifier.model.RegistryStore.AMAP_PKG);
                    extras.putString("processName", processName);
                    extras.putString("appVersion", amapVer);
                    extras.putString("amapVersion", amapVer);
                    extras.putString("mode", mode);
                    extras.putString("dexKitStatus", dexKitStatus);
                    extras.putString("targetsJson", targetsJson == null ? "{}" : targetsJson);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_HEARTBEAT, null, extras);
                } catch (Throwable t) {
                    Xp.log("heartbeat report failed: " + t.getClass().getSimpleName());
                }
            }
        });
    }

    static void reportEventAsync(final String method, final String tag,
                                 final String summary, final String rawPayload) {
        final Context ctx = sAppCtx;
        if (ctx == null) {
            return;
        }
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("pkg", dev.miums.verifier.model.RegistryStore.AMAP_PKG);
                    extras.putString("method", method);
                    extras.putString("tag", tag);
                    extras.putString("summary", summary);
                    extras.putString("rawPayload", rawPayload);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_EVENT, null, extras);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    static void reportAmapFeedAsync(final String action, final int bizType,
                                    final int dataType, final String dataJson) {
        final Context ctx = sAppCtx;
        if (ctx == null || action == null || action.isEmpty()) {
            return;
        }
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("action", action);
                    extras.putInt("bizType", bizType);
                    extras.putInt("dataType", dataType);
                    extras.putString("dataJson", dataJson == null ? "" : dataJson);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_AMAP_FEED, null, extras);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    static void install(final Context appCtx, final ClassLoader cl,
                        final XposedInterface xp, final String processName,
                        final VerifierConfig initialCfg) {
        sAppCtx = appCtx;
        sCachedConfig = initialCfg;
        sLastConfigFetchMs = SystemClock.elapsedRealtime();

        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }

        // Run DexKit resolution and hook installation off the critical attachBaseContext return path
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    AmapDexKitResolver.Result res = AmapDexKitResolver.resolve(appCtx, xp);
                    int hooked = installResolvedHooks(appCtx, cl, res);
                    String mode = "LSP_ACTIVE (" + hooked + " hooks)";
                    reportHeartbeatAsync(appCtx, processName, mode, res.status, res.toSummaryJson());
                    Xp.log("AmapHooks installed: " + mode + " dexkit=" + res.status);
                } catch (Throwable t) {
                    Xp.warn("AmapHooks install failed", t);
                    reportHeartbeatAsync(appCtx, processName, "INSTALL_ERROR",
                            t.getClass().getSimpleName() + ": " + t.getMessage(), "{}");
                }
            }
        });
    }

    private static int installResolvedHooks(final Context appCtx, ClassLoader cl, AmapDexKitResolver.Result res) {
        int hooked = 0;

        // 0. NaviManager route metrics targets (DexKit resolved; graceful degradation if missed)
        sNaviMgrGetInstance = AmapDexKitResolver.loadMethod(cl, res.targets.get("navi_manager_get_instance"));
        sNaviMgrRegister = AmapDexKitResolver.loadMethod(cl, res.targets.get("navi_manager_register"));
        if (sNaviMgrRegister != null) {
            if (Xp.hookExecutable(sNaviMgrRegister, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    if (chain.getArgs().isEmpty()) {
                        return PROCEED;
                    }
                    Object receiver = chain.getArg(0);
                    if (receiver == null) {
                        return PROCEED;
                    }
                    Class<?> rc = receiver.getClass();
                    if (HOOKED_NAVI_RECEIVERS.add(rc)) {
                        try {
                            Method onEvent = rc.getDeclaredMethod("onNaviEvent", String.class);
                            Xp.hookExecutable(onEvent, new Xp.MethodHook() {
                                @Override
                                protected Object before(XposedInterface.Chain evChain) {
                                    VerifierConfig cfg = currentConfig();
                                    if (cfg.anyAmapHookEnabled() && !evChain.getArgs().isEmpty()) {
                                        Object raw = evChain.getArg(0);
                                        if (raw instanceof String) {
                                            handleNaviEventJson((String) raw);
                                        }
                                    }
                                    return PROCEED;
                                }
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                    return PROCEED;
                }
            })) {
                hooked++;
            }
        }

        // 1. wearable_are_enabled: Observe + Unlock Driving (111)
        Method mAreEnabled = AmapDexKitResolver.loadMethod(cl, res.targets.get("wearable_are_enabled"));
        if (mAreEnabled != null) {
            if (Xp.hookExecutable(mAreEnabled, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    Object ret = cfg.unlockDriveTraffic ? Boolean.TRUE : result;
                    if (cfg.hookObserve) {
                        reportEventAsync("areActivitiesEnabled", "111",
                                "orig=" + result + " -> ret=" + ret, "");
                    }
                    return ret;
                }
            })) {
                hooked++;
            }
        }

        // 2. Wearable AJX observe & Feed v1 forwarding methods
        hooked += hookWearableObserve(cl, res, "wearable_biz_begin", "bizBegin", 0, -1);
        hooked += hookWearableObserve(cl, res, "wearable_biz_begin_data", "bizBeginWithData", 0, 1);
        hooked += hookWearableObserve(cl, res, "wearable_send_msg", "sendMessage", 0, 1);
        hooked += hookWearableObserve(cl, res, "wearable_send_msg_sid", "sendMessageWithSessionId", -1, 1);
        hooked += hookWearableObserve(cl, res, "wearable_biz_end", "bizEnd", 0, -1);
        hooked += hookWearableObserve(cl, res, "wearable_biz_end_sid", "bizEndWithSessionId", -1, 0);
        hooked += hookWearableSendNotify(cl, res, "wearable_send_notify", "sendNotify");
        hooked += hookWearableObserve(cl, res, "wearable_service_send_msg", "WearableService.sendMessage", 0, 1);
        hooked += hookWearableSendNotify(cl, res, "wearable_service_send_notify", "WearableService.sendNotify");
        hooked += hookWearableObserve(cl, res, "wearable_service_biz_end", "WearableService.bizEnd", 0, -1);
        hooked += hookRouteNotification(cl, res);

        Method mSendLock = AmapDexKitResolver.loadMethod(cl, res.targets.get("wearable_send_lock"));
        if (mSendLock != null) {
            if (Xp.hookExecutable(mSendLock, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    VerifierConfig cfg = currentConfig();
                    int bizType = toIntArg(chain, 0, -1);
                    int dataType = toIntArg(chain, 1, -1);
                    Object rawData = chain.getArgs().size() > 2 ? chain.getArg(2) : null;
                    String data = rawData == null ? "" : String.valueOf(rawData);
                    if (cfg.hookObserve) {
                        reportEventAsync("sendLockScreenMessage", String.valueOf(bizType),
                                "biz=" + bizType + " dataType=" + dataType + " len=" + data.length(), data);
                    }
                    if (cfg.anyAmapHookEnabled() && bizType == 111) {
                        ensureNaviObserverRegistered();
                        if (dataType == 1 || dataType == 4 || dataType == 5) {
                            if (!data.isEmpty()) {
                                reportAmapFeedAsync("lockScreen", 111, dataType, data);
                            }
                        } else if (dataType == 2) {
                            long now = SystemClock.elapsedRealtime();
                            if (now - sLastLaneInfoSentMs >= 3000L) {
                                sLastLaneInfoSentMs = now;
                                reportAmapFeedAsync("lockScreen", 111, 2, data.isEmpty() ? "{}" : data);
                            }
                        } else if (dataType == 6) {
                            reportAmapFeedAsync("lockScreen", 111, 6, data.isEmpty() ? "{}" : data);
                        }
                    }
                    return PROCEED;
                }
            })) {
                hooked++;
            }
        }

        // 3. traffic_is_support: Observe + Unlock TrafficLight (112)
        Method mTrafficSupport = AmapDexKitResolver.loadMethod(cl, res.targets.get("traffic_is_support"));
        if (mTrafficSupport != null) {
            if (Xp.hookExecutable(mTrafficSupport, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.unlockDriveTraffic) {
                        if (cfg.hookObserve) {
                            reportEventAsync("TrafficLight.isSupport", "112", "放行开关未开，走原生品牌检查", "");
                        }
                        return PROCEED;
                    }
                    Object self = chain.getThisObject();
                    Object callback = chain.getArgs().size() >= 2 ? chain.getArg(1) : null;
                    ContentProviderClient client = getOrAcquireClient(appCtx, self);
                    boolean ok = client != null;
                    if (invokeBoolCallback(callback, ok)) {
                        if (cfg.hookObserve) {
                            reportEventAsync("TrafficLight.isSupport", "112",
                                    "已旁路品牌检查 -> callback(" + ok + ")", "");
                        }
                        return null;
                    }
                    return PROCEED;
                }
            })) {
                hooked++;
            }
        }

        // 4. Observe other OPPO devices isSupport
        hooked += hookDeviceSupportObserve(cl, res, "oppo_drive_is_support", "OppoDriveLiveView.isSupport", "111");
        hooked += hookDeviceSupportObserve(cl, res, "oppo_template_is_support", "OppoTemplate.isSupport", "10200");
        hooked += hookDeviceSupportObserve(cl, res, "oppo_foot_ride_is_support", "OppoFootRide.isSupport", "101/102");
        hooked += hookDeviceSupportObserve(cl, res, "oppo_taxi_is_support", "OppoTaxi.isSupport", "202");

        // 5. TripCloudUtils int & String helpers
        Method mCloudInt = AmapDexKitResolver.loadMethod(cl, res.targets.get("trip_cloud_int"));
        if (mCloudInt != null) {
            if (Xp.hookExecutable(mCloudInt, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (chain.getArgs().size() < 3) {
                        return result;
                    }
                    String mod = String.valueOf(chain.getArg(1));
                    String key = String.valueOf(chain.getArg(2));
                    Integer override = resolveCloudOverrideInt(cfg, mod, key);
                    if (override != null) {
                        if (cfg.hookObserve) {
                            reportEventAsync("TripCloudUtils.int", mod + "." + key,
                                    "orig=" + result + " -> " + override, "");
                        }
                        return override;
                    }
                    return result;
                }
            })) {
                hooked++;
            }
        }

        Method mCloudStr = AmapDexKitResolver.loadMethod(cl, res.targets.get("trip_cloud_str"));
        if (mCloudStr != null) {
            if (Xp.hookExecutable(mCloudStr, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (chain.getArgs().size() < 3) {
                        return result;
                    }
                    String mod = String.valueOf(chain.getArg(1));
                    String key = String.valueOf(chain.getArg(2));
                    Integer override = resolveCloudOverrideInt(cfg, mod, key);
                    if (override != null) {
                        String val = String.valueOf(override);
                        if (cfg.hookObserve) {
                            reportEventAsync("TripCloudUtils.str", mod + "." + key,
                                    "orig=" + result + " -> " + val, "");
                        }
                        return val;
                    }
                    return result;
                }
            })) {
                hooked++;
            }
        }

        // 6. OPPOSharedStorageDevice.b() (oppo_taxi_process cloud config JSON)
        Method mTaxiCfg = AmapDexKitResolver.loadMethod(cl, res.targets.get("oppo_taxi_cloud_cfg"));
        if (mTaxiCfg != null) {
            if (Xp.hookExecutable(mTaxiCfg, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.unlockFootRideTaxi) {
                        return result;
                    }
                    JSONObject obj = result instanceof JSONObject ? (JSONObject) result : null;
                    if (obj != null && obj.optInt("switch", 0) == 1) {
                        return obj;
                    }
                    try {
                        JSONObject forced = obj != null ? new JSONObject(obj.toString()) : new JSONObject();
                        forced.put("switch", 1);
                        if (cfg.hookObserve) {
                            reportEventAsync("OppoTaxi.cloudCfg", "oppo_taxi_process",
                                    "orig=" + obj + " -> switch=1", forced.toString());
                        }
                        return forced;
                    } catch (Throwable ignored) {
                        return result;
                    }
                }
            })) {
                hooked++;
            }
        }

        // 7. Experimental: AjxModuleOs constructor brand="OPPO"
        Class<?> ajxOsCls = AmapDexKitResolver.loadClass(cl, res.targets.get("ajx_os_cls"));
        if (ajxOsCls != null) {
            hooked += Xp.hookAllConstructors(ajxOsCls, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.unlockAjxBrand) {
                        return result;
                    }
                    Object self = chain.getThisObject();
                    if (self != null && setBrandField(self, "OPPO")) {
                        if (cfg.hookObserve) {
                            reportEventAsync("AjxModuleOs.<init>", "brand", "已将 os.brand 设为 OPPO", "");
                        }
                    }
                    return result;
                }
            });
        }

        return hooked;
    }

    private static int hookWearableObserve(ClassLoader cl, AmapDexKitResolver.Result res,
                                            final String key, final String label,
                                            final int bizArgIdx, final int dataArgIdx) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                VerifierConfig cfg = currentConfig();
                int bizType = bizArgIdx >= 0 ? toIntArg(chain, bizArgIdx, -1) : -1;
                String biz = (bizArgIdx >= 0 && bizArgIdx < chain.getArgs().size())
                        ? String.valueOf(chain.getArg(bizArgIdx)) : "";
                String data = (dataArgIdx >= 0 && dataArgIdx < chain.getArgs().size()
                        && chain.getArg(dataArgIdx) != null)
                        ? String.valueOf(chain.getArg(dataArgIdx)) : "";
                if (cfg.hookObserve) {
                    String sum = (biz.isEmpty() ? "" : "biz=" + biz + " ")
                            + (data.isEmpty() ? "" : "len=" + data.length());
                    reportEventAsync(label, biz.isEmpty() ? label : biz, sum.trim(), data);
                }
                if (cfg.anyAmapHookEnabled()) {
                    if ("wearable_biz_begin".equals(key)) {
                        if (bizType == 111) {
                            ensureNaviObserverRegistered();
                        }
                    } else if ("wearable_biz_begin_data".equals(key)
                            || "wearable_send_msg".equals(key)
                            || "wearable_service_send_msg".equals(key)) {
                        if (bizType == 103 && !data.isEmpty()) {
                            reportAmapFeedAsync("transit", 103, 0, data);
                        } else if (bizType == 111) {
                            ensureNaviObserverRegistered();
                        }
                    } else if ("wearable_biz_end".equals(key)
                            || "wearable_service_biz_end".equals(key)) {
                        if (bizType == 111) {
                            sLastNaviMetricsSentMs = 0L;
                            sLastNaviRemainDist = -1;
                            sLastNaviRemainTime = -1;
                            sLastLaneInfoSentMs = 0L;
                            reportAmapFeedAsync("bizEnd", 111, 0, "");
                        } else if (bizType == 101 || bizType == 102 || bizType == 103
                                || bizType == 201 || bizType == 202) {
                            reportAmapFeedAsync("bizEnd", bizType, 0, "");
                        }
                    }
                }
                return PROCEED;
            }
        }) ? 1 : 0;
    }

    private static int hookWearableSendNotify(ClassLoader cl, AmapDexKitResolver.Result res,
                                              final String key, final String label) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                VerifierConfig cfg = currentConfig();
                int bizType = toIntArg(chain, 0, -1);
                String title = (chain.getArgs().size() > 1 && chain.getArg(1) != null)
                        ? String.valueOf(chain.getArg(1)) : "";
                String content = (chain.getArgs().size() > 2 && chain.getArg(2) != null)
                        ? String.valueOf(chain.getArg(2)) : "";
                if (cfg.hookObserve) {
                    reportEventAsync(label, String.valueOf(bizType),
                            "biz=" + bizType + " title=" + title, content);
                }
                if (cfg.anyAmapHookEnabled() && bizType == 103
                        && (!title.isEmpty() || !content.isEmpty())) {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("title", title);
                        payload.put("content", content);
                        reportAmapFeedAsync("transitNotify", 103, 0, payload.toString());
                    } catch (Throwable ignored) {
                    }
                }
                return PROCEED;
            }
        }) ? 1 : 0;
    }

    private static int hookRouteNotification(ClassLoader cl, AmapDexKitResolver.Result res) {
        int count = 0;
        Method mNotify = AmapDexKitResolver.loadMethod(cl, res.targets.get("route_notif_notify"));
        if (mNotify != null) {
            if (Xp.hookExecutable(mNotify, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.hookObserve && !cfg.anyAmapHookEnabled()) {
                        return PROCEED;
                    }
                    if (chain.getArgs().isEmpty()) {
                        return PROCEED;
                    }
                    Object notice = chain.getArg(0);
                    if (notice == null) {
                        return PROCEED;
                    }
                    try {
                        Class<?> cls = notice.getClass();
                        Object typeObj = cls.getMethod("getType").invoke(notice);
                        int type = typeObj instanceof Number ? ((Number) typeObj).intValue() : -1;
                        Object titleObj = cls.getMethod("getTitle").invoke(notice);
                        Object contentObj = cls.getMethod("getContent").invoke(notice);
                        String title = titleObj == null ? "" : String.valueOf(titleObj);
                        String content = contentObj == null ? "" : String.valueOf(contentObj);
                        if (cfg.hookObserve) {
                            reportEventAsync("RouteNotification.notify", "type=" + type,
                                    title + " | " + content, "");
                        }
                        if (cfg.anyAmapHookEnabled()) {
                            if (type == 1) {
                                JSONObject payload = new JSONObject();
                                payload.put("routeType", 1);
                                payload.put("title", title);
                                payload.put("content", content);
                                reportAmapFeedAsync("transitNotice", 103, 1, payload.toString());
                            } else if (type == 2 || type == 3) {
                                reportAmapFeedAsync("transitNoticeYield", 103, type, "");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return PROCEED;
                }
            })) {
                count++;
            }
        }
        Method mCancel = AmapDexKitResolver.loadMethod(cl, res.targets.get("route_notif_cancel"));
        if (mCancel != null) {
            if (Xp.hookExecutable(mCancel, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    VerifierConfig cfg = currentConfig();
                    int type = toIntArg(chain, 0, -1);
                    if (cfg.hookObserve) {
                        reportEventAsync("RouteNotification.cancel", "type=" + type,
                                "cancel type=" + type, "");
                    }
                    if (cfg.anyAmapHookEnabled() && type == 1) {
                        reportAmapFeedAsync("transitNoticeCancel", 103, 1, "");
                    }
                    return PROCEED;
                }
            })) {
                count++;
            }
        }
        return count;
    }

    private static int hookDeviceSupportObserve(ClassLoader cl, AmapDexKitResolver.Result res,
                                                String key, final String label, final String tag) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (currentConfig().hookObserve) {
                    reportEventAsync(label, tag, "触发 isSupport 检查", "");
                }
                return PROCEED;
            }
        }) ? 1 : 0;
    }

    private static Integer resolveCloudOverrideInt(VerifierConfig cfg, String mod, String key) {
        if (cfg.unlockDriveTraffic) {
            if ("DriveLiveView".equals(mod) && "drive_liveview_switch".equals(key)) {
                return 1;
            }
            if ("external_traffic_light".equals(mod) && ("oppo_switch".equals(key) || "switch".equals(key))) {
                return 1;
            }
        }
        if (cfg.unlockFootRideTaxi) {
            if ("foot_ride_config".equals(mod) && "oppo_foot_ride".equals(key)) {
                return 1;
            }
        }
        return null;
    }

    private static ContentProviderClient getOrAcquireClient(Context appCtx, Object self) {
        if (self == null) {
            return null;
        }
        Field clientField = null;
        for (Class<?> k = self.getClass(); k != null; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (ContentProviderClient.class.equals(f.getType())) {
                    f.setAccessible(true);
                    clientField = f;
                    break;
                }
            }
            if (clientField != null) {
                break;
            }
        }
        if (clientField == null) {
            return null;
        }
        try {
            Object existing = clientField.get(self);
            if (existing instanceof ContentProviderClient) {
                return (ContentProviderClient) existing;
            }
            ContentProviderClient acquired = appCtx.getContentResolver()
                    .acquireUnstableContentProviderClient(IntelligentIntentProvider.AUTHORITY);
            if (acquired != null) {
                clientField.set(self, acquired);
            }
            return acquired;
        } catch (Throwable t) {
            Xp.warn("getOrAcquireClient failed", t);
            return null;
        }
    }

    private static boolean invokeBoolCallback(Object callback, boolean value) {
        if (callback == null) {
            return false;
        }
        for (Class<?> k = callback.getClass(); k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 1 && pt[0] == boolean.class && m.getReturnType() == void.class) {
                    try {
                        m.setAccessible(true);
                        m.invoke(callback, value);
                        return true;
                    } catch (Throwable t) {
                        Xp.warn("invokeBoolCallback failed", t);
                        return false;
                    }
                }
            }
        }
        return false;
    }

    private static boolean setBrandField(Object obj, String value) {
        for (Class<?> k = obj.getClass(); k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField("brand");
                if (String.class.equals(f.getType())) {
                    f.setAccessible(true);
                    f.set(obj, value);
                    return true;
                }
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    private static void ensureNaviObserverRegistered() {
        final Method getInst = sNaviMgrGetInstance;
        final Method reg = sNaviMgrRegister;
        if (getInst == null || reg == null || !NAVI_OBSERVER_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?>[] paramTypes = reg.getParameterTypes();
                    if (paramTypes.length != 1) {
                        NAVI_OBSERVER_REGISTERED.set(false);
                        return;
                    }
                    Class<?> receiverBase = paramTypes[0];
                    byte[] dex = Base64.decode(AmapNaviObserverDex.DATA, Base64.DEFAULT);
                    ClassLoader loader = new InMemoryDexClassLoader(
                            ByteBuffer.wrap(dex), receiverBase.getClassLoader());
                    Class<?> observerCls = loader.loadClass("dev.miums.verifier.amap.NaviMetricsObserver");
                    Consumer<String> sink = new Consumer<String>() {
                        @Override
                        public void accept(String event) {
                            VerifierConfig cfg = currentConfig();
                            if (cfg.anyAmapHookEnabled()) {
                                handleNaviEventJson(event);
                            }
                        }
                    };
                    Object observer = observerCls.getConstructor(Consumer.class).newInstance(sink);
                    Object mgr = getInst.invoke(null);
                    if (mgr != null) {
                        reg.invoke(mgr, observer);
                        Xp.log("AmapHooks: NaviMetricsObserver registered");
                    } else {
                        NAVI_OBSERVER_REGISTERED.set(false);
                    }
                } catch (Throwable t) {
                    NAVI_OBSERVER_REGISTERED.set(false);
                    Xp.log("AmapHooks: NaviMetricsObserver failed: " + t.getClass().getSimpleName());
                }
            }
        });
    }

    private static void handleNaviEventJson(String event) {
        if (event == null || event.length() > 65536 || !event.contains("\"routeRemainDist\"")) {
            return;
        }
        try {
            JSONObject root = new JSONObject(event);
            if (root.optInt("eventType", -1) != 1) {
                return;
            }
            int total = root.optInt("routeTotalDist", -1);
            int remain = root.optInt("routeRemainDist", -1);
            int time = root.optInt("routeRemainTime", -1);
            if (remain < 0 || time < 0) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            boolean changed = (remain != sLastNaviRemainDist || time != sLastNaviRemainTime);
            long elapsed = now - sLastNaviMetricsSentMs;
            if (sLastNaviMetricsSentMs != 0L && (elapsed < 2000L || (!changed && elapsed < 10000L))) {
                return;
            }
            sLastNaviMetricsSentMs = now;
            sLastNaviRemainDist = remain;
            sLastNaviRemainTime = time;
            JSONObject compact = new JSONObject();
            compact.put("routeTotalDist", total);
            compact.put("routeRemainDist", remain);
            compact.put("routeRemainTime", time);
            reportAmapFeedAsync("naviMetrics", 111, 1, compact.toString());
        } catch (Throwable ignored) {
        }
    }

    private static int toIntArg(XposedInterface.Chain chain, int index, int fallback) {
        if (chain == null || index < 0 || index >= chain.getArgs().size()) {
            return fallback;
        }
        Object arg = chain.getArg(index);
        if (arg instanceof Number) {
            return ((Number) arg).intValue();
        }
        return fallback;
    }

    private static String getAmapVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
