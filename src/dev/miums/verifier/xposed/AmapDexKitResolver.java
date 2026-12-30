package dev.miums.verifier.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

/**
 * Mandatory DexKit 2.3.1 resolver for com.autonavi.minimap with APK-stamp caching
 * and graceful degradation when any target is missing.
 */
final class AmapDexKitResolver {

    private static final String PREF_NAME = "miums_verifier_dexkit_v1";
    private static final String CACHE_SCHEMA = "v3";

    static final String[] ALL_KEYS = {
            "wearable_are_enabled",
            "wearable_cls",
            "wearable_biz_begin",
            "wearable_biz_begin_data",
            "wearable_send_msg",
            "wearable_send_msg_sid",
            "wearable_send_lock",
            "wearable_send_notify",
            "wearable_biz_end",
            "wearable_biz_end_sid",
            "wearable_service_send_msg",
            "wearable_service_send_notify",
            "wearable_service_biz_end",
            "route_notif_notify",
            "route_notif_cancel",
            "traffic_is_support",
            "oppo_drive_is_support",
            "oppo_template_is_support",
            "oppo_foot_ride_is_support",
            "oppo_taxi_cloud_cfg",
            "oppo_taxi_is_support",
            "trip_cloud_int",
            "trip_cloud_str",
            "ajx_os_cls",
            "navi_manager_register",
            "navi_manager_get_instance"
    };

    private static volatile boolean sLibAttempted = false;
    private static volatile boolean sLibLoaded = false;

    static final class Target {
        final String className;
        final String methodName;
        final String[] paramTypes;

        Target(String className, String methodName, String[] paramTypes) {
            this.className = className == null ? "" : className;
            this.methodName = methodName == null ? "" : methodName;
            this.paramTypes = paramTypes == null ? new String[0] : paramTypes;
        }

        String display() {
            if (className.isEmpty()) {
                return "MISSED";
            }
            if (methodName.isEmpty()) {
                return className;
            }
            return className + "#" + methodName + "(" + join(paramTypes, ",") + ")";
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("c", className);
            o.put("m", methodName);
            JSONArray a = new JSONArray();
            for (String p : paramTypes) {
                a.put(p);
            }
            o.put("p", a);
            return o;
        }

