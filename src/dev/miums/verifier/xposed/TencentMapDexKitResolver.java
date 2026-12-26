package dev.miums.verifier.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.miums.verifier.xposed.AmapDexKitResolver.Target;
import io.github.libxposed.api.XposedInterface;

/**
 * Mandatory DexKit 2.3.1 resolver for com.tencent.map with APK-stamp caching
 * and graceful degradation. Zero hardcoded obfuscated names.
 */
final class TencentMapDexKitResolver {

    private static final String PREF_NAME = "miums_verifier_tmap_dexkit_v1";
    private static final String CACHE_SCHEMA = "v1";

    static final String[] ALL_KEYS = {
            "factory_cls",
            "factory_create_strategy",
            "oppo_strategy_cls",
            "oppo_share_intent",
            "oppo_delete_entity",
            "apollo_cls",
            "apollo_load_config",
            "apollo_driving",
            "apollo_cruise",
            "manager_cls",
            "mgr_start",
            "mgr_stop",
            "mgr_bg_changed",
            "mgr_pip_changed"
    };

    static final class Result {
        final Map<String, Target> targets;
        final String status;

        Result(Map<String, Target> targets, String status) {
            this.targets = targets;
            this.status = status;
        }

        String toSummaryJson() {
            JSONObject o = new JSONObject();
            try {
                for (String k : ALL_KEYS) {
                    Target t = targets.get(k);
                    o.put(k, t != null ? t.display() : "MISSED");
                }
            } catch (Throwable ignored) {
            }
            return o.toString();
        }
    }

    private TencentMapDexKitResolver() {
    }

    static Result resolve(Context appCtx, XposedInterface xp) {
        Map<String, Target> map = new LinkedHashMap<>();
        ApplicationInfo ai = appCtx.getApplicationInfo();
        String apkPath = ai != null ? ai.sourceDir : null;
        if (apkPath == null || apkPath.isEmpty()) {
            return new Result(map, "NO_APK_PATH");
        }
        long lastMod = 0L;
        try {
            lastMod = new File(apkPath).lastModified();
        } catch (Throwable ignored) {
        }
        String stamp = CACHE_SCHEMA + "|" + apkPath + "|" + lastMod;
        SharedPreferences sp = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        if (stamp.equals(sp.getString("stamp", ""))) {
            String cached = sp.getString("targets", "");
            if (loadCache(cached, map)) {
                Xp.log("[TMAP_DEXKIT] cache hit: " + map.size() + "/" + ALL_KEYS.length);
                return new Result(map, "CACHE_HIT " + map.size() + "/" + ALL_KEYS.length);
            }
        }

        if (!AmapDexKitResolver.ensureLibLoaded(xp)) {
            return new Result(map, "LIB_LOAD_FAILED");
        }

        long t0 = System.currentTimeMillis();
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            if (bridge == null) {
                return new Result(map, "BRIDGE_NULL");
            }

            // 1. DynamicIslandStrategyFactory
            ClassData factoryCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("DynamicIslandStrategyFactory",
                            "[createStrategy] manufacturer=",
                            "notification_focus_protocol"));
            if (factoryCls != null) {
                map.put("factory_cls", new Target(factoryCls.getName(), "", null));
                AmapDexKitResolver.putMethod(map, "factory_create_strategy",
                        AmapDexKitResolver.findMethodInClass(factoryCls, MethodMatcher.create()
                                .paramCount(0)
                                .usingStrings("[createStrategy] manufacturer=", "oppo", "xiaomi")));
            }

