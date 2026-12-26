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
 * Mandatory DexKit 2.3.1 resolver for com.coloros.mcs (OPush) with APK-stamp caching
 * and graceful per-target degradation. Zero hardcoded obfuscated names.
 * All 16 target anchors were verified against OPush v1.0.15 bytecode.
 */
final class OPushDexKitResolver {

    private static final String PREF_NAME = "miums_verifier_opush_dexkit_v1";
    private static final String CACHE_SCHEMA = "v1";

    static final String[] ALL_KEYS = {
            "read_publish",
            "session_aes",
            "receive_encrypted",
            "receive_plaintext",
            "session_decrypt",
            "envelope_decode",
            "data_decode",
            "notif_decode",
            "reg_parse",
            "reg_callback_encode",
            "reg_callback",
            "record_push_rejected",
            "record_push_skipped",
            "record_envelope_skipped",
            "record_target_unavailable",
            "liquid_update"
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

    private OPushDexKitResolver() {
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
                Xp.log("[OPUSH_DEXKIT] cache hit: " + map.size() + "/" + ALL_KEYS.length);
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

            // 1. McsDownlinkCodec.readPublish(InputStream, int)
            MethodData readPublish = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("java.io.InputStream", "int")
                    .usingStrings("PUBLISH_HEADER_FLAGS", "PUBLISH_LENGTH", "PUBLISH_PAYLOAD_LIMIT"));
            AmapDexKitResolver.putMethod(map, "read_publish", readPublish);

            // 2. SessionCrypto.aes(int, byte[], byte[], byte[]) -> byte[]
            MethodData sessionAes = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("int", "byte[]", "byte[]", "byte[]")
                    .returnType("byte[]")
                    .usingStrings("AES/CBC/PKCS5Padding", "AES"));
            AmapDexKitResolver.putMethod(map, "session_aes", sessionAes);

