package dev.miums.verifier.xposed;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.miums.verifier.model.RegistryStore;
import dev.miums.verifier.model.VerifierConfig;
import dev.miums.verifier.provider.ControlProvider;
import dev.miums.verifier.xposed.AmapDexKitResolver.Target;
import io.github.libxposed.api.XposedInterface;

/**
 * CH6_MIPUSH observer and non-MIUI raw focus extras preservation bridge for
 * magisk317/MiPushFramework (com.xiaomi.xmsf).
 *
 * Security & correctness rules:
 *  - registrationId is ALWAYS masked via ProtoWireInspector.maskRegId before logging/IPC.
 *  - regSecret is NEVER read, logged, or transmitted.
 *  - Plan rewrite in focus_plan is strictly fail-closed: it verifies Plan.toString() both
 *    before and after constructing the rewritten instance, and only flips
 *    attachMiuiFocusExtras=true (never allowIslandProxy=true).
 *  - On stock Xiaomi com.xiaomi.xmsf where 0/10 DexKit anchors match, reports
 *    STOCK_OR_UNSUPPORTED_XMSF and returns cleanly without hooking.
 */
final class MiPushHooks {

    private static final long CONFIG_TTL_MS = 2000L;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final ExecutorService TELEMETRY_EXEC = Executors.newSingleThreadExecutor();

    private static volatile Context sAppCtx;
    private static volatile VerifierConfig sCachedConfig = VerifierConfig.disabled();
    private static volatile long sLastConfigFetchMs = 0L;
    private static volatile int sObservedIsMiui = -1;