            // 2. OppoStrategy
            ClassData oppoCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("OppoStrategy",
                            "Navigation.NotifyDrivingNavigationStatus",
                            "Navigation.NotifyCruiseTrafficLightStatus",
                            "536879303",
                            "536879383"));
            if (oppoCls != null) {
                map.put("oppo_strategy_cls", new Target(oppoCls.getName(), "", null));
                AmapDexKitResolver.putMethod(map, "oppo_share_intent",
                        AmapDexKitResolver.findMethodInClass(oppoCls, MethodMatcher.create()
                                .paramTypes("org.json.JSONObject")
                                .returnType("int")
                                .usingStrings("[shareIntent] provider not found", "intentData")));
                AmapDexKitResolver.putMethod(map, "oppo_delete_entity",
                        AmapDexKitResolver.findMethodInClass(oppoCls, MethodMatcher.create()
                                .paramTypes("boolean")
                                .returnType("boolean")
                                .usingStrings("[deleteIntent] provider not found", "deleteEntity", "entityIds")));
            }

            // 3. IslandApolloConfig
            ClassData apolloCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("IslandApolloConfig",
                            "dynamicIslandConfig",
                            "drivingBrandList",
                            "cruiseBrandList"));
            if (apolloCls != null) {
                map.put("apollo_cls", new Target(apolloCls.getName(), "", null));
                AmapDexKitResolver.putMethod(map, "apollo_load_config",
                        AmapDexKitResolver.findMethodInClass(apolloCls, MethodMatcher.create()
                                .paramCount(0)
                                .returnType("void")
                                .usingStrings("dynamicIslandConfig", "drivingBrandList", "cruiseBrandList")));
                AmapDexKitResolver.putMethod(map, "apollo_driving",
                        AmapDexKitResolver.findMethodInClass(apolloCls, MethodMatcher.create()
                                .paramCount(0)
                                .returnType("boolean")
                                .usingStrings("driving")));
                AmapDexKitResolver.putMethod(map, "apollo_cruise",
                        AmapDexKitResolver.findMethodInClass(apolloCls, MethodMatcher.create()
                                .paramCount(0)
                                .returnType("boolean")
                                .usingStrings("cruise")));
            }

            // 4. DynamicIslandDataManager
            ClassData managerCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("DynamicIslandDataManager",
                            "[start] island disabled by apollo config, skip",
                            "[start] done, strategy="));
            if (managerCls != null) {
                map.put("manager_cls", new Target(managerCls.getName(), "", null));
                AmapDexKitResolver.putMethod(map, "mgr_start",
                        AmapDexKitResolver.findMethodInClass(managerCls, MethodMatcher.create()
                                .paramTypes("java.lang.String")
                                .returnType("void")
                                .usingStrings("[start] island disabled by apollo config, skip",
                                        "[start] done, strategy=")));
                AmapDexKitResolver.putMethod(map, "mgr_stop",
                        AmapDexKitResolver.findMethodInClass(managerCls, MethodMatcher.create()
                                .paramTypes("java.lang.String")
                                .returnType("void")
                                .usingStrings("[stop] not started, skip")));
                AmapDexKitResolver.putMethod(map, "mgr_bg_changed",
                        AmapDexKitResolver.findMethodInClass(managerCls, MethodMatcher.create()
                                .paramTypes("boolean")
                                .returnType("void")
                                .usingStrings("[onAppBackgroundChanged] background=")));
                AmapDexKitResolver.putMethod(map, "mgr_pip_changed",
                        AmapDexKitResolver.findMethodInClass(managerCls, MethodMatcher.create()
                                .paramTypes("boolean")
                                .returnType("void")
                                .usingStrings("[onPipModeChanged] isInPip=")));
            }

            if (!map.isEmpty()) {
                saveCache(sp, stamp, map);
            }
            long cost = System.currentTimeMillis() - t0;
            String st = "SCANNED " + map.size() + "/" + ALL_KEYS.length + " (" + cost + "ms)";
            Xp.log("[TMAP_DEXKIT] " + st);
            return new Result(map, st);
        } catch (Throwable t) {
            Xp.warn("[TMAP_DEXKIT] scan failed", t);
            return new Result(map, "SCAN_ERROR: " + t.getClass().getSimpleName());
        }
    }

    private static void saveCache(SharedPreferences sp, String stamp, Map<String, Target> map) {
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, Target> e : map.entrySet()) {
                root.put(e.getKey(), e.getValue().toJson());
            }
            sp.edit()
                    .putString("stamp", stamp)
                    .putString("targets", root.toString())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static boolean loadCache(String json, Map<String, Target> out) {
        if (json == null || json.isEmpty()) {
            return false;
        }
        try {
            JSONObject root = new JSONObject(json);
            for (String k : ALL_KEYS) {
                Target t = Target.fromJson(root.optJSONObject(k));
                if (t != null) {
                    out.put(k, t);
                }
            }
            return !out.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
