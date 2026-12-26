package dev.miums.verifier.xposed;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.miums.verifier.model.RegistryStore;
import dev.miums.verifier.model.VerifierConfig;
import dev.miums.verifier.provider.ControlProvider;
import io.github.libxposed.api.XposedInterface;

/**
 * Dual-mode Tencent Map (com.tencent.map) hooks driven exclusively by DexKit-resolved targets.
 * Switches DynamicIslandStrategyFactory to return OppoStrategy without spoofing Build.MANUFACTURER.
 */
final class TencentMapHooks {

    private static final long CONFIG_TTL_MS = 2000L;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final ExecutorService TELEMETRY_EXEC = Executors.newSingleThreadExecutor();

    private static volatile Context sAppCtx;
    private static volatile VerifierConfig sCachedConfig = VerifierConfig.disabled();
    private static volatile long sLastConfigFetchMs = 0L;

    // Deduplication state for high-frequency Apollo brand checks
    private static final Object APOLLO_DEDUP_LOCK = new Object();
    private static String sLastApolloDrivingSig = "";
    private static String sLastApolloCruiseSig = "";

    private TencentMapHooks() {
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
            Xp.log("[TMAP] getConfig failed: " + t.getClass().getSimpleName());
        }
        return VerifierConfig.disabled();
    }

    static VerifierConfig currentConfig() {
        long now = SystemClock.elapsedRealtime();
        if (now - sLastConfigFetchMs < CONFIG_TTL_MS) {
            return sCachedConfig;
        }
        sLastConfigFetchMs = now;
        final Context ctx = sAppCtx;
        if (ctx != null) {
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
        final String appVer = getAppVersion(ctx);
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("pkg", RegistryStore.TMAP_PKG);
                    extras.putString("processName", processName);
                    extras.putString("appVersion", appVer);
                    extras.putString("mode", mode);
                    extras.putString("dexKitStatus", dexKitStatus);
                    extras.putString("targetsJson", targetsJson == null ? "{}" : targetsJson);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_HEARTBEAT, null, extras);
                } catch (Throwable t) {
                    Xp.log("[TMAP] heartbeat report failed: " + t.getClass().getSimpleName());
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
                    extras.putString("pkg", RegistryStore.TMAP_PKG);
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

        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    TencentMapDexKitResolver.Result res = TencentMapDexKitResolver.resolve(appCtx, xp);
                    int hooked = installResolvedHooks(appCtx, cl, res);
                    String mode = "LSP_ACTIVE (" + hooked + " hooks)";
                    reportHeartbeatAsync(appCtx, processName, mode, res.status, res.toSummaryJson());
                    Xp.log("TencentMapHooks installed: " + mode + " dexkit=" + res.status);
                } catch (Throwable t) {
                    Xp.warn("TencentMapHooks install failed", t);
                    reportHeartbeatAsync(appCtx, processName, "INSTALL_ERROR",
                            t.getClass().getSimpleName() + ": " + t.getMessage(), "{}");
                }
            }
        });
    }

    private static int installResolvedHooks(final Context appCtx, ClassLoader cl,
                                            TencentMapDexKitResolver.Result res) {
        int hooked = 0;

        // 1. DynamicIslandStrategyFactory.createStrategy() + OppoStrategy(Context)
        final Method mCreateStrategy = AmapDexKitResolver.loadMethod(cl, res.targets.get("factory_create_strategy"));
        final Class<?> oppoCls = AmapDexKitResolver.loadClass(cl, res.targets.get("oppo_strategy_cls"));
        Constructor<?> resolvedCtor = null;
        boolean resolvedAssignable = false;
        if (mCreateStrategy != null && oppoCls != null) {
            try {
                resolvedAssignable = mCreateStrategy.getReturnType().isAssignableFrom(oppoCls);
                if (resolvedAssignable) {
                    resolvedCtor = oppoCls.getDeclaredConstructor(Context.class);
                    resolvedCtor.setAccessible(true);
                } else {
                    Xp.log("[TMAP] OppoStrategy not assignable to createStrategy return type: "
                            + mCreateStrategy.getReturnType().getName());
                }
            } catch (Throwable t) {
                Xp.warn("[TMAP] OppoStrategy(Context) ctor lookup failed", t);
                resolvedCtor = null;
            }
        }
        final Constructor<?> oppoCtor = resolvedCtor;
        final boolean strategyAssignable = resolvedAssignable;

        if (mCreateStrategy != null) {
            if (Xp.hookExecutable(mCreateStrategy, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.tmapForceOppo || oppoCtor == null || !strategyAssignable) {
                        return PROCEED;
                    }
                    try {
                        Context ctx = findContextField(chain.getThisObject(), appCtx);
                        Object strategy = oppoCtor.newInstance(ctx);
                        if (cfg.tmapObserve) {
                            reportEventAsync("createStrategy", "OPPO",
                                    "已强制返回 OppoStrategy (" + oppoCls.getSimpleName() + ")", "");
                        }
                        return strategy;
                    } catch (Throwable t) {
                        Xp.warn("[TMAP] createStrategy override failed, degrade to native", t);
                        if (cfg.tmapObserve) {
                            reportEventAsync("createStrategy", "ERR",
                                    "实例化 OppoStrategy 失败，已降级原生: " + t.getClass().getSimpleName(), "");
                        }
                        return PROCEED;
                    }
                }

                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.tmapForceOppo && cfg.tmapObserve) {
                        String clsName = result == null ? "null" : result.getClass().getName();
                        reportEventAsync("createStrategy", "NATIVE", "原生 createStrategy -> " + clsName, "");
                    }
                    return result;
                }
            })) {
                hooked++;
            }
        }

        // 2. IslandApolloConfig.loadConfig()
        Method mApolloLoad = AmapDexKitResolver.loadMethod(cl, res.targets.get("apollo_load_config"));
        if (mApolloLoad != null) {
            if (Xp.hookExecutable(mApolloLoad, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    resetApolloDedup();
                    VerifierConfig cfg = currentConfig();
                    if (cfg.tmapObserve) {
                        String listsJson = dumpStringArrayFields(chain.getThisObject());
                        reportEventAsync("IslandApolloConfig.load", "apollo",
                                "已加载 dynamicIslandConfig", listsJson);
                    }
                    return result;
                }
            })) {
                hooked++;
            }
        }

        // 3. IslandApolloConfig driving & cruise checks (deduplicated logging)
        hooked += hookApolloCheck(cl, res, "apollo_driving", "IslandApolloConfig.driving", "driving", true);
        hooked += hookApolloCheck(cl, res, "apollo_cruise", "IslandApolloConfig.cruise", "cruise", false);

        // 4. DynamicIslandDataManager lifecycle observe hooks
        hooked += hookManagerStrObserve(cl, res, "mgr_start", "DynamicIsland.start", "session");
        hooked += hookManagerStrObserve(cl, res, "mgr_stop", "DynamicIsland.stop", "session");
        hooked += hookManagerBoolObserve(cl, res, "mgr_bg_changed", "onAppBackgroundChanged", "background");
        hooked += hookManagerBoolObserve(cl, res, "mgr_pip_changed", "onPipModeChanged", "isInPip");

        // 5. OppoStrategy shareIntent error observe & deleteEntity observe
        Method mShare = AmapDexKitResolver.loadMethod(cl, res.targets.get("oppo_share_intent"));
        if (mShare != null) {
            if (Xp.hookExecutable(mShare, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (cfg.tmapObserve && result instanceof Integer) {
                        int code = (Integer) result;
                        if (code != 0) {
                            reportEventAsync("OppoStrategy.shareIntent", "ERR",
                                    "shareIntent 失败 code=" + code, "");
                        }
                    }
                    return result;
                }
            })) {
                hooked++;
            }
        }

        Method mDelete = AmapDexKitResolver.loadMethod(cl, res.targets.get("oppo_delete_entity"));
        if (mDelete != null) {
            if (Xp.hookExecutable(mDelete, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    VerifierConfig cfg = currentConfig();
                    if (cfg.tmapObserve) {
                        Object reportClose = chain.getArgs().isEmpty() ? "" : chain.getArg(0);
                        reportEventAsync("OppoStrategy.deleteEntity", "DEL",
                                "deleteEntity reportClose=" + reportClose + " -> ok=" + result, "");
                    }
                    return result;
                }
            })) {
                hooked++;
            }
        }

        return hooked;
    }

    private static int hookApolloCheck(ClassLoader cl, TencentMapDexKitResolver.Result res,
                                       String key, final String label, final String scene,
                                       final boolean isDriving) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                VerifierConfig cfg = currentConfig();
                Object ret = cfg.tmapUnlockApollo ? Boolean.TRUE : result;
                if (cfg.tmapObserve) {
                    String sig = result + "|" + ret + "|" + cfg.configVersion;
                    boolean shouldLog;
                    synchronized (APOLLO_DEDUP_LOCK) {
                        if (isDriving) {
                            shouldLog = !sig.equals(sLastApolloDrivingSig);
                            if (shouldLog) {
                                sLastApolloDrivingSig = sig;
                            }
                        } else {
                            shouldLog = !sig.equals(sLastApolloCruiseSig);
                            if (shouldLog) {
                                sLastApolloCruiseSig = sig;
                            }
                        }
                    }
                    if (shouldLog) {
                        reportEventAsync(label, scene, "orig=" + result + " -> ret=" + ret, "");
                    }
                }
                return ret;
            }
        }) ? 1 : 0;
    }

    private static void resetApolloDedup() {
        synchronized (APOLLO_DEDUP_LOCK) {
            sLastApolloDrivingSig = "";
            sLastApolloCruiseSig = "";
        }
    }

    private static int hookManagerStrObserve(ClassLoader cl, TencentMapDexKitResolver.Result res,
                                             String key, final String label, final String paramName) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (currentConfig().tmapObserve) {
                    String arg = chain.getArgs().isEmpty() ? "" : String.valueOf(chain.getArg(0));
                    reportEventAsync(label, "mgr", paramName + "=" + arg, "");
                }
                return PROCEED;
            }
        }) ? 1 : 0;
    }

    private static int hookManagerBoolObserve(ClassLoader cl, TencentMapDexKitResolver.Result res,
                                              String key, final String label, final String paramName) {
        Method m = AmapDexKitResolver.loadMethod(cl, res.targets.get(key));
        if (m == null) {
            return 0;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (currentConfig().tmapObserve) {
                    Object arg = chain.getArgs().isEmpty() ? "" : chain.getArg(0);
                    reportEventAsync(label, "mgr", paramName + "=" + arg, "");
                }
                return PROCEED;
            }
        }) ? 1 : 0;
    }

    private static Context findContextField(Object self, Context fallback) {
        if (self != null) {
            for (Class<?> k = self.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && Context.class.isAssignableFrom(f.getType())) {
                        try {
                            f.setAccessible(true);
                            Object v = f.get(self);
                            if (v instanceof Context) {
                                return (Context) v;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return fallback;
    }

    private static String dumpStringArrayFields(Object self) {
        if (self == null) {
            return "{}";
        }
        JSONObject out = new JSONObject();
        try {
            for (Field f : self.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !String[].class.equals(f.getType())) {
                    continue;
                }
                f.setAccessible(true);
                String[] arr = (String[]) f.get(self);
                JSONArray ja = new JSONArray();
                if (arr != null) {
                    for (String s : arr) {
                        ja.put(s);
                    }
                }
                out.put(f.getName(), ja);
            }
        } catch (Throwable ignored) {
        }
        return out.toString();
    }

    private static String getAppVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
