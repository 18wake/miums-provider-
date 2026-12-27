package dev.miums.verifier.xposed;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.miums.verifier.model.VerifierConfig;
import dev.miums.verifier.provider.ControlProvider;
import io.github.libxposed.api.XposedInterface;

/**
 * Virtual HyperOS Super Island capability hooks + local focus notification observer
 * for third-party user apps. Framework-hook only (no DexKit, no Manifest provider conflict).
 *
 * Spoofs ONLY when original system returns missing/false/<=0 AND mipushSpoofFocusCap=true:
 *  - Settings.System("notification_focus_protocol") -> 3 (HyperOS 3 Super Island)
 *  - ContentResolver.call("miui.statusbar.notification.public", "canShowFocus", ...) -> Bundle(canShowFocus=true)
 * Also observes NotificationManager.notify(...) for local miui.focus.param / miui.focus.param.custom.
 */
final class FocusCapHooks {

    private static final String KEY_FOCUS_PROTOCOL = "notification_focus_protocol";
    private static final String FOCUS_AUTH = "miui.statusbar.notification.public";
    private static final String METHOD_CAN_SHOW_FOCUS = "canShowFocus";
    private static final int PROTOCOL_HYPEROS_3 = 3;

    private static final long CONFIG_TTL_MS = 2000L;
    private static final long PROBE_THROTTLE_MS = 5000L;

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final ExecutorService TELEMETRY_EXEC = Executors.newSingleThreadExecutor();
    private static final ConcurrentHashMap<String, Long> LAST_PROBE_MS = new ConcurrentHashMap<>();

    private static volatile Context sAppCtx;
    private static volatile String sPkg = "";
    private static volatile VerifierConfig sCachedConfig = VerifierConfig.disabled();
    private static volatile long sLastConfigFetchMs = 0L;

