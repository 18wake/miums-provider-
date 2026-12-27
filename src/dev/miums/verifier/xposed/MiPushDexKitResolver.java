package dev.miums.verifier.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.miums.verifier.xposed.AmapDexKitResolver.Target;
import io.github.libxposed.api.XposedInterface;

/**
 * Mandatory DexKit 2.3.1 resolver for magisk317/MiPushFramework (com.xiaomi.xmsf)
 * with APK-stamp caching and graceful per-target degradation.
 * Zero hardcoded obfuscated names. All 10 anchors were verified unique (1/1)
 * against arm64-v8a_normal_xmsf_v1.1.5_release.apk bytecode.
 */
final class MiPushDexKitResolver {

    private static final String PREF_NAME = "miums_verifier_mipush_dexkit_v1";
    private static final String CACHE_SCHEMA = "v1";

    static final String[] ALL_KEYS = {
            "notif_publish",
            "notif_cancel",
            "focus_slot_cancel",
            "focus_plan",
            "focus_order_id",
            "do_notify_push",
            "miui_get_is_miui",
            "app_register_intent",
            "reg_result_process",
            "island_payload_build"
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

    private MiPushDexKitResolver() {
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
                Xp.log("[MIPUSH_DEXKIT] cache hit: " + map.size() + "/" + ALL_KEYS.length);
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

            // 1. NotificationController.publish(...) (5 params)
            MethodData notifPublish = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(5)
                    .usingStrings("miui.focus.param",
                            "miui.focus.param.custom",
                            "miui.focus.pics",
                            "notification_publish_posted"));
            AmapDexKitResolver.putMethod(map, "notif_publish", notifPublish);

            // 2 & 3. NotificationController cancel & cancelGeneratedProxy slot methods
            ClassData notifCtrlCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("miui.focus.param",
                            "miui.focus.param.custom",
                            "notification_publish_posted",
                            "io.github.magisk317.mipush.action.CANCEL_ISLAND"));
            if (notifCtrlCls != null) {
                MethodData notifCancel = AmapDexKitResolver.findMethodInClass(notifCtrlCls, MethodMatcher.create()
                        .paramTypes("android.content.Context",
                                "com.xiaomi.xmpush.thrift.XmPushActionContainer",
                                "int",
                                "java.lang.String",
                                "boolean")
                        .returnType("void"));
                AmapDexKitResolver.putMethod(map, "notif_cancel", notifCancel);

                MethodData focusSlotCancel = AmapDexKitResolver.findMethodInClass(notifCtrlCls, MethodMatcher.create()
                        .paramTypes("android.content.Context",
                                "java.lang.String",
                                "java.lang.String",
                                "int",
                                "int")
                        .returnType("void")
                        .usingStrings("io.github.magisk317.mipush.action.CANCEL_ISLAND"));
                AmapDexKitResolver.putMethod(map, "focus_slot_cancel", focusSlotCancel);
            }

            // 4. FocusSemanticTranslator.plan(...) -> Plan
            MethodData focusPlan = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("android.content.Context",
                            "com.xiaomi.xmpush.thrift.PushMetaInfo",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "boolean")
                    .usingStrings("miui_focus_extras",
                            "native_live_update",
                            "miui_island_proxy",
                            "standard_notification"));
            AmapDexKitResolver.putMethod(map, "focus_plan", focusPlan);

            // 5. FocusOrderIdentityPolicy.resolveNotificationId(String, PushMetaInfo) -> Integer
            MethodData focusOrderId = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("java.lang.String", "com.xiaomi.xmpush.thrift.PushMetaInfo")
                    .returnType("java.lang.Integer")
                    .usingStrings("miui.focus.param", "orderId", "notifyId", "param_v2"));
            AmapDexKitResolver.putMethod(map, "focus_order_id", focusOrderId);

            // 6. MIPushNotificationPublishHelper.doNotifyPushMessage(...) (6 params)
            MethodData doNotifyPush = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(6)
                    .usingStrings("MIPushNotificationPublishHelper.doNotifyPushMessage",
                            "doNotifyPushMessage pkg=",
                            "foreground_notification_suppressed",
                            "voip_cancel"));
            AmapDexKitResolver.putMethod(map, "do_notify_push", doNotifyPush);

            // 7. MIUIUtils.getIsMIUI() -> int
            MethodData miuiGetIsMiui = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(0)
                    .returnType("int")
                    .usingStrings("ro.miui.ui.version.code", "ro.miui.ui.version.name"));
            AmapDexKitResolver.putMethod(map, "miui_get_is_miui", miuiGetIsMiui);

            // 8. XMPushServiceAppIntentDelegate.handleRegisterApp(Intent) -> void
            MethodData appRegisterIntent = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("android.content.Intent")
                    .returnType("void")
                    .usingStrings("XMPushService.handleIntent:register_app",
                            "mipush_app_package",
                            "mipush_payload"));
            AmapDexKitResolver.putMethod(map, "app_register_intent", appRegisterIntent);

            // 9. PushMessageProcessorActionResultSupport.processRegistrationResult(...)
            MethodData regResultProcess = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("com.xiaomi.xmpush.thrift.XmPushActionRegistrationResult",
                            "java.lang.String",
                            "int")
                    .usingStrings("PushMessageProcessor.processRegistrationResult",
                            "registration result received errorCode="));
            AmapDexKitResolver.putMethod(map, "reg_result_process", regResultProcess);

            // 10. MiPushIslandPayloadBuilder.build(...) (9 params -> Bundle)
            MethodData islandPayloadBuild = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramCount(9)
                    .returnType("android.os.Bundle")
                    .usingStrings("miui.focus.param", "miui.focus.pics", "orderId", "param_v2"));
            AmapDexKitResolver.putMethod(map, "island_payload_build", islandPayloadBuild);

            if (!map.isEmpty()) {
                saveCache(sp, stamp, map);
            }
            long cost = System.currentTimeMillis() - t0;
            String st = "SCANNED " + map.size() + "/" + ALL_KEYS.length + " (" + cost + "ms)";
            Xp.log("[MIPUSH_DEXKIT] " + st);
            return new Result(map, st);
        } catch (Throwable t) {
            Xp.warn("[MIPUSH_DEXKIT] scan failed", t);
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