        static Target fromJson(JSONObject o) {
            if (o == null) {
                return null;
            }
            String c = o.optString("c", "");
            if (c.isEmpty()) {
                return null;
            }
            String m = o.optString("m", "");
            JSONArray a = o.optJSONArray("p");
            String[] p = new String[a == null ? 0 : a.length()];
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    p[i] = a.optString(i, "");
                }
            }
            return new Target(c, m, p);
        }
    }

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

    private AmapDexKitResolver() {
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
                Xp.log("[DEXKIT] cache hit: " + map.size() + "/" + ALL_KEYS.length);
                return new Result(map, "CACHE_HIT " + map.size() + "/" + ALL_KEYS.length);
            }
        }

        if (!ensureLibLoaded(xp)) {
            return new Result(map, "LIB_LOAD_FAILED");
        }

        long t0 = System.currentTimeMillis();
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            if (bridge == null) {
                return new Result(map, "BRIDGE_NULL");
            }

            MethodData wearableAreEnabled = findSingleMethod(bridge, MethodMatcher.create()
                    .returnType("boolean")
                    .paramCount(0)
                    .usingStrings("DriveLiveView", "drive_liveview_switch", "oppo", "realme"));
            putMethod(map, "wearable_are_enabled", wearableAreEnabled);

            ClassData wearableCls = findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("NativesModuleWearable", "bizBegin#bizType=", "sendMessage#bizType="));
            if (wearableCls != null) {
                map.put("wearable_cls", new Target(wearableCls.getName(), "", null));
                putMethod(map, "wearable_biz_begin", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(3).returnType("void").usingStrings("bizBegin#bizType=")));
                putMethod(map, "wearable_biz_begin_data", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(4).returnType("void").usingStrings("bizBeginWidthData#bizType=")));
                putMethod(map, "wearable_send_msg", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(3).returnType("void").usingStrings("sendMessage#bizType=")));
                putMethod(map, "wearable_send_msg_sid", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(3).returnType("void").usingStrings("sendMessageWithSessionId, sessionId=")));
                putMethod(map, "wearable_send_lock", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramTypes("int", "int", "java.lang.String").returnType("void").usingStrings("dataType", "data")));
                putMethod(map, "wearable_biz_end", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(1).returnType("void").usingStrings("bizEnd, bizType=")));
                putMethod(map, "wearable_biz_end_sid", findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(1).returnType("void").usingStrings("bizEndWithSessionId, sessionId=")));
                MethodData wearableSendNotify = findMethodInClass(wearableCls,
                        MethodMatcher.create().paramCount(4).returnType("void").usingStrings("sendNotify#bizType="));
                if (wearableSendNotify == null) {
                    wearableSendNotify = findMethodInClass(wearableCls,
                            MethodMatcher.create().name("sendNotify").paramCount(4).returnType("void"));
                }
                putMethod(map, "wearable_send_notify", wearableSendNotify);
            }

            MethodData trafficIsSupport = findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(2)
                    .returnType("void")
                    .usingStrings("TrafficLight client is null", "bg_traffic", "oppo", "vivo"));
            putMethod(map, "traffic_is_support", trafficIsSupport);

            MethodData oppoDriveIsSupport = findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(2)
                    .returnType("void")
                    .usingStrings("OppoDriveLiveViewDevice", "Navigation.NotifyDrivingNavigationStatus", "queryFeature", "querySupportIntent"));
            putMethod(map, "oppo_drive_is_support", oppoDriveIsSupport);

            MethodData oppoTemplateIsSupport = findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(2)
                    .returnType("void")
                    .usingStrings("LiveCardOppoIntelligentTemplate", "queryFeature", "querySupportIntent"));
            putMethod(map, "oppo_template_is_support", oppoTemplateIsSupport);

            MethodData oppoFootRideIsSupport = findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(2)
                    .returnType("void")
                    .usingStrings("OPPOFootRideSharedStorageDevice", "com.autonavi.minimap.quick.navigation", "foot_ride_config", "oppo_foot_ride"));
            putMethod(map, "oppo_foot_ride_is_support", oppoFootRideIsSupport);

            MethodData oppoTaxiCloudCfg = findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(0)
                    .returnType("org.json.JSONObject")
                    .usingStrings("OPPOSharedStorage", "oppo_taxi_process", "getCloudConfig() mCloudConfigJson: "));
            putMethod(map, "oppo_taxi_cloud_cfg", oppoTaxiCloudCfg);

            MethodData oppoTaxiIsSupport = findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(2)
                    .returnType("void")
                    .usingStrings("OPPOSharedStorage", "com.nearme.quickapp.taxi", "isSupport:isSupport="));
            putMethod(map, "oppo_taxi_is_support", oppoTaxiIsSupport);

            // TripCloudUtils int helper via invokes of wearable_are_enabled, fallback class match
            MethodData tripCloudInt = findInvokeMatching(wearableAreEnabled, "int",
                    "int", "java.lang.String", "java.lang.String");
            if (tripCloudInt == null) {
                tripCloudInt = findSingleMethod(bridge, MethodMatcher.create()
                        .declaredClass("com.autonavi.minimap.TripCloudUtils")
                        .paramTypes("int", "java.lang.String", "java.lang.String")
                        .returnType("int"));
            }
            putMethod(map, "trip_cloud_int", tripCloudInt);

            // TripCloudUtils String helper via invokes of oppo_foot_ride_is_support, fallback class match
            MethodData tripCloudStr = findInvokeMatching(oppoFootRideIsSupport, "java.lang.String",
                    "int", "java.lang.String", "java.lang.String");
            if (tripCloudStr == null) {
                tripCloudStr = findSingleMethod(bridge, MethodMatcher.create()
                        .declaredClass("com.autonavi.minimap.TripCloudUtils")
                        .paramTypes("int", "java.lang.String", "java.lang.String")
                        .returnType("java.lang.String"));
            }
            putMethod(map, "trip_cloud_str", tripCloudStr);

            ClassData ajxOsCls = findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("force_black", "xiaomi"));
            if (ajxOsCls != null) {
                map.put("ajx_os_cls", new Target(ajxOsCls.getName(), "", null));
            }

            MethodData naviReg = findSingleMethod(bridge, MethodMatcher.create()
                    .declaredClass("com.autonavi.jni.eyrie.amap.tbt.NaviManager")
                    .name("registerEventReceiver")
                    .paramTypes("com.autonavi.jni.eyrie.amap.tbt.NaviEventReceiver")
                    .returnType("void"));
            putMethod(map, "navi_manager_register", naviReg);

            MethodData naviInst = findSingleMethod(bridge, MethodMatcher.create()
                    .declaredClass("com.autonavi.jni.eyrie.amap.tbt.NaviManager")
                    .name("getInstance")
                    .paramCount(0)
                    .returnType("com.autonavi.jni.eyrie.amap.tbt.NaviManager"));
            putMethod(map, "navi_manager_get_instance", naviInst);

            // WearableService (Java IWearableService implementation; graceful degradation if missed)
            ClassData wearableServiceCls = findSingleClass(bridge, ClassMatcher.create()
                    .addInterface("com.amap.bundle.wearable.api.IWearableService"));
            if (wearableServiceCls != null) {
                putMethod(map, "wearable_service_send_msg", findMethodInClass(wearableServiceCls,
                        MethodMatcher.create().name("sendMessage").paramCount(3).returnType("void")));
                putMethod(map, "wearable_service_send_notify", findMethodInClass(wearableServiceCls,
                        MethodMatcher.create().name("sendNotify").paramCount(4).returnType("void")));
                putMethod(map, "wearable_service_biz_end", findMethodInClass(wearableServiceCls,
                        MethodMatcher.create().name("bizEnd").paramTypes("int").returnType("void")));
            } else {
                putMethod(map, "wearable_service_send_msg", findSingleMethod(bridge,
                        MethodMatcher.create().declaredClass("com.amap.bundle.wearable.WearableService")
                                .name("sendMessage").paramCount(3).returnType("void")));
                putMethod(map, "wearable_service_send_notify", findSingleMethod(bridge,
                        MethodMatcher.create().declaredClass("com.amap.bundle.wearable.WearableService")
                                .name("sendNotify").paramCount(4).returnType("void")));
                putMethod(map, "wearable_service_biz_end", findSingleMethod(bridge,
                        MethodMatcher.create().declaredClass("com.amap.bundle.wearable.WearableService")
                                .name("bizEnd").paramTypes("int").returnType("void")));
            }

            // NotificationServiceAdapter (RouteNotification fallback for bus id=10000)
            ClassData notifAdapterCls = findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("NotificationServiceAdapter", "startNotifyService()"));
            if (notifAdapterCls != null) {
                MethodData notifNotify = findMethodInClass(notifAdapterCls,
                        MethodMatcher.create().name("notify").paramCount(1).returnType("void"));
                if (notifNotify == null) {
                    notifNotify = findMethodInClass(notifAdapterCls,
                            MethodMatcher.create().paramCount(1).returnType("void").usingStrings("notify("));
                }
                putMethod(map, "route_notif_notify", notifNotify);
                putMethod(map, "route_notif_cancel", findMethodInClass(notifAdapterCls,
                        MethodMatcher.create().name("cancel").paramTypes("int").returnType("void")));
            } else {
                putMethod(map, "route_notif_notify", findSingleMethod(bridge,
                        MethodMatcher.create()
                                .declaredClass("com.autonavi.minimap.route.common.notification.NotificationServiceAdapter")
                                .name("notify").paramCount(1).returnType("void")));
                putMethod(map, "route_notif_cancel", findSingleMethod(bridge,
                        MethodMatcher.create()
                                .declaredClass("com.autonavi.minimap.route.common.notification.NotificationServiceAdapter")
                                .name("cancel").paramTypes("int").returnType("void")));
            }

            if (!map.isEmpty()) {
                saveCache(sp, stamp, map);
            }
            long cost = System.currentTimeMillis() - t0;
            String st = "SCANNED " + map.size() + "/" + ALL_KEYS.length + " (" + cost + "ms)";
            Xp.log("[DEXKIT] " + st);
            return new Result(map, st);
        } catch (Throwable t) {
            Xp.warn("[DEXKIT] scan failed", t);
            return new Result(map, "SCAN_ERROR: " + t.getClass().getSimpleName());
        }
    }

    static Method loadMethod(ClassLoader cl, Target t) {
        if (cl == null || t == null || t.className.isEmpty() || t.methodName.isEmpty()) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(t.className, false, cl);
            Class<?>[] params = new Class<?>[t.paramTypes.length];
            for (int i = 0; i < t.paramTypes.length; i++) {
                params[i] = loadType(cl, t.paramTypes[i]);
                if (params[i] == null) {
                    return null;
                }
            }
            Method m = cls.getDeclaredMethod(t.methodName, params);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Class<?> loadClass(ClassLoader cl, Target t) {
        if (cl == null || t == null || t.className.isEmpty()) {
            return null;
        }
        try {
            return Class.forName(t.className, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Class<?> loadType(ClassLoader cl, String name) {
        if (name == null || name.isEmpty()) return null;
        if (name.endsWith("[]")) {
            Class<?> comp = loadType(cl, name.substring(0, name.length() - 2));
            if (comp == null) {
                return null;
            }
            return java.lang.reflect.Array.newInstance(comp, 0).getClass();
        }
        if ("int".equals(name)) return int.class;
        if ("boolean".equals(name)) return boolean.class;
        if ("long".equals(name)) return long.class;
        if ("double".equals(name)) return double.class;
        if ("float".equals(name)) return float.class;
        if ("short".equals(name)) return short.class;
        if ("byte".equals(name)) return byte.class;
        if ("char".equals(name)) return char.class;
        if ("void".equals(name)) return void.class;
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static MethodData findInvokeMatching(MethodData owner, String retType, String... paramTypes) {
        return findInvokeMatchingInClass(owner, null, retType, paramTypes);
    }

    static MethodData findInvokeMatchingInClass(MethodData owner, String declaredClassName,
                                                String retType, String... paramTypes) {
        if (owner == null) {
            return null;
        }
        try {
            MethodDataList invokes = owner.getInvokes();
            List<String> expected = Arrays.asList(paramTypes);
            for (MethodData md : invokes) {
                if (declaredClassName != null && !declaredClassName.isEmpty()
                        && !declaredClassName.equals(md.getDeclaredClassName())) {
                    continue;
                }
                if (retType.equals(md.getReturnTypeName()) && expected.equals(md.getParamTypeNames())) {
                    return md;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static MethodData findSingleMethod(DexKitBridge bridge, MethodMatcher matcher) {
        try {
            return bridge.findMethod(FindMethod.create().matcher(matcher)).singleOrNull();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static MethodData findMethodInClass(ClassData cls, MethodMatcher matcher) {
        try {
            return cls.findMethod(FindMethod.create().matcher(matcher)).singleOrNull();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static ClassData findSingleClass(DexKitBridge bridge, ClassMatcher matcher) {
        try {
            return bridge.findClass(FindClass.create().matcher(matcher)).singleOrNull();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void putMethod(Map<String, Target> map, String key, MethodData md) {
        if (md == null) {
            return;
        }
        List<String> p = md.getParamTypeNames();
        String[] arr = p == null ? new String[0] : p.toArray(new String[0]);
        map.put(key, new Target(md.getDeclaredClassName(), md.getMethodName(), arr));
    }

    static boolean ensureLibLoaded(XposedInterface xp) {
        if (sLibAttempted) {
            return sLibLoaded;
        }
        sLibAttempted = true;
        if (xp != null) {
            try {
                ApplicationInfo modInfo = xp.getModuleApplicationInfo();
                if (modInfo != null && modInfo.nativeLibraryDir != null) {
                    File so = new File(modInfo.nativeLibraryDir, "libdexkit.so");
                    if (so.isFile()) {
                        try {
                            System.load(so.getAbsolutePath());
                            sLibLoaded = true;
                            Xp.log("[DEXKIT] loaded " + so.getAbsolutePath());
                            return true;
                        } catch (Throwable t) {
                            Xp.warn("[DEXKIT] System.load failed: " + so, t);
                        }
                    } else {
                        Xp.log("[DEXKIT] not found at " + so.getAbsolutePath());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            System.loadLibrary("dexkit");
            sLibLoaded = true;
            Xp.log("[DEXKIT] loadLibrary(dexkit) ok");
        } catch (Throwable t) {
            sLibLoaded = false;
            Xp.warn("[DEXKIT] loadLibrary(dexkit) failed", t);
        }
        return sLibLoaded;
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
            List<String> keys = new ArrayList<>(Arrays.asList(ALL_KEYS));
            for (String k : keys) {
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

    private static String join(String[] arr, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(sep);
            sb.append(arr[i]);
        }
        return sb.toString();
    }
}