    private FocusCapHooks() {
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
        } catch (Throwable ignored) {
        }
        return VerifierConfig.disabled();
    }

    private static VerifierConfig currentConfig() {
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

    static void install(final Context appCtx, final String pkg, final String processName,
                        final VerifierConfig initialCfg) {
        sAppCtx = appCtx;
        sPkg = pkg == null ? "" : pkg;
        sCachedConfig = initialCfg;
        sLastConfigFetchMs = SystemClock.elapsedRealtime();
        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }

        int hookedSettings = hookSettingsSystem();
        int hookedResolver = hookContentResolver();
        int hookedNotify = hookNotificationManager();

        JSONObject targets = new JSONObject();
        try {
            targets.put("settings_focus_protocol", hookedSettings + " hooks");
            targets.put("resolver_can_show_focus", hookedResolver + " hooks");
            targets.put("notif_manager_local_focus", hookedNotify + " hooks");
        } catch (Throwable ignored) {
        }

        int total = hookedSettings + hookedResolver + hookedNotify;
        Xp.log("[FOCUS_CAP] installed in " + sPkg + " (" + total + " framework hooks)");
        reportHeartbeatAsync(appCtx, sPkg, processName, "FOCUS_CAP_ACTIVE (" + total + " hooks)",
                "FRAMEWORK_HOOK_ONLY", targets.toString());
    }

    private static int hookSettingsSystem() {
        int n = 0;
        if (Xp.hookMethod(Settings.System.class, "getInt",
                new Class<?>[]{ContentResolver.class, String.class, int.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) throws Throwable {
                        if (!KEY_FOCUS_PROTOCOL.equals(chain.getArg(1))) {
                            return PROCEED;
                        }
                        Object orig = chain.proceed();
                        int val = (orig instanceof Integer) ? (Integer) orig : 0;
                        if (val >= 1) {
                            reportProbeThrottled("Settings.getInt(def)", false, String.valueOf(val), String.valueOf(val));
                            return orig;
                        }
                        if (currentConfig().mipushSpoofFocusCap) {
                            reportProbeThrottled("Settings.getInt(def)", true, String.valueOf(val), String.valueOf(PROTOCOL_HYPEROS_3));
                            return PROTOCOL_HYPEROS_3;
                        }
                        return orig;
                    }
                })) {
            n++;
        }

        if (Xp.hookMethod(Settings.System.class, "getInt",
                new Class<?>[]{ContentResolver.class, String.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) throws Throwable {
                        if (!KEY_FOCUS_PROTOCOL.equals(chain.getArg(1))) {
                            return PROCEED;
                        }
                        try {
                            Object orig = chain.proceed();
                            int val = (orig instanceof Integer) ? (Integer) orig : 0;
                            if (val >= 1) {
                                reportProbeThrottled("Settings.getInt", false, String.valueOf(val), String.valueOf(val));
                                return orig;
                            }
                            if (currentConfig().mipushSpoofFocusCap) {
                                reportProbeThrottled("Settings.getInt", true, String.valueOf(val), String.valueOf(PROTOCOL_HYPEROS_3));
                                return PROTOCOL_HYPEROS_3;
                            }
                            return orig;
                        } catch (Settings.SettingNotFoundException ex) {
                            if (currentConfig().mipushSpoofFocusCap) {
                                reportProbeThrottled("Settings.getInt", true, "NOT_FOUND", String.valueOf(PROTOCOL_HYPEROS_3));
                                return PROTOCOL_HYPEROS_3;
                            }
                            throw ex;
                        }
                    }
                })) {
            n++;
        }

        if (Xp.hookMethod(Settings.System.class, "getString",
                new Class<?>[]{ContentResolver.class, String.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) throws Throwable {
                        if (!KEY_FOCUS_PROTOCOL.equals(chain.getArg(1))) {
                            return PROCEED;
                        }
                        Object orig = chain.proceed();
                        String s = orig == null ? "" : String.valueOf(orig).trim();
                        if (!s.isEmpty() && !"0".equals(s)) {
                            reportProbeThrottled("Settings.getString", false, s, s);
                            return orig;
                        }
                        if (currentConfig().mipushSpoofFocusCap) {
                            reportProbeThrottled("Settings.getString", true, s.isEmpty() ? "null" : s, String.valueOf(PROTOCOL_HYPEROS_3));
                            return String.valueOf(PROTOCOL_HYPEROS_3);
                        }
                        return orig;
                    }
                })) {
            n++;
        }
        return n;
    }

    private static int hookContentResolver() {
        int n = 0;
        if (Xp.hookMethod(ContentResolver.class, "call",
                new Class<?>[]{Uri.class, String.class, String.class, Bundle.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) throws Throwable {
                        Object uriObj = chain.getArg(0);
                        String method = (chain.getArg(1) instanceof String) ? (String) chain.getArg(1) : "";
                        if (!(uriObj instanceof Uri)
                                || !FOCUS_AUTH.equals(((Uri) uriObj).getAuthority())
                                || !METHOD_CAN_SHOW_FOCUS.equals(method)) {
                            return PROCEED;
                        }
                        return handleCanShowFocusCall(chain, "ContentResolver.call(Uri)");
                    }
                })) {
            n++;
        }

        if (Xp.hookMethod(ContentResolver.class, "call",
                new Class<?>[]{String.class, String.class, String.class, Bundle.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) throws Throwable {
                        String auth = (chain.getArg(0) instanceof String) ? (String) chain.getArg(0) : "";
                        String method = (chain.getArg(1) instanceof String) ? (String) chain.getArg(1) : "";
                        if (!FOCUS_AUTH.equals(auth) || !METHOD_CAN_SHOW_FOCUS.equals(method)) {
                            return PROCEED;
                        }
                        return handleCanShowFocusCall(chain, "ContentResolver.call(String)");
                    }
                })) {
            n++;
        }
        return n;
    }

    private static Object handleCanShowFocusCall(XposedInterface.Chain chain, String apiName) throws Throwable {
        Object origObj = null;
        Throwable origErr = null;
        try {
            origObj = chain.proceed();
        } catch (Throwable t) {
            origErr = t;
        }
        if (origErr == null && origObj instanceof Bundle
                && ((Bundle) origObj).getBoolean(METHOD_CAN_SHOW_FOCUS, false)) {
            reportProbeThrottled(apiName, false, "true", "true");
            return origObj;
        }
        if (currentConfig().mipushSpoofFocusCap) {
            String rawState = origErr != null
                    ? origErr.getClass().getSimpleName()
                    : (origObj instanceof Bundle ? "false" : "null");
            Bundle fake = new Bundle();
            fake.putBoolean(METHOD_CAN_SHOW_FOCUS, true);
            reportProbeThrottled(apiName, true, rawState, "true");
            return fake;
        }
        if (origErr != null) {
            throw origErr;
        }
        return origObj;
    }

    private static int hookNotificationManager() {
        int hooked = 0;
        if (Xp.hookMethod(NotificationManager.class, "notify",
                new Class<?>[]{String.class, int.class, Notification.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) {
                        try {
                            if (!currentConfig().mipushSpoofFocusCap) {
                                return PROCEED;
                            }
                            Object nObj = chain.getArg(2);
                            if (!(nObj instanceof Notification)) {
                                return PROCEED;
                            }
                            Notification n = (Notification) nObj;
                            Bundle ex = n.extras;
                            if (ex == null) {
                                return PROCEED;
                            }
                            String focusParam = ex.getString(FocusParamInspector.KEY_FOCUS_PARAM, "");
                            String focusCustom = ex.getString(FocusParamInspector.KEY_FOCUS_PARAM_CUSTOM, "");
                            if ((focusParam == null || focusParam.trim().isEmpty())
                                    && (focusCustom == null || focusCustom.trim().isEmpty())) {
                                return PROCEED;
                            }
                            Map<String, String> picEntries = new LinkedHashMap<>();
                            Bundle pics = ex.getBundle(FocusParamInspector.KEY_FOCUS_PICS);
                            if (pics != null) {
                                for (String k : pics.keySet()) {
                                    picEntries.put(k, "");
                                }
                            }
                            String nTitle = charSeq(ex.getCharSequence(Notification.EXTRA_TITLE));
                            String nText = charSeq(ex.getCharSequence(Notification.EXTRA_TEXT));
                            FocusParamInspector.InspectionResult insp =
                                    FocusParamInspector.inspectRaw(focusParam, focusCustom, picEntries, nTitle, nText);
                            String tag = (chain.getArg(0) instanceof String) ? (String) chain.getArg(0) : "";
                            int notifId = (chain.getArg(1) instanceof Integer) ? (Integer) chain.getArg(1) : 0;

                            JSONObject payload = new JSONObject();
                            payload.put("packageName", sPkg);
                            payload.put("notificationTag", tag);
                            payload.put("notificationId", notifId);
                            payload.put("focus", new JSONObject(insp.rawJson));

                            Bundle feedExtras = new Bundle();
                            feedExtras.putString("rawFocusParam", focusParam == null ? "" : focusParam);
                            feedExtras.putString("rawFocusCustom", focusCustom == null ? "" : focusCustom);
                            feedExtras.putString("notifTitle", nTitle);
                            feedExtras.putString("notifText", nText);
                            feedExtras.putString("postOwner", "local");
                            feedExtras.putBoolean("nativePostedToTarget", true);
                            feedExtras.putInt("notificationId", notifId);
                            Bundle bins = extractBoundedFocusPics(sAppCtx, pics);
                            if (bins != null && !bins.isEmpty()) {
                                feedExtras.putBundle("picBinaries", bins);
                            }

                            String eventTag = insp.scene.isEmpty() ? insp.protocolShape : insp.scene;
                            String sum = "local notify id=" + notifId + " | " + insp.summary;
                            reportEventAsync("LOCAL_FOCUS_NOTIFY", "NotificationManager.notify",
                                    eventTag, sum, payload.toString(), true, false, false, notifId, feedExtras);
                        } catch (Throwable ignored) {
                        }
                        return PROCEED;
                    }
                })) {
            hooked++;
        }

        if (Xp.hookMethod(NotificationManager.class, "cancel",
                new Class<?>[]{String.class, int.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) {
                        try {
                            if (!currentConfig().mipushSpoofFocusCap) {
                                return PROCEED;
                            }
                            String tag = (chain.getArg(0) instanceof String) ? (String) chain.getArg(0) : "";
                            int notifId = (chain.getArg(1) instanceof Integer) ? (Integer) chain.getArg(1) : 0;
                            if (notifId != 0) {
                                JSONObject payload = new JSONObject();
                                payload.put("packageName", sPkg);
                                payload.put("notificationTag", tag);
                                payload.put("notificationId", notifId);
                                reportEventAsync("LOCAL_FOCUS_CANCEL", "NotificationManager.cancel",
                                        "id=" + notifId, "local cancel id=" + notifId,
                                        payload.toString(), false, false, true, notifId, null);
                            }
                        } catch (Throwable ignored) {
                        }
                        return PROCEED;
                    }
                })) {
            hooked++;
        }

        if (Xp.hookMethod(NotificationManager.class, "cancel",
                new Class<?>[]{int.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) {
                        try {
                            if (!currentConfig().mipushSpoofFocusCap) {
                                return PROCEED;
                            }
                            int notifId = (chain.getArg(0) instanceof Integer) ? (Integer) chain.getArg(0) : 0;
                            if (notifId != 0) {
                                JSONObject payload = new JSONObject();
                                payload.put("packageName", sPkg);
                                payload.put("notificationId", notifId);
                                reportEventAsync("LOCAL_FOCUS_CANCEL", "NotificationManager.cancel",
                                        "id=" + notifId, "local cancel id=" + notifId,
                                        payload.toString(), false, false, true, notifId, null);
                            }
                        } catch (Throwable ignored) {
                        }
                        return PROCEED;
                    }
                })) {
            hooked++;
        }
        return hooked;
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

    private static void reportProbeThrottled(String api, boolean spoofed, String originalVal, String returnedVal) {
        String key = api + "|" + spoofed;
        long now = SystemClock.elapsedRealtime();
        Long prev = LAST_PROBE_MS.get(key);
        if (prev != null && now - prev < PROBE_THROTTLE_MS) {
            return;
        }
        LAST_PROBE_MS.put(key, now);
        try {
            JSONObject payload = new JSONObject();
            payload.put("packageName", sPkg);
            payload.put("api", api);
            payload.put("spoofed", spoofed);
            payload.put("originalValue", originalVal);
            payload.put("returnedValue", returnedVal);
            String sum = api + " orig=" + originalVal + " → ret=" + returnedVal
                    + (spoofed ? " (spoofed)" : " (native)");
            reportEventAsync("FOCUS_CAP_PROBE", api, spoofed ? "spoofed" : "native",
                    sum, payload.toString(), false, true);
        } catch (Throwable ignored) {
        }
    }

    private static void reportHeartbeatAsync(final Context ctx, final String pkg, final String processName,
                                             final String mode, final String dexKitStatus, final String targetsJson) {
        final String appVer = getAppVersion(ctx);
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("pkg", pkg);
                    extras.putString("processName", processName);
                    extras.putString("appVersion", appVer);
                    extras.putString("mode", mode);
                    extras.putString("dexKitStatus", dexKitStatus);
                    extras.putString("targetsJson", targetsJson == null ? "{}" : targetsJson);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_HEARTBEAT, null, extras);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void reportEventAsync(final String kind, final String method, final String tag,
                                         final String summary, final String rawPayload,
                                         final boolean isFocusHit, final boolean isProbe) {
        reportEventAsync(kind, method, tag, summary, rawPayload, isFocusHit, isProbe, false, 0, null);
    }

    private static void reportEventAsync(final String kind, final String method, final String tag,
                                         final String summary, final String rawPayload,
                                         final boolean isFocusHit, final boolean isProbe,
                                         final boolean isCancel, final int notificationId,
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
                    extras.putString("targetPkg", sPkg);
                    extras.putString("kind", kind);
                    extras.putString("method", method);
                    extras.putString("tag", tag);
                    extras.putString("summary", summary);
                    extras.putString("rawPayload", rawPayload);
                    extras.putString("maskedRegId", "");
                    extras.putBoolean("isRegEvent", false);
                    extras.putBoolean("isDownlinkEvent", false);
                    extras.putBoolean("isFocusHit", isFocusHit);
                    extras.putBoolean("isPreserved", false);
                    extras.putBoolean("isProbe", isProbe);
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

    private static String getAppVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static String charSeq(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }
}