            // 3 & 4. CnNotificationReceipt.receive(...) and receivePlaintext(...)
            MethodData receiveEncrypted = null;
            ClassData cnReceiptCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("cn_notification_receipt",
                            "NOTIFICATION_BATCH_CONFLICT",
                            "NOTIFICATION_SEQUENCE_RANGE",
                            "VERSION_NOT_SUPPORTED"));
            if (cnReceiptCls != null) {
                receiveEncrypted = AmapDexKitResolver.findMethodInClass(cnReceiptCls, MethodMatcher.create()
                        .paramTypes("android.content.Context", "byte[]", "byte[]", "int"));
                AmapDexKitResolver.putMethod(map, "receive_encrypted", receiveEncrypted);

                MethodData receivePlaintext = AmapDexKitResolver.findMethodInClass(cnReceiptCls, MethodMatcher.create()
                        .paramTypes("android.content.Context", "byte[]", "int")
                        .usingStrings("NOTIFICATION_BATCH_CONFLICT",
                                "NOTIFICATION_SEQUENCE_RANGE",
                                "NOTIFICATION_EMPTY_OR_CURSOR"));
                AmapDexKitResolver.putMethod(map, "receive_plaintext", receivePlaintext);
            }

            // 5. SessionCrypto.decrypt(byte[], byte[], byte[]) via invokes of receive_encrypted
            //    to avoid collision with SessionCrypto.encrypt (identical signature, empty strings).
            if (receiveEncrypted != null && sessionAes != null) {
                MethodData sessionDecrypt = AmapDexKitResolver.findInvokeMatchingInClass(
                        receiveEncrypted, sessionAes.getDeclaredClassName(),
                        "byte[]", "byte[]", "byte[]", "byte[]");
                AmapDexKitResolver.putMethod(map, "session_decrypt", sessionDecrypt);
            }

            // 6. McsPushEnvelope.decode(byte[])
            ClassData envCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("BROADCAST_NOTIFICATION", "BROADCAST_PUSH", "INSTANT_PUSH", "DUPLICATE_PUSH"));
            if (envCls != null) {
                MethodData envDecode = AmapDexKitResolver.findMethodInClass(envCls, MethodMatcher.create()
                        .paramTypes("byte[]")
                        .usingStrings("DUPLICATE_PUSH", "MESSAGE_LIMIT"));
                AmapDexKitResolver.putMethod(map, "envelope_decode", envDecode);
            }

            // 7. McsDataMessage.decode(byte[])
            MethodData dataDecode = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("byte[]")
                    .usingStrings("DATA_PROTO_DUPLICATE",
                            "DATA_PROTO_REQUIRED_FIELD",
                            "DATA_ROUTING_UNSUPPORTED",
                            "DATA_KEEP_ALIVE"));
            AmapDexKitResolver.putMethod(map, "data_decode", dataDecode);

            // 8. McsNotificationMessage.decode(byte[])
            MethodData notifDecode = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("byte[]")
                    .usingStrings("NOTIFICATION_DUPLICATE",
                            "NOTIFICATION_REQUIRED_FIELD",
                            "NOTIFICATION_CLICK_TYPE",
                            "NOTIFICATION_ROUTING_UNSUPPORTED"));
            AmapDexKitResolver.putMethod(map, "notif_decode", notifDecode);

            // 9. AppRegistrationResponse.parse(int, String)
            MethodData regParse = AmapDexKitResolver.findSingleMethod(bridge, MethodMatcher.create()
                    .paramTypes("int", "java.lang.String")
                    .usingStrings("data", "registrationId"));
            AmapDexKitResolver.putMethod(map, "reg_parse", regParse);

            // 10. RegistrationCallbackFrame.encodeCommand(...) (7 params -> Intent)
            ClassData regFrameCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("com.coloros.mcs.action.RECEIVE_MCS_MESSAGE",
                            "com.heytap.mcs.action.RECEIVE_MCS_MESSAGE",
                            "4105",
                            "miniProgramPkg"));
            if (regFrameCls != null) {
                MethodData regEncode = AmapDexKitResolver.findMethodInClass(regFrameCls, MethodMatcher.create()
                        .paramCount(7)
                        .returnType("android.content.Intent")
                        .usingStrings("4105", "appPackage", "command"));
                AmapDexKitResolver.putMethod(map, "reg_callback_encode", regEncode);
            }

            // 11. SdkRegistrationCallback.deliverFromService(Context, Bundle)
            ClassData sdkCbCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("callback-service-delivery",
                            "CALLBACK_DISPATCHED",
                            "registration_callback_delivery"));
            if (sdkCbCls != null) {
                MethodData regCb = AmapDexKitResolver.findMethodInClass(sdkCbCls, MethodMatcher.create()
                        .paramTypes("android.content.Context", "android.os.Bundle")
                        .returnType("void")
                        .usingStrings("callback-service-delivery"));
                AmapDexKitResolver.putMethod(map, "reg_callback", regCb);
            }

            // 12-15. ServiceEventLog skip/reject/targetMissing anchors
            ClassData logCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("OPlusPush",
                            "PUSH_MESSAGE_REJECTED",
                            "PUSH_ENVELOPE_SKIPPED",
                            "PUSH_TARGET_UNAVAILABLE"));
            if (logCls != null) {
                AmapDexKitResolver.putMethod(map, "record_push_rejected",
                        AmapDexKitResolver.findMethodInClass(logCls, MethodMatcher.create()
                                .paramTypes("android.content.Context", "java.lang.String",
                                        "int", "int", "java.lang.String")
                                .usingStrings("PUSH_MESSAGE_REJECTED", "REJECT_MESSAGE")));
                AmapDexKitResolver.putMethod(map, "record_push_skipped",
                        AmapDexKitResolver.findMethodInClass(logCls, MethodMatcher.create()
                                .paramTypes("android.content.Context", "int",
                                        "java.lang.String", "java.lang.String")
                                .usingStrings("PUSH_MESSAGE_SKIPPED", "SKIP_MESSAGE")));
                AmapDexKitResolver.putMethod(map, "record_envelope_skipped",
                        AmapDexKitResolver.findMethodInClass(logCls, MethodMatcher.create()
                                .paramTypes("android.content.Context", "java.util.Set")
                                .usingStrings("PUSH_ENVELOPE_SKIPPED")));
                AmapDexKitResolver.putMethod(map, "record_target_unavailable",
                        AmapDexKitResolver.findMethodInClass(logCls, MethodMatcher.create()
                                .paramTypes("android.content.Context", "java.lang.String", "int")
                                .usingStrings("PUSH_TARGET_UNAVAILABLE", "TARGET_MISSING")));
            }

            // 16. LiquidTasks.update(...) (11 params -> void)
            ClassData liquidCls = AmapDexKitResolver.findSingleClass(bridge, ClassMatcher.create()
                    .usingStrings("liquid_tasks", "mcs_live_updates", "SIGNER_CHANGED"));
            if (liquidCls != null) {
                MethodData liquidUpdate = AmapDexKitResolver.findMethodInClass(liquidCls, MethodMatcher.create()
                        .paramCount(11)
                        .returnType("void")
                        .usingStrings("liquid:", "liquid_tasks", "SIGNER_CHANGED", "mcs_live_updates"));
                AmapDexKitResolver.putMethod(map, "liquid_update", liquidUpdate);
            }

            if (!map.isEmpty()) {
                saveCache(sp, stamp, map);
            }
            long cost = System.currentTimeMillis() - t0;
            String st = "SCANNED " + map.size() + "/" + ALL_KEYS.length + " (" + cost + "ms)";
            Xp.log("[OPUSH_DEXKIT] " + st);
            return new Result(map, st);
        } catch (Throwable t) {
            Xp.warn("[OPUSH_DEXKIT] scan failed", t);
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