    private MiPushHooks() {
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
            Xp.log("[MIPUSH] getConfig failed: " + t.getClass().getSimpleName());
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
                    extras.putString("pkg", RegistryStore.MIPUSH_PKG);
                    extras.putString("processName", processName);
                    extras.putString("appVersion", appVer);
                    extras.putString("mode", mode);
                    extras.putString("dexKitStatus", dexKitStatus);
                    extras.putString("targetsJson", targetsJson == null ? "{}" : targetsJson);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_HEARTBEAT, null, extras);
                } catch (Throwable t) {
                    Xp.log("[MIPUSH] heartbeat report failed: " + t.getClass().getSimpleName());
                }
            }
        });
    }

    private static void reportMipushEventAsync(final String targetPkg,
                                               final String kind,
                                               final String method,
                                               final String tag,
                                               final String summary,
                                               final String rawPayload,
                                               final String maskedRegId,
                                               final boolean isRegEvent,
                                               final boolean isDownlinkEvent,
                                               final boolean isFocusHit,
                                               final boolean isPreserved,
                                               final boolean isProbe) {
        reportMipushEventAsync(targetPkg, kind, method, tag, summary, rawPayload, maskedRegId,
                isRegEvent, isDownlinkEvent, isFocusHit, isPreserved, isProbe, "", false, 0);
    }

    private static void reportMipushEventAsync(final String targetPkg,
                                               final String kind,
                                               final String method,
                                               final String tag,
                                               final String summary,
                                               final String rawPayload,
                                               final String maskedRegId,
                                               final boolean isRegEvent,
                                               final boolean isDownlinkEvent,
                                               final boolean isFocusHit,
                                               final boolean isPreserved,
                                               final boolean isProbe,
                                               final String sessionKey,
                                               final boolean isCancel,
                                               final int notificationId) {
        reportMipushEventAsync(targetPkg, kind, method, tag, summary, rawPayload, maskedRegId,
                isRegEvent, isDownlinkEvent, isFocusHit, isPreserved, isProbe,
                sessionKey, isCancel, notificationId, null);
    }

    private static void reportMipushEventAsync(final String targetPkg,
                                               final String kind,
                                               final String method,
                                               final String tag,
                                               final String summary,
                                               final String rawPayload,
                                               final String maskedRegId,
                                               final boolean isRegEvent,
                                               final boolean isDownlinkEvent,
                                               final boolean isFocusHit,
                                               final boolean isPreserved,
                                               final boolean isProbe,
                                               final String sessionKey,
                                               final boolean isCancel,
                                               final int notificationId,
                                               final Bundle feedExtras) {
        final Context ctx = sAppCtx;
        if (ctx == null) {
            return;
        }
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("targetPkg", nonEmptyOr(targetPkg, RegistryStore.MIPUSH_PKG));
                    extras.putString("kind", safe(kind));
                    extras.putString("method", safe(method));
                    extras.putString("tag", safe(tag));
                    extras.putString("summary", safe(summary));
                    extras.putString("rawPayload", safe(rawPayload));
                    extras.putString("maskedRegId", safe(maskedRegId));
                    extras.putBoolean("isRegEvent", isRegEvent);
                    extras.putBoolean("isDownlinkEvent", isDownlinkEvent);
                    extras.putBoolean("isFocusHit", isFocusHit);
                    extras.putBoolean("isPreserved", isPreserved);
                    extras.putBoolean("isProbe", isProbe);
                    extras.putString("sessionKey", safe(sessionKey));
                    extras.putBoolean("isCancel", isCancel);
                    extras.putInt("notificationId", notificationId);
                    if (feedExtras != null && !feedExtras.isEmpty()) {
                        extras.putAll(feedExtras);
                    }
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_MIPUSH_EVENT, null, extras);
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

        MiPushDexKitResolver.Result res = MiPushDexKitResolver.resolve(appCtx, xp);
        if (res.targets.isEmpty()) {
            Xp.log("[MIPUSH] 0/" + MiPushDexKitResolver.ALL_KEYS.length
                    + " targets matched; treating as STOCK_OR_UNSUPPORTED_XMSF");
            reportHeartbeatAsync(appCtx, processName, "STOCK_OR_UNSUPPORTED_XMSF",
                    res.status, res.toSummaryJson());
            return;
        }

        int hooked = 0;
        hooked += hookMiuiGetIsMiui(cl, res.targets.get("miui_get_is_miui")) ? 1 : 0;
        hooked += hookFocusPlan(cl, res.targets.get("focus_plan")) ? 1 : 0;
        hooked += hookNotifPublish(cl, res.targets.get("notif_publish")) ? 1 : 0;
        hooked += hookDoNotifyPush(cl, res.targets.get("do_notify_push")) ? 1 : 0;
        hooked += hookFocusOrderId(cl, res.targets.get("focus_order_id")) ? 1 : 0;
        hooked += hookNotifCancel(cl, res.targets.get("notif_cancel")) ? 1 : 0;
        hooked += hookFocusSlotCancel(cl, res.targets.get("focus_slot_cancel")) ? 1 : 0;
        hooked += hookAppRegisterIntent(cl, res.targets.get("app_register_intent")) ? 1 : 0;
        hooked += hookRegResultProcess(cl, res.targets.get("reg_result_process")) ? 1 : 0;
        hooked += hookIslandPayloadBuild(cl, res.targets.get("island_payload_build")) ? 1 : 0;

        String mode = "LSP_ACTIVE (" + hooked + " hooks)";
        Xp.log("[MIPUSH] installed: " + mode + " dexKit=" + res.status);
        reportHeartbeatAsync(appCtx, processName, mode, res.status, res.toSummaryJson());
    }

    // 1. MIUIUtils.getIsMIUI() -> int (observe-only)
    private static boolean hookMiuiGetIsMiui(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                if (result instanceof Integer) {
                    int val = (Integer) result;
                    if (sObservedIsMiui != val) {
                        sObservedIsMiui = val;
                        Xp.log("[MIPUSH] observed MIUIUtils.getIsMIUI()=" + val
                                + " (1=IS_MIUI, 2=NOT_MIUI)");
                    }
                }
                return result;
            }
        });
    }

    // 2. FocusSemanticTranslator.plan(...) -> Plan
    private static boolean hookFocusPlan(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                try {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.mipushObserve && !cfg.mipushPreserveFocus) {
                        return result;
                    }
                    String pkg = asString(chain.getArg(2));
                    String configuredFocus = asString(chain.getArg(3));
                    String generatedFocus = asString(chain.getArg(4));
                    boolean hasConfigured = !configuredFocus.trim().isEmpty();
                    boolean hasGenerated = !generatedFocus.trim().isEmpty();
                    if (!hasConfigured && !hasGenerated) {
                        return result;
                    }

                    MetaSnapshot meta = readMetaInfo(chain.getArg(1));
                    String origPlanStr = result == null ? "null" : String.valueOf(result);
                    Boolean parsedAttach = FocusParamInspector.parseAttachFlagFromPlanString(origPlanStr);
                    Boolean parsedProxy = FocusParamInspector.parseProxyFlagFromPlanString(origPlanStr);

                    if (cfg.mipushPreserveFocus && hasConfigured && result != null) {
                        if (Boolean.FALSE.equals(parsedAttach)) {
                            Object rewritten = rewritePlanAttachTrue(result, parsedAttach, parsedProxy);
                            if (rewritten != null) {
                                FocusParamInspector.InspectionResult insp =
                                        meta.extra.containsKey(FocusParamInspector.KEY_FOCUS_PARAM)
                                                ? FocusParamInspector.inspect(meta.extra, meta.title, meta.description)
                                                : FocusParamInspector.inspectRaw(configuredFocus, null, null, meta.title, meta.description);
                                JSONObject payload = new JSONObject();
                                payload.put("packageName", pkg);
                                payload.put("observedIsMiui", sObservedIsMiui);
                                payload.put("originalPlan", origPlanStr);
                                payload.put("rewrittenPlan", String.valueOf(rewritten));
                                payload.put("focus", new JSONObject(insp.rawJson));
                                String tag = nonEmptyOr(insp.scene, nonEmptyOr(insp.protocolShape, "preserve"));
                                String sum = "preserved miui.focus.* pkg=" + pkg
                                        + " isMiui=" + sObservedIsMiui + " | " + insp.summary;
                                reportMipushEventAsync(pkg, "FOCUS_PRESERVED", "focusPlan", tag,
                                        sum, payload.toString(), "", false, false, true, true, false);
                                return rewritten;
                            } else {
                                JSONObject errPayload = new JSONObject();
                                errPayload.put("packageName", pkg);
                                errPayload.put("observedIsMiui", sObservedIsMiui);
                                errPayload.put("originalPlan", origPlanStr);
                                errPayload.put("planClass", result.getClass().getName());
                                reportMipushEventAsync(pkg, "FOCUS_PRESERVE_SCHEMA_MISMATCH", "focusPlan",
                                        "mismatch", "Plan schema mismatch; left original Plan untouched pkg=" + pkg,
                                        errPayload.toString(), "", false, false, true, false, false);
                                return result;
                            }
                        }
                    }

                    if (cfg.mipushObserve) {
                        FocusParamInspector.InspectionResult insp;
                        if (hasConfigured) {
                            insp = meta.extra.containsKey(FocusParamInspector.KEY_FOCUS_PARAM)
                                    ? FocusParamInspector.inspect(meta.extra, meta.title, meta.description)
                                    : FocusParamInspector.inspectRaw(configuredFocus, null, null, meta.title, meta.description);
                        } else {
                            insp = FocusParamInspector.inspectRaw(generatedFocus, null, null, meta.title, meta.description);
                        }
                        JSONObject payload = new JSONObject();
                        payload.put("packageName", pkg);
                        payload.put("isConfigured", hasConfigured);
                        payload.put("isGenerated", hasGenerated);
                        payload.put("observedIsMiui", sObservedIsMiui);
                        payload.put("plan", origPlanStr);
                        payload.put("parsedAttach", parsedAttach == null ? JSONObject.NULL : parsedAttach);
                        payload.put("parsedProxy", parsedProxy == null ? JSONObject.NULL : parsedProxy);
                        payload.put("focus", new JSONObject(insp.rawJson));
                        String tag = hasConfigured ? "configured" : "generated";
                        String sum = "src=" + tag + " isMiui=" + sObservedIsMiui
                                + " attach=" + parsedAttach + " proxy=" + parsedProxy + " | " + insp.summary;
                        reportMipushEventAsync(pkg, "FOCUS_PLAN", "focusPlan", tag,
                                sum, payload.toString(), "", false, false, hasConfigured, false, false);
                    }
                } catch (Throwable t) {
                    Xp.warn("[MIPUSH] focus_plan hook error", t);
                }
                return result;
            }
        });
    }

    /**
     * Fail-closed Plan constructor rewrite:
     * Expected Kotlin data class shape: Plan(semantic, nativeDetection, attachMiuiFocusExtras, allowIslandProxy, reason).
     * Verifies both input flags via toString() AND verifies the newly constructed instance's toString()
     * reports attachMiuiFocusExtras=true and allowIslandProxy=false before returning it.
     */
    private static Object rewritePlanAttachTrue(Object plan, Boolean parsedAttach, Boolean parsedProxy) {
        if (plan == null || parsedAttach == null || parsedProxy == null) {
            return null;
        }
        try {
            Class<?> cls = plan.getClass();
            List<Field> instanceFields = new ArrayList<>();
            for (Field f : cls.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    instanceFields.add(f);
                }
            }
            if (instanceFields.size() != 5) {
                return null;
            }
            List<Field> boolFields = new ArrayList<>();
            List<Field> refFields = new ArrayList<>();
            Field reasonField = null;
            for (Field f : instanceFields) {
                Class<?> ft = f.getType();
                if (ft == boolean.class) {
                    boolFields.add(f);
                } else if (ft == String.class) {
                    reasonField = f;
                } else {
                    refFields.add(f);
                }
            }
            if (boolFields.size() != 2 || refFields.size() != 2 || reasonField == null) {
                return null;
            }
            Field f0 = instanceFields.get(0);
            Field f1 = instanceFields.get(1);
            Field fAttach = instanceFields.get(2);
            Field fProxy = instanceFields.get(3);
            Field fReason = instanceFields.get(4);
            if (fAttach.getType() != boolean.class
                    || fProxy.getType() != boolean.class
                    || fReason.getType() != String.class) {
                return null;
            }
            boolean curAttach = fAttach.getBoolean(plan);
            boolean curProxy = fProxy.getBoolean(plan);
            if (curAttach != parsedAttach || curProxy != parsedProxy) {
                return null;
            }
            Constructor<?> ctor = cls.getDeclaredConstructor(
                    f0.getType(), f1.getType(), boolean.class, boolean.class, String.class);
            ctor.setAccessible(true);
            Object newPlan = ctor.newInstance(
                    f0.get(plan),
                    f1.get(plan),
                    Boolean.TRUE,
                    Boolean.FALSE,
                    "miui_focus_extras_bridge"
            );
            String newStr = String.valueOf(newPlan);
            Boolean newAttach = FocusParamInspector.parseAttachFlagFromPlanString(newStr);
            Boolean newProxy = FocusParamInspector.parseProxyFlagFromPlanString(newStr);
            if (!Boolean.TRUE.equals(newAttach) || !Boolean.FALSE.equals(newProxy)) {
                return null;
            }
            return newPlan;
        } catch (Throwable t) {
            Xp.warn("[MIPUSH] rewritePlanAttachTrue failed", t);
            return null;
        }
    }

    // 3. NotificationController.publish(Context, PushMetaInfo, int, String, Builder) -> NotifyResult
    private static boolean hookNotifPublish(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                try {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.mipushObserve && !cfg.mipushPreserveFocus) {
                        return result;
                    }
                    Object metaInfo = chain.getArg(1);
                    int notifId = (chain.getArg(2) instanceof Integer) ? (Integer) chain.getArg(2) : 0;
                    String pkg = asString(chain.getArg(3));

                    MetaSnapshot meta = readMetaInfo(metaInfo);
                    FocusParamInspector.InspectionResult insp =
                            FocusParamInspector.inspect(meta.extra, meta.title, meta.description);

                    if (!insp.hasFocus && !cfg.mipushObserve) {
                        return result;
                    }

                    JSONObject finalInfo = inspectNotifyResult(result, chain.getArg(4));
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("notificationId", notifId);
                    payload.put("messageId", meta.id);
                    payload.put("notifyId", meta.notifyId);
                    payload.put("passThrough", meta.passThrough);
                    payload.put("title", meta.title);
                    payload.put("description", meta.description);
                    payload.put("observedIsMiui", sObservedIsMiui);
                    payload.put("notifyResult", finalInfo);

                    if (insp.hasFocus) {
                        FocusParamInspector.SessionIdentity sid =
                                FocusParamInspector.resolveSessionIdentity(pkg, insp, notifId);
                        String resLabel = finalInfo.optString("resultLabel",
                                finalInfo.optString("resultClass", "unknown"));
                        payload.put("focus", new JSONObject(insp.rawJson));
                        payload.put("sessionKey", sid.sessionKey);
                        payload.put("idStrategy", sid.idStrategy);
                        payload.put("postOwner", resLabel);

                        Bundle feedExtras = new Bundle();
                        String rawParam = meta.extra.get(FocusParamInspector.KEY_FOCUS_PARAM);
                        String rawCustom = meta.extra.get(FocusParamInspector.KEY_FOCUS_PARAM_CUSTOM);
                        if (rawParam != null && !rawParam.isEmpty()) {
                            feedExtras.putString("rawFocusParam", rawParam);
                        }
                        if (rawCustom != null && !rawCustom.isEmpty()) {
                            feedExtras.putString("rawFocusCustom", rawCustom);
                        }
                        feedExtras.putString("notifTitle", meta.title);
                        feedExtras.putString("notifText", meta.description);
                        feedExtras.putString("notifyIdStr", insp.notifyId.isEmpty()
                                ? (meta.notifyId != 0 ? String.valueOf(meta.notifyId) : "")
                                : insp.notifyId);
                        feedExtras.putString("postOwner", resLabel);
                        feedExtras.putBoolean("nativePostedToTarget", "PostedTarget".equals(resLabel));
                        if (!insp.sanitizedPicSources.isEmpty()) {
                            JSONObject ps = new JSONObject();
                            for (Map.Entry<String, String> pe : insp.sanitizedPicSources.entrySet()) {
                                ps.put(pe.getKey(), pe.getValue());
                            }
                            feedExtras.putString("picSourcesJson", ps.toString());
                        }
                        Bundle finalEx = findNotificationExtras(result, chain.getArg(4));
                        if (finalEx != null) {
                            Bundle pics = finalEx.getBundle(FocusParamInspector.KEY_FOCUS_PICS);
                            Bundle bins = extractBoundedFocusPics(sAppCtx, pics);
                            if (bins != null && !bins.isEmpty()) {
                                feedExtras.putBundle("picBinaries", bins);
                            }
                        }

                        boolean inspected = finalInfo.optBoolean("extrasInspected", false);
                        boolean finalHasParam = finalInfo.optBoolean("finalExtrasHasFocusParam", false);
                        boolean finalHasPics = finalInfo.optBoolean("finalExtrasHasFocusPics", false);
                        int finalPicCount = finalInfo.optInt("finalPicCount", 0);
                        String finalTarget = finalInfo.optString("finalTargetPkg", "");
                        String focusStr = inspected
                                ? ("finalFocus=" + finalHasParam + " finalPics=" + finalHasPics + "(" + finalPicCount + ")")
                                : "finalFocus=? finalPics=?";
                        String tag = nonEmptyOr(insp.scene, nonEmptyOr(insp.protocolShape, "focus"));
                        String sum = "notifId=" + notifId + " res=" + resLabel
                                + " " + focusStr
                                + (finalTarget.isEmpty() ? "" : (" targetPkg=" + finalTarget))
                                + " sid=" + sid.idStrategy + ":" + notifId
                                + " | " + insp.summary;
                        reportMipushEventAsync(pkg, "FOCUS_PUBLISH", "notifPublish", tag,
                                sum, payload.toString(), "", false, true, true, false, false,
                                sid.sessionKey, insp.cancel, notifId, feedExtras);
                    } else {
                        JSONArray keysArr = new JSONArray();
                        for (String k : meta.extra.keySet()) {
                            keysArr.put(k);
                        }
                        payload.put("extraKeys", keysArr);
                        String sum = "msgId=" + nonEmptyOr(meta.id, "-")
                                + " notifId=" + notifId + " pt=" + meta.passThrough
                                + " extras=" + meta.extra.size()
                                + (meta.title.isEmpty() ? "" : (" title=" + truncate(meta.title, 30)));
                        reportMipushEventAsync(pkg, "DOWNLINK", "notifPublish",
                                "pt=" + meta.passThrough, sum, payload.toString(),
                                "", false, true, false, false, false);
                    }
                } catch (Throwable t) {
                    Xp.warn("[MIPUSH] notif_publish hook error", t);
                }
                return result;
            }
        });
    }

    // 4. MIPushNotificationPublishHelper.doNotifyPushMessage(...) (6 params)
    private static boolean hookDoNotifyPush(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                try {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.mipushObserve && !cfg.mipushPreserveFocus) {
                        return PROCEED;
                    }
                    Object container = chain.getArg(2);
                    if (container == null) {
                        return PROCEED;
                    }
                    String pkg = asString(readField(container, "packageName"));
                    Object action = readField(container, "action");
                    Object metaInfo = readField(container, "metaInfo");
                    MetaSnapshot meta = readMetaInfo(metaInfo);
                    if (!meta.extra.containsKey(FocusParamInspector.KEY_FOCUS_PARAM)
                            && !meta.extra.containsKey(FocusParamInspector.KEY_FOCUS_PARAM_CUSTOM)) {
                        return PROCEED;
                    }
                    FocusParamInspector.InspectionResult insp =
                            FocusParamInspector.inspect(meta.extra, meta.title, meta.description);
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("action", action == null ? "" : String.valueOf(action));
                    payload.put("messageId", meta.id);
                    payload.put("notifyId", meta.notifyId);
                    payload.put("focus", new JSONObject(insp.rawJson));
                    String tag = nonEmptyOr(insp.scene, nonEmptyOr(insp.protocolShape, "inbound"));
                    String sum = "inbound focus pkg=" + pkg + " msgId=" + nonEmptyOr(meta.id, "-")
                            + " | " + insp.summary;
                    reportMipushEventAsync(pkg, "FOCUS_INBOUND", "doNotifyPush", tag,
                            sum, payload.toString(), "", false, true, true, false, false);
                } catch (Throwable t) {
                    Xp.warn("[MIPUSH] do_notify_push hook error", t);
                }
                return PROCEED;
            }
        });
    }

    // 5. FocusOrderIdentityPolicy.resolveNotificationId(String, PushMetaInfo) -> Integer
    private static boolean hookFocusOrderId(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                try {
                    if (!currentConfig().mipushObserve || result == null) {
                        return result;
                    }
                    String pkg = asString(chain.getArg(0));
                    int resolvedId = (result instanceof Integer) ? (Integer) result : 0;
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("resolvedNotificationId", resolvedId);
                    reportMipushEventAsync(pkg, "FOCUS_ORDER_ID", "focusOrderId", "id=" + resolvedId,
                            "order-derived notificationId=" + resolvedId + " pkg=" + pkg,
                            payload.toString(), "", false, false, true, false, false);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    // 6. NotificationController.cancel(Context, XmPushActionContainer, int, String, boolean)
    private static boolean hookNotifCancel(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                try {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.mipushObserve && !cfg.mipushPreserveFocus) {
                        return PROCEED;
                    }
                    Object container = chain.getArg(1);
                    String pkg = asString(readField(container, "packageName"));
                    int notifId = (chain.getArg(2) instanceof Integer) ? (Integer) chain.getArg(2) : 0;
                    String group = asString(chain.getArg(3));
                    boolean flag = (chain.getArg(4) instanceof Boolean) && (Boolean) chain.getArg(4);
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("notificationId", notifId);
                    payload.put("group", group);
                    payload.put("flag", flag);
                    reportMipushEventAsync(pkg, "FOCUS_CANCEL", "notifCancel", "id=" + notifId,
                            "cancel notifId=" + notifId + " group=" + nonEmptyOr(group, "-"),
                            payload.toString(), "", false, false, false, false, false,
                            "", true, notifId);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        });
    }

    // 7. NotificationController.cancelGeneratedProxy(Context, String, String, int, int)
    private static boolean hookFocusSlotCancel(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                try {
                    VerifierConfig cfg = currentConfig();
                    if (!cfg.mipushObserve && !cfg.mipushPreserveFocus) {
                        return PROCEED;
                    }
                    String pkg = asString(chain.getArg(1));
                    String tag = asString(chain.getArg(2));
                    int notifId = (chain.getArg(3) instanceof Integer) ? (Integer) chain.getArg(3) : 0;
                    int userId = (chain.getArg(4) instanceof Integer) ? (Integer) chain.getArg(4) : 0;
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("tag", tag);
                    payload.put("notificationId", notifId);
                    payload.put("userId", userId);
                    reportMipushEventAsync(pkg, "FOCUS_CANCEL", "focusSlotCancel", "slot=" + notifId,
                            "cancelSlot notifId=" + notifId + " tag=" + nonEmptyOr(tag, "-") + " user=" + userId,
                            payload.toString(), "", false, false, false, false, false,
                            "", true, notifId);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        });
    }

    // 8. XMPushServiceAppIntentDelegate.handleRegisterApp(Intent)
    private static boolean hookAppRegisterIntent(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                try {
                    if (!currentConfig().mipushObserve) {
                        return PROCEED;
                    }
                    Object intentObj = chain.getArg(0);
                    if (!(intentObj instanceof Intent)) {
                        return PROCEED;
                    }
                    Intent intent = (Intent) intentObj;
                    String pkg = safe(intent.getStringExtra("mipush_app_package"));
                    if (pkg.isEmpty()) {
                        pkg = RegistryStore.MIPUSH_PKG;
                    }
                    int envType = intent.getIntExtra("mipush_env_type", -1);
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("envType", envType);
                    payload.put("hasPayload", intent.getByteArrayExtra("mipush_payload") != null);
                    reportMipushEventAsync(pkg, "MIPUSH_REG_REQ", "handleRegisterApp", "env=" + envType,
                            "register request pkg=" + pkg + " env=" + envType,
                            payload.toString(), "", true, false, false, false, false);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        });
    }

    // 9. PushMessageProcessorActionResultSupport.processRegistrationResult(...)
    //    NEVER reads regSecret. ALWAYS masks regId.
    private static boolean hookRegResultProcess(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                try {
                    if (!currentConfig().mipushObserve) {
                        return PROCEED;
                    }
                    Object regRes = chain.getArg(0);
                    if (regRes == null) {
                        return PROCEED;
                    }
                    String pkg = nonEmptyOr(asString(readField(regRes, "packageName")), asString(chain.getArg(1)));
                    long errorCode = readLongField(regRes, "errorCode", -1L);
                    String reason = asString(readField(regRes, "reason"));
                    String regIdRaw = asString(readField(regRes, "regId"));
                    String masked = regIdRaw.isEmpty() ? "" : ProtoWireInspector.maskRegId(regIdRaw);
                    String region = asString(readField(regRes, "region"));

                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    payload.put("errorCode", errorCode);
                    payload.put("reason", reason);
                    payload.put("region", region);
                    payload.put("regIdPresent", !regIdRaw.isEmpty());
                    payload.put("registrationIdMasked", masked);
                    String sum = "pkg=" + pkg + " errorCode=" + errorCode
                            + (masked.isEmpty() ? "" : (" regId=" + masked))
                            + (reason.isEmpty() ? "" : (" reason=" + reason));
                    reportMipushEventAsync(pkg, "MIPUSH_REG_RES", "processRegistrationResult",
                            "code=" + errorCode, sum, payload.toString(),
                            masked, true, false, false, false, false);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        });
    }

    // 10. MiPushIslandPayloadBuilder.build(...) -> Bundle (distinguishes synthetic generated island cards)
    private static boolean hookIslandPayloadBuild(ClassLoader cl, Target t) {
        Method m = loadTargetMethod(cl, t);
        if (m == null) {
            return false;
        }
        return Xp.hookExecutable(m, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                try {
                    if (!currentConfig().mipushObserve || !(result instanceof Bundle)) {
                        return result;
                    }
                    Bundle b = (Bundle) result;
                    String pkg = asString(chain.getArg(2));
                    String focusJson = b.getString(FocusParamInspector.KEY_FOCUS_PARAM, "");
                    JSONObject payload = new JSONObject();
                    payload.put("packageName", pkg);
                    JSONArray keysArr = new JSONArray();
                    for (String k : b.keySet()) {
                        keysArr.put(k);
                    }
                    payload.put("bundleKeys", keysArr);
                    String sum = "synthetic island generated pkg=" + pkg + " keys=" + b.size();
                    if (focusJson != null && !focusJson.isEmpty()) {
                        FocusParamInspector.InspectionResult insp =
                                FocusParamInspector.inspectRaw(focusJson, null, null, "", "");
                        payload.put("focus", new JSONObject(insp.rawJson));
                        sum = sum + " | " + insp.summary;
                    }
                    reportMipushEventAsync(pkg, "ISLAND_GENERATED", "islandPayloadBuild", "synthetic",
                            sum, payload.toString(), "", false, false, false, false, false);
                } catch (Throwable ignored) {
                }
                return result;
            }
        });
    }

    private static JSONObject inspectNotifyResult(Object result, Object builderObj) {
        JSONObject info = new JSONObject();
        try {
            if (result == null) {
                info.put("resultClass", "null");
                info.put("resultLabel", "null");
            } else {
                String clsName = result.getClass().getSimpleName();
                String label = (result instanceof Enum<?>) ? ((Enum<?>) result).name() : clsName;
                info.put("resultClass", clsName);
                info.put("resultLabel", label);
                info.put("resultString", truncate(String.valueOf(result), 240));
            }

            Bundle ex = null;
            String extrasSource = "unavailable";

            // 1. Check result (and superclasses) for a Notification field (newer upstream beta sealed class).
            if (result != null) {
                outer:
                for (Class<?> c = result.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers())
                                && Notification.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object nObj = f.get(result);
                            if (nObj instanceof Notification) {
                                Bundle candidate = ((Notification) nObj).extras;
                                if (candidate != null) {
                                    ex = candidate;
                                    extrasSource = "result.notification";
                                }
                            }
                            break outer;
                        }
                    }
                }
            }

            // 2. Fallback to NotificationCompat.Builder (arg[4], Lye0; in v1.1.5) Bundle field.
            if (ex == null && builderObj != null) {
                outer2:
                for (Class<?> c = builderObj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers())
                                && Bundle.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object bObj = f.get(builderObj);
                            if (bObj instanceof Bundle) {
                                ex = (Bundle) bObj;
                                extrasSource = "builder.mExtras";
                                break outer2;
                            }
                        }
                    }
                }
            }

            // 3. Fallback to any 0-arg method on Builder returning Bundle (getExtras() / d()).
            if (ex == null && builderObj != null) {
                outer3:
                for (Class<?> c = builderObj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!Modifier.isStatic(m.getModifiers())
                                && m.getParameterTypes().length == 0
                                && Bundle.class.isAssignableFrom(m.getReturnType())) {
                            try {
                                m.setAccessible(true);
                                Object bObj = m.invoke(builderObj);
                                if (bObj instanceof Bundle) {
                                    ex = (Bundle) bObj;
                                    extrasSource = "builder.getExtras";
                                    break outer3;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }

            info.put("extrasInspected", ex != null);
            info.put("extrasSource", extrasSource);
            if (ex != null) {
                boolean hasParam = !safe(ex.getString(FocusParamInspector.KEY_FOCUS_PARAM, "")).isEmpty();
                boolean hasCustom = !safe(ex.getString(FocusParamInspector.KEY_FOCUS_PARAM_CUSTOM, "")).isEmpty();
                Bundle pics = ex.getBundle(FocusParamInspector.KEY_FOCUS_PICS);
                boolean hasPics = pics != null && !pics.isEmpty();
                String targetPkg = nonEmptyOr(
                        ex.getString("miui.targetPkg", ""),
                        nonEmptyOr(ex.getString("target_package", ""),
                                ex.getString("xmsf_target_package", "")));
                info.put("finalExtrasHasFocusParam", hasParam);
                info.put("finalExtrasHasFocusCustom", hasCustom);
                info.put("finalExtrasHasFocusPics", hasPics);
                info.put("finalTargetPkg", targetPkg);
                JSONArray picKeyArr = new JSONArray();
                if (pics != null) {
                    for (String k : pics.keySet()) {
                        picKeyArr.put(k);
                    }
                }
                info.put("finalPicCount", picKeyArr.length());
                info.put("finalPicKeys", picKeyArr);
            }
        } catch (Throwable ignored) {
        }
        return info;
    }

    private static Bundle findNotificationExtras(Object result, Object builderObj) {
        try {
            if (result != null) {
                for (Class<?> c = result.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers())
                                && Notification.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object nObj = f.get(result);
                            if (nObj instanceof Notification && ((Notification) nObj).extras != null) {
                                return ((Notification) nObj).extras;
                            }
                            break;
                        }
                    }
                }
            }
            if (builderObj != null) {
                for (Class<?> c = builderObj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers())
                                && Bundle.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            Object bObj = f.get(builderObj);
                            if (bObj instanceof Bundle) {
                                return (Bundle) bObj;
                            }
                        }
                    }
                }
                for (Class<?> c = builderObj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!Modifier.isStatic(m.getModifiers())
                                && m.getParameterTypes().length == 0
                                && Bundle.class.isAssignableFrom(m.getReturnType())) {
                            try {
                                m.setAccessible(true);
                                Object bObj = m.invoke(builderObj);
                                if (bObj instanceof Bundle) {
                                    return (Bundle) bObj;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Bundle extractBoundedFocusPics(Context ctx, Bundle pics) {
        if (pics == null || pics.isEmpty()) {
            return null;
        }
        Bundle out = new Bundle();
        int count = 0;
        int totalBytes = 0;
        try {
            for (String key : pics.keySet()) {
                if (key == null || key.isEmpty() || count >= 3 || totalBytes >= 65536) {
                    break;
                }
                Object obj = pics.get(key);
                Bitmap bmp = null;
                if (obj instanceof Bitmap) {
                    bmp = (Bitmap) obj;
                } else if (obj instanceof Icon && ctx != null) {
                    try {
                        Drawable d = ((Icon) obj).loadDrawable(ctx);
                        if (d instanceof BitmapDrawable) {
                            bmp = ((BitmapDrawable) d).getBitmap();
                        } else if (d != null) {
                            int w = Math.max(1, Math.min(128, d.getIntrinsicWidth()));
                            int h = Math.max(1, Math.min(128, d.getIntrinsicHeight()));
                            Bitmap tmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            Canvas c = new Canvas(tmp);
                            d.setBounds(0, 0, w, h);
                            d.draw(c);
                            bmp = tmp;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (bmp == null || bmp.isRecycled()) {
                    continue;
                }
                Bitmap scaled = bmp;
                int w = bmp.getWidth();
                int h = bmp.getHeight();
                if (w > 128 || h > 128) {
                    float ratio = Math.min(128f / Math.max(1, w), 128f / Math.max(1, h));
                    scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * ratio)),
                            Math.max(1, Math.round(h * ratio)), true);
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                if (!scaled.compress(Bitmap.CompressFormat.PNG, 90, bos)) {
                    continue;
                }
                byte[] bytes = bos.toByteArray();
                if (bytes.length > 0 && bytes.length <= 32768 && totalBytes + bytes.length <= 65536) {
                    out.putByteArray(key, bytes);
                    count++;
                    totalBytes += bytes.length;
                }
            }
        } catch (Throwable ignored) {
        }
        return out.isEmpty() ? null : out;
    }

    private static final class MetaSnapshot {
        String id = "";
        String title = "";
        String description = "";
        int notifyId = 0;
        int passThrough = -1;
        final Map<String, String> extra = new LinkedHashMap<>();
    }

    private static MetaSnapshot readMetaInfo(Object metaInfo) {
        MetaSnapshot snap = new MetaSnapshot();
        if (metaInfo == null) {
            return snap;
        }
        snap.id = asString(readField(metaInfo, "id"));
        snap.title = asString(readField(metaInfo, "title"));
        snap.description = asString(readField(metaInfo, "description"));
        snap.notifyId = readIntField(metaInfo, "notifyId", 0);
        snap.passThrough = readIntField(metaInfo, "passThrough", -1);
        Object exObj = readField(metaInfo, "extra");
        if (exObj instanceof Map) {
            Map<?, ?> rawMap = (Map<?, ?>) exObj;
            for (Map.Entry<?, ?> e : rawMap.entrySet()) {
                if (e.getKey() != null) {
                    snap.extra.put(String.valueOf(e.getKey()),
                            e.getValue() == null ? "" : String.valueOf(e.getValue()));
                }
            }
        }
        return snap;
    }

    private static Object readField(Object obj, String name) {
        if (obj == null || name == null) {
            return null;
        }
        try {
            Field f = obj.getClass().getField(name);
            return f.get(obj);
        } catch (Throwable ignored) {
        }
        for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static int readIntField(Object obj, String name, int fallback) {
        Object v = readField(obj, name);
        return (v instanceof Number) ? ((Number) v).intValue() : fallback;
    }

    private static long readLongField(Object obj, String name, long fallback) {
        Object v = readField(obj, name);
        return (v instanceof Number) ? ((Number) v).longValue() : fallback;
    }

    private static Method loadTargetMethod(ClassLoader cl, Target t) {
        if (t == null || t.className.isEmpty() || t.methodName.isEmpty()) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(t.className, false, cl);
            Class<?>[] params = new Class<?>[t.paramTypes.length];
            for (int i = 0; i < t.paramTypes.length; i++) {
                params[i] = AmapDexKitResolver.loadType(cl, t.paramTypes[i]);
            }
            return Xp.findMethodExact(cls, t.methodName, params);
        } catch (Throwable err) {
            Xp.warn("[MIPUSH] loadTargetMethod failed: " + t.display(), err);
            return null;
        }
    }

    private static String getAppVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static String asString(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String nonEmptyOr(String s, String fallback) {
        return (s != null && !s.isEmpty()) ? s : fallback;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s == null ? "" : s;
        }
        return s.substring(0, max) + "...";
    }
}
