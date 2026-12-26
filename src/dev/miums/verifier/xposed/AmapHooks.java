package dev.miums.verifier.xposed;

import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private static final ExecutorService TELEMETRY_EXEC = Executors.newSingleThreadExecutor();

    private static volatile Context sAppCtx;
    private static volatile VerifierConfig sCachedConfig = VerifierConfig.disabled();
    private static volatile long sLastConfigFetchMs = 0L;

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

        // 2. Wearable AJX observe methods
        hooked += hookWearableObserve(cl, res, "wearable_biz_begin", "bizBegin", 0, -1);
        hooked += hookWearableObserve(cl, res, "wearable_biz_begin_data", "bizBeginWithData", 0, 1);
        hooked += hookWearableObserve(cl, res, "wearable_send_msg", "sendMessage", 0, 1);
        hooked += hookWearableObserve(cl, res, "wearable_send_msg_sid", "sendMessageWithSessionId", -1, 1);
        hooked += hookWearableObserve(cl, res, "wearable_biz_end", "bizEnd", 0, -1);
        hooked += hookWearableObserve(cl, res, "wearable_biz_end_sid", "bizEndWithSessionId", -1, 0);

        Method mSendLock = AmapDexKitResolver.loadMethod(cl, res.targets.get("wearable_send_lock"));
        if (mSendLock != null) {
            if (Xp.hookExecutable(mSendLock, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    VerifierConfig cfg = currentConfig();
                    if (cfg.hookObserve) {
                        Object biz = chain.getArg(0);
                        Object dt = chain.getArg(1);
                        String data = String.valueOf(chain.getArg(2));
                        reportEventAsync("sendLockScreenMessage", String.valueOf(biz),
                                "biz=" + biz + " dataType=" + dt + " len=" + data.length(), data);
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
                                            String key, final String label,
                                            final int bizArgIdx, final int dataArgIdx) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().hookObserve) {
                    return PROCEED;
                }
                String biz = (bizArgIdx >= 0 && bizArgIdx < chain.getArgs().size())
                        ? String.valueOf(chain.getArg(bizArgIdx)) : "";
                String data = (dataArgIdx >= 0 && dataArgIdx < chain.getArgs().size())
                        ? String.valueOf(chain.getArg(dataArgIdx)) : "";
                String sum = (biz.isEmpty() ? "" : "biz=" + biz + " ")
                        + (data.isEmpty() ? "" : "len=" + data.length());
                reportEventAsync(label, biz.isEmpty() ? label : biz, sum.trim(), data);
                return PROCEED;
            }
        }) ? 1 : 0;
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
