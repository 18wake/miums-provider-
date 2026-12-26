package dev.miums.verifier.xposed;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import dev.miums.verifier.model.RegistryStore;
import dev.miums.verifier.model.VerifierConfig;
import dev.miums.verifier.provider.ControlProvider;
import io.github.libxposed.api.XposedInterface;

/**
 * Purely read-only CH5_OPUSH observer for com.coloros.mcs.
 * NEVER modifies OPush return values, registration flow, ACKs, or auth inputs.
 * Strict secrecy rules:
 *  - registrationId is ALWAYS masked via ProtoWireInspector.maskRegId before logging/IPC.
 *  - appKey / appSecret are NEVER read or recorded.
 *  - AES session key (only when opushDecryptNonCh1=true) stays strictly in-memory and is
 *    never logged, exported, or placed into Bundles/SP/JSON.
 */
final class OPushHooks {

    private static final long CONFIG_TTL_MS = 2000L;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final ExecutorService TELEMETRY_EXEC = Executors.newSingleThreadExecutor();

    private static volatile Context sAppCtx;
    private static volatile VerifierConfig sCachedConfig = VerifierConfig.disabled();
    private static volatile long sLastConfigFetchMs = 0L;

    // Strictly in-memory session key buffer for optional read-only non-ch1 decryption probes.
    private static final Object KEY_LOCK = new Object();
    private static byte[] sLastSessionKey = null;

    private OPushHooks() {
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
                if (!cfg.opushDecryptNonCh1) {
                    clearSessionKey();
                }
                return cfg;
            }
        } catch (Throwable t) {
            Xp.log("[OPUSH] getConfig failed: " + t.getClass().getSimpleName());
        }
        clearSessionKey();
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

    private static void clearSessionKey() {
        synchronized (KEY_LOCK) {
            if (sLastSessionKey != null) {
                Arrays.fill(sLastSessionKey, (byte) 0);
                sLastSessionKey = null;
            }
        }
    }

    private static void updateSessionKey(byte[] candidate, boolean allowed) {
        if (!allowed) {
            clearSessionKey();
            return;
        }
        if (candidate == null || (candidate.length != 16 && candidate.length != 24 && candidate.length != 32)) {
            return;
        }
        byte[] copy = Arrays.copyOf(candidate, candidate.length);
        synchronized (KEY_LOCK) {
            if (sLastSessionKey != null) {
                Arrays.fill(sLastSessionKey, (byte) 0);
            }
            sLastSessionKey = copy;
        }
    }

    private static byte[] copySessionKey(boolean allowed) {
        if (!allowed) {
            clearSessionKey();
            return null;
        }
        synchronized (KEY_LOCK) {
            if (sLastSessionKey == null) {
                return null;
            }
            return Arrays.copyOf(sLastSessionKey, sLastSessionKey.length);
        }
    }

    static void reportHeartbeatAsync(final Context ctx, final String processName, final String mode,
                                     final String dexKitStatus, final String targetsJson) {
        final String appVer = getAppVersion(ctx);
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("pkg", RegistryStore.OPUSH_PKG);
                    extras.putString("processName", processName);
                    extras.putString("appVersion", appVer);
                    extras.putString("mode", mode);
                    extras.putString("dexKitStatus", dexKitStatus);
                    extras.putString("targetsJson", targetsJson == null ? "{}" : targetsJson);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_HEARTBEAT, null, extras);
                } catch (Throwable t) {
                    Xp.log("[OPUSH] heartbeat report failed: " + t.getClass().getSimpleName());
                }
            }
        });
    }

    private static void reportOpushEventAsync(final String targetPkg,
                                              final String kind,
                                              final String method,
                                              final String tag,
                                              final String summary,
                                              final String rawPayload,
                                              final String maskedRegId,
                                              final boolean isRegEvent,
                                              final boolean isDownlinkEvent,
                                              final boolean isFluidCloudHit,
                                              final boolean isSkipOrReject) {
        final Context ctx = sAppCtx;
        if (ctx == null) {
            return;
        }
        TELEMETRY_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Bundle extras = new Bundle();
                    extras.putString("targetPkg", nonEmptyOr(targetPkg, RegistryStore.OPUSH_PKG));
                    extras.putString("kind", safe(kind));
                    extras.putString("method", safe(method));
                    extras.putString("tag", safe(tag));
                    extras.putString("summary", safe(summary));
                    extras.putString("rawPayload", safe(rawPayload));
                    extras.putString("maskedRegId", safe(maskedRegId));
                    extras.putBoolean("isRegEvent", isRegEvent);
                    extras.putBoolean("isDownlinkEvent", isDownlinkEvent);
                    extras.putBoolean("isFluidCloudHit", isFluidCloudHit);
                    extras.putBoolean("isSkipOrReject", isSkipOrReject);
                    ctx.getContentResolver().call(ControlProvider.URI,
                            ControlProvider.METHOD_REPORT_OPUSH_EVENT, null, extras);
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
                    OPushDexKitResolver.Result res = OPushDexKitResolver.resolve(appCtx, xp);
                    int hooked = installResolvedHooks(cl, res);
                    String mode = "LSP_ACTIVE (" + hooked + " hooks, read-only)";
                    reportHeartbeatAsync(appCtx, processName, mode, res.status, res.toSummaryJson());
                    Xp.log("OPushHooks installed: " + mode + " dexkit=" + res.status);
                } catch (Throwable t) {
                    Xp.warn("OPushHooks install failed", t);
                    reportHeartbeatAsync(appCtx, processName, "INSTALL_ERROR",
                            t.getClass().getSimpleName() + ": " + t.getMessage(), "{}");
                }
            }
        });
    }

    private static int installResolvedHooks(ClassLoader cl, OPushDexKitResolver.Result res) {
        int hooked = 0;

        // 1. McsDownlinkCodec.readPublish(InputStream, int) -> Publish
        Method mReadPublish = AmapDexKitResolver.loadMethod(cl, res.targets.get("read_publish"));
        if (mReadPublish != null && Xp.hookExecutable(mReadPublish, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                VerifierConfig cfg = currentConfig();
                if (!cfg.anyOpushHookEnabled() || result == null) {
                    return result;
                }
                try {
                    int channelId = readIntField(result, "channelId", -1);
                    int messageType = readIntField(result, "messageType", -1);
                    int header = readIntField(result, "header", -1);
                    byte[] rawPayload = readByteArrayField(result, "payload");
                    // Copy immediately before Publish.close() calls Arrays.fill(payload, 0).
                    byte[] payloadCopy = rawPayload == null ? new byte[0] : Arrays.copyOf(rawPayload, rawPayload.length);

                    if (channelId == 1 && messageType == 1 && payloadCopy.length <= 8) {
                        return result; // Skip tiny heartbeat/control frames
                    }

                    if (channelId != 1) {
                        JSONObject o = new JSONObject();
                        o.put("channelId", channelId);
                        o.put("messageType", messageType);
                        o.put("header", header);
                        o.put("payloadLen", payloadCopy.length);
                        o.put("preview", ProtoWireInspector.previewBytes(payloadCopy, 512, 96));

                        String decryptNote = "";
                        if (cfg.opushDecryptNonCh1 && payloadCopy.length >= 16 && payloadCopy.length % 16 == 0) {
                            byte[] keyCopy = copySessionKey(true);
                            if (keyCopy != null) {
                                byte[] plain = null;
                                try {
                                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                                    cipher.init(Cipher.DECRYPT_MODE,
                                            new SecretKeySpec(keyCopy, "AES"),
                                            new IvParameterSpec(keyCopy));
                                    plain = cipher.doFinal(payloadCopy);
                                    ProtoWireInspector.EnvelopeInspection env =
                                            ProtoWireInspector.inspectEnvelope(plain);
                                    o.put("decryptProbe", "OK");
                                    o.put("decryptedEnvelope", new JSONObject(env.json));
                                    decryptNote = " [decrypt=OK " + env.summary + "]";
                                } catch (Throwable t) {
                                    o.put("decryptProbe", "FAIL:" + t.getClass().getSimpleName());
                                    decryptNote = " [decrypt=FAIL]";
                                } finally {
                                    Arrays.fill(keyCopy, (byte) 0);
                                    if (plain != null) {
                                        Arrays.fill(plain, (byte) 0);
                                    }
                                }
                            } else {
                                o.put("decryptProbe", "NO_SESSION_KEY");
                                decryptNote = " [decrypt=NO_KEY]";
                            }
                        }

                        reportOpushEventAsync(RegistryStore.OPUSH_PKG, "NON_CH1",
                                "readPublish", "ch=" + channelId + ",mt=" + messageType,
                                "非1通道帧 ch=" + channelId + " mt=" + messageType
                                        + " len=" + payloadCopy.length + decryptNote,
                                o.toString(), "", false, true, false, false);
                    } else if (cfg.opushObserve && messageType != 1) {
                        JSONObject o = new JSONObject();
                        o.put("channelId", channelId);
                        o.put("messageType", messageType);
                        o.put("header", header);
                        o.put("payloadLen", payloadCopy.length);
                        reportOpushEventAsync(RegistryStore.OPUSH_PKG, "PUBLISH",
                                "readPublish", "ch=1,mt=" + messageType,
                                "下行帧 ch=1 mt=" + messageType + " len=" + payloadCopy.length,
                                o.toString(), "", false, true, false, false);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            }
        })) {
            hooked++;
        }

        // 2. SessionCrypto.aes(int mode, byte[] key, byte[] iv, byte[] input)
        //    In-memory session key capture ONLY when opushDecryptNonCh1 is enabled.
        Method mSessionAes = AmapDexKitResolver.loadMethod(cl, res.targets.get("session_aes"));
        if (mSessionAes != null && Xp.hookExecutable(mSessionAes, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                VerifierConfig cfg = currentConfig();
                if (!cfg.opushDecryptNonCh1) {
                    clearSessionKey();
                    return PROCEED;
                }
                Object modeObj = chain.getArg(0);
                Object keyObj = chain.getArg(1);
                if (modeObj instanceof Integer && (Integer) modeObj == Cipher.DECRYPT_MODE
                        && keyObj instanceof byte[]) {
                    updateSessionKey((byte[]) keyObj, true);
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 3. SessionCrypto.decrypt(byte[] key, byte[] iv, byte[] ciphertext)
        Method mSessionDecrypt = AmapDexKitResolver.loadMethod(cl, res.targets.get("session_decrypt"));
        if (mSessionDecrypt != null && Xp.hookExecutable(mSessionDecrypt, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                VerifierConfig cfg = currentConfig();
                if (!cfg.opushDecryptNonCh1) {
                    clearSessionKey();
                    return PROCEED;
                }
                Object keyObj = chain.getArg(0);
                if (keyObj instanceof byte[]) {
                    updateSessionKey((byte[]) keyObj, true);
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 4. CnNotificationReceipt.receive(Context, byte[] key, byte[] encrypted, int cursor)
        Method mReceiveEnc = AmapDexKitResolver.loadMethod(cl, res.targets.get("receive_encrypted"));
        if (mReceiveEnc != null && Xp.hookExecutable(mReceiveEnc, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                VerifierConfig cfg = currentConfig();
                if (!cfg.opushDecryptNonCh1) {
                    clearSessionKey();
                    return PROCEED;
                }
                Object keyObj = chain.getArg(1);
                if (keyObj instanceof byte[]) {
                    updateSessionKey((byte[]) keyObj, true);
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 5. McsPushEnvelope.decode(byte[])
        boolean envelopeHooked = false;
        Method mEnvDecode = AmapDexKitResolver.loadMethod(cl, res.targets.get("envelope_decode"));
        if (mEnvDecode != null && Xp.hookExecutable(mEnvDecode, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                Object arg0 = chain.getArg(0);
                if (arg0 instanceof byte[]) {
                    byte[] copy = Arrays.copyOf((byte[]) arg0, ((byte[]) arg0).length);
                    ProtoWireInspector.EnvelopeInspection ins = ProtoWireInspector.inspectEnvelope(copy);
                    boolean anomaly = ins.hasSkippedVariants || ins.hasUnsupportedTypes;
                    reportOpushEventAsync(RegistryStore.OPUSH_PKG,
                            anomaly ? "ENV_ANOMALY" : "ENVELOPE",
                            "McsPushEnvelope.decode",
                            anomaly ? "skipped/unsupported" : ("msgs=" + ins.messageCount),
                            ins.summary, ins.json, "",
                            false, true, false, anomaly);
                }
                return PROCEED;
            }
        })) {
            hooked++;
            envelopeHooked = true;
        }

        // 6. CnNotificationReceipt.receivePlaintext(Context, byte[] plaintext, int cursor)
        //    Fallback only when envelope_decode was missed.
        final boolean hasEnvelopeHook = envelopeHooked;
        Method mReceivePlain = AmapDexKitResolver.loadMethod(cl, res.targets.get("receive_plaintext"));
        if (mReceivePlain != null && Xp.hookExecutable(mReceivePlain, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (hasEnvelopeHook || !currentConfig().opushObserve) {
                    return PROCEED;
                }
                Object arg1 = chain.getArg(1);
                if (arg1 instanceof byte[]) {
                    // Copy immediately before finally zeros plaintext.
                    byte[] copy = Arrays.copyOf((byte[]) arg1, ((byte[]) arg1).length);
                    ProtoWireInspector.EnvelopeInspection ins = ProtoWireInspector.inspectEnvelope(copy);
                    boolean anomaly = ins.hasSkippedVariants || ins.hasUnsupportedTypes;
                    reportOpushEventAsync(RegistryStore.OPUSH_PKG,
                            anomaly ? "ENV_ANOMALY" : "ENVELOPE",
                            "receivePlaintext",
                            "cursor=" + chain.getArg(2),
                            ins.summary, ins.json, "",
                            false, true, false, anomaly);
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 7. McsDataMessage.decode(byte[]) — copy BEFORE field 22/23 zeroing or field 15 throw
        Method mDataDecode = AmapDexKitResolver.loadMethod(cl, res.targets.get("data_decode"));
        if (mDataDecode != null && Xp.hookExecutable(mDataDecode, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                Object arg0 = chain.getArg(0);
                if (arg0 instanceof byte[]) {
                    byte[] copy = Arrays.copyOf((byte[]) arg0, ((byte[]) arg0).length);
                    ProtoWireInspector.DataInspection ins = ProtoWireInspector.inspectDataMessage(copy);
                    String kind = ins.isFluidCloudHit ? "FLUID_DATA"
                            : ((ins.hasSpecialPayload || ins.hasRouting) ? "DATA_SPECIAL" : "DATA");
                    String tag = !ins.fluidCloudProtocol.isEmpty()
                            ? ins.fluidCloudProtocol
                            : ("type=" + ins.messageType);
                    reportOpushEventAsync(ins.targetPackage, kind, "McsDataMessage.decode", tag,
                            ins.summary, ins.json, ins.maskedRegId,
                            false, true, ins.isFluidCloudHit, false);
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 8. McsNotificationMessage.decode(byte[])
        Method mNotifDecode = AmapDexKitResolver.loadMethod(cl, res.targets.get("notif_decode"));
        if (mNotifDecode != null && Xp.hookExecutable(mNotifDecode, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                Object arg0 = chain.getArg(0);
                if (arg0 instanceof byte[]) {
                    byte[] copy = Arrays.copyOf((byte[]) arg0, ((byte[]) arg0).length);
                    ProtoWireInspector.NotificationInspection ins =
                            ProtoWireInspector.inspectNotificationMessage(copy);
                    String kind = ins.isFluidCloudHit ? "FLUID_NOTIF" : "NOTIF";
                    String tag = !ins.channelId.isEmpty() ? ins.channelId : ins.firstClassify;
                    reportOpushEventAsync(ins.targetPackage, kind, "McsNotificationMessage.decode", tag,
                            ins.summary, ins.json, ins.maskedRegId,
                            false, true, ins.isFluidCloudHit, false);
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 9. AppRegistrationResponse.parse(int httpStatus, String rawBody)
        //    NEVER log rawBody (contains unmasked registrationId).
        Method mRegParse = AmapDexKitResolver.loadMethod(cl, res.targets.get("reg_parse"));
        if (mRegParse != null && Xp.hookExecutable(mRegParse, new Xp.MethodHook() {
            @Override
            protected Object after(XposedInterface.Chain chain, Object result) {
                if (!currentConfig().opushObserve || result == null) {
                    return result;
                }
                try {
                    int httpStatus = chain.getArg(0) instanceof Integer ? (Integer) chain.getArg(0) : -1;
                    boolean accepted = readBooleanField(result, "accepted", false);
                    int code = readIntField(result, "code", -1);
                    String errHints = readStringField(result, "errorHints");
                    String rawRegId = readStringField(result, "registrationId");
                    String masked = ProtoWireInspector.maskRegId(rawRegId);

                    JSONObject o = new JSONObject();
                    o.put("httpStatus", httpStatus);
                    o.put("accepted", accepted);
                    o.put("code", code);
                    if (!errHints.isEmpty()) {
                        o.put("errorHints", errHints);
                    }
                    if (!masked.isEmpty()) {
                        o.put("registrationIdMasked", masked);
                    }
                    String sum = "http=" + httpStatus + " accepted=" + accepted + " code=" + code
                            + (masked.isEmpty() ? "" : (" regId=" + masked));
                    reportOpushEventAsync(RegistryStore.OPUSH_PKG, "REG_HTTP",
                            "AppRegistrationResponse.parse", "http=" + httpStatus + ",code=" + code,
                            sum, o.toString(), masked, true, false, false, !accepted);
                } catch (Throwable ignored) {
                }
                return result;
            }
        })) {
            hooked++;
        }

        // 10. RegistrationCallbackFrame.encodeCommand(Context, Bundle, int command, int code, String content, ...)
        //     NEVER read appKey or appSecret from Bundle.
        boolean regEncodeHooked = false;
        Method mRegEncode = AmapDexKitResolver.loadMethod(cl, res.targets.get("reg_callback_encode"));
        if (mRegEncode != null && Xp.hookExecutable(mRegEncode, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    Bundle req = chain.getArg(1) instanceof Bundle ? (Bundle) chain.getArg(1) : null;
                    String appPkg = req != null ? safe(req.getString("appPackage", "")) : "";
                    String miniPkg = req != null ? safe(req.getString("miniProgramPkg", "")) : "";
                    int command = chain.getArg(2) instanceof Integer ? (Integer) chain.getArg(2) : -1;
                    int code = chain.getArg(3) instanceof Integer ? (Integer) chain.getArg(3) : -1;
                    String rawContent = chain.getArg(4) instanceof String ? (String) chain.getArg(4) : "";

                    boolean isRegIdContent = (command == 12289)
                            || (!rawContent.isEmpty() && !rawContent.startsWith("APP_") && rawContent.length() > 12);
                    String safeContent = isRegIdContent ? ProtoWireInspector.maskRegId(rawContent) : rawContent;
                    String maskedRegId = command == 12289 ? safeContent : "";

                    JSONObject o = new JSONObject();
                    o.put("appPackage", appPkg);
                    if (!miniPkg.isEmpty()) {
                        o.put("miniProgramPkg", miniPkg);
                    }
                    o.put("command", command);
                    o.put("code", code);
                    o.put(isRegIdContent ? "contentMasked" : "content", safeContent);

                    String target = looksLikePackageName(appPkg) ? appPkg : RegistryStore.OPUSH_PKG;
                    String sum = "app=" + target + " cmd=" + command + " code=" + code
                            + (safeContent.isEmpty() ? "" : (" content=" + safeContent));
                    reportOpushEventAsync(target, "REG_CB",
                            "RegistrationCallbackFrame.encodeCommand",
                            "cmd=" + command + ",code=" + code,
                            sum, o.toString(), maskedRegId, true, false, false, command == 12287);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
            regEncodeHooked = true;
        }

        // 11. SdkRegistrationCallback.deliverFromService(Context, Bundle) — fallback if encodeCommand missed
        final boolean hasRegEncodeHook = regEncodeHooked;
        Method mRegCb = AmapDexKitResolver.loadMethod(cl, res.targets.get("reg_callback"));
        if (mRegCb != null && Xp.hookExecutable(mRegCb, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (hasRegEncodeHook || !currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    Bundle req = chain.getArg(1) instanceof Bundle ? (Bundle) chain.getArg(1) : null;
                    String appPkg = req != null ? safe(req.getString("appPackage", "")) : "";
                    String miniPkg = req != null ? safe(req.getString("miniProgramPkg", "")) : "";
                    JSONObject o = new JSONObject();
                    o.put("appPackage", appPkg);
                    if (!miniPkg.isEmpty()) {
                        o.put("miniProgramPkg", miniPkg);
                    }
                    String target = looksLikePackageName(appPkg) ? appPkg : RegistryStore.OPUSH_PKG;
                    reportOpushEventAsync(target, "REG_CB", "deliverFromService", "callback",
                            "OPush 注册回调派发 app=" + target, o.toString(), "",
                            true, false, false, false);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 12. ServiceEventLog.recordPushRejected(Context, String app, int seq, int cursor, String reason)
        Method mRejected = AmapDexKitResolver.loadMethod(cl, res.targets.get("record_push_rejected"));
        if (mRejected != null && Xp.hookExecutable(mRejected, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    String app = safe(chain.getArg(1) == null ? "" : String.valueOf(chain.getArg(1)));
                    int seq = chain.getArg(2) instanceof Integer ? (Integer) chain.getArg(2) : -1;
                    int cursor = chain.getArg(3) instanceof Integer ? (Integer) chain.getArg(3) : -1;
                    String reason = safe(chain.getArg(4) == null ? "" : String.valueOf(chain.getArg(4)));
                    String target = looksLikePackageName(app) ? app : RegistryStore.OPUSH_PKG;
                    boolean isFluid = isFluidCloudPkg(target);

                    JSONObject o = new JSONObject();
                    o.put("app", app);
                    o.put("seq", seq);
                    o.put("cursor", cursor);
                    o.put("reason", reason);
                    reportOpushEventAsync(target, isFluid ? "FLUID_REJECT" : "REJECT",
                            "recordPushRejected", reason,
                            "拒绝推送 app=" + target + " seq=" + seq + " reason=" + reason,
                            o.toString(), "", false, false, isFluid, true);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 13. ServiceEventLog.recordPushSkipped(Context, int seq, String type, String reason)
        Method mSkipped = AmapDexKitResolver.loadMethod(cl, res.targets.get("record_push_skipped"));
        if (mSkipped != null && Xp.hookExecutable(mSkipped, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    int seq = chain.getArg(1) instanceof Integer ? (Integer) chain.getArg(1) : -1;
                    String type = safe(chain.getArg(2) == null ? "" : String.valueOf(chain.getArg(2)));
                    String reason = safe(chain.getArg(3) == null ? "" : String.valueOf(chain.getArg(3)));
                    JSONObject o = new JSONObject();
                    o.put("seq", seq);
                    o.put("type", type);
                    o.put("reason", reason);
                    reportOpushEventAsync(RegistryStore.OPUSH_PKG, "SKIP",
                            "recordPushSkipped", "type=" + type,
                            "跳过推送 seq=" + seq + " type=" + type + " reason=" + reason,
                            o.toString(), "", false, false, false, true);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 14. ServiceEventLog.recordEnvelopeSkipped(Context, Set variants)
        Method mEnvSkip = AmapDexKitResolver.loadMethod(cl, res.targets.get("record_envelope_skipped"));
        if (mEnvSkip != null && Xp.hookExecutable(mEnvSkip, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    JSONArray arr = new JSONArray();
                    if (chain.getArg(1) instanceof Set<?>) {
                        for (Object v : (Set<?>) chain.getArg(1)) {
                            arr.put(String.valueOf(v));
                        }
                    }
                    JSONObject o = new JSONObject();
                    o.put("variants", arr);
                    reportOpushEventAsync(RegistryStore.OPUSH_PKG, "ENV_SKIP",
                            "recordEnvelopeSkipped", "variants",
                            "跳过信封变体 variants=" + arr.toString(),
                            o.toString(), "", false, false, false, true);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 15. ServiceEventLog.recordTargetUnavailable(Context, String targetPkg, int seq)
        Method mTargetMissing = AmapDexKitResolver.loadMethod(cl, res.targets.get("record_target_unavailable"));
        if (mTargetMissing != null && Xp.hookExecutable(mTargetMissing, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    String targetPkg = safe(chain.getArg(1) == null ? "" : String.valueOf(chain.getArg(1)));
                    int seq = chain.getArg(2) instanceof Integer ? (Integer) chain.getArg(2) : -1;
                    String target = nonEmptyOr(targetPkg, RegistryStore.OPUSH_PKG);
                    boolean isFluid = isFluidCloudPkg(target);
                    JSONObject o = new JSONObject();
                    o.put("targetPkg", targetPkg);
                    o.put("seq", seq);
                    o.put("isFluidCloudTarget", isFluid);
                    reportOpushEventAsync(target, isFluid ? "FLUID_TARGET_MISSING" : "TARGET_MISSING",
                            "recordTargetUnavailable", isFluid ? "FLUID_MISSING" : "missing",
                            "目标包未安装 target=" + target + " seq=" + seq,
                            o.toString(), "", false, false, isFluid, true);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        // 16. LiquidTasks.update(ctx, app, loading, target, trace, status, desc, action, mgr, percent, cb)
        Method mLiquid = AmapDexKitResolver.loadMethod(cl, res.targets.get("liquid_update"));
        if (mLiquid != null && Xp.hookExecutable(mLiquid, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                if (!currentConfig().opushObserve) {
                    return PROCEED;
                }
                try {
                    String app = safe(chain.getArg(1) == null ? "" : String.valueOf(chain.getArg(1)));
                    Object loading = chain.getArg(2);
                    String target = safe(chain.getArg(3) == null ? "" : String.valueOf(chain.getArg(3)));
                    String trace = safe(chain.getArg(4) == null ? "" : String.valueOf(chain.getArg(4)));
                    Object status = chain.getArg(5);
                    String desc = safe(chain.getArg(6) == null ? "" : String.valueOf(chain.getArg(6)));
                    Object percent = chain.getArg(9);
                    String pkg = looksLikePackageName(app) ? app : RegistryStore.OPUSH_PKG;

                    JSONObject o = new JSONObject();
                    o.put("app", app);
                    o.put("loading", loading);
                    o.put("target", target);
                    o.put("trace", trace);
                    o.put("status", status);
                    o.put("description", desc);
                    o.put("percent", percent);
                    reportOpushEventAsync(pkg, "LIQUID", "LiquidTasks.update",
                            "status=" + status,
                            "实时任务 app=" + pkg + " status=" + status + " percent=" + percent,
                            o.toString(), "", false, true, false, false);
                } catch (Throwable ignored) {
                }
                return PROCEED;
            }
        })) {
            hooked++;
        }

        return hooked;
    }

    private static boolean isFluidCloudPkg(String pkg) {
        return RegistryStore.SCENESERVICE_PKG.equals(pkg) || RegistryStore.UMS_PKG.equals(pkg);
    }

    private static boolean looksLikePackageName(String s) {
        return s != null && s.contains(".") && s.length() >= 5 && s.length() <= 128 && !s.contains(" ");
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String nonEmptyOr(String s, String fallback) {
        return (s != null && !s.isEmpty()) ? s : fallback;
    }

    private static int readIntField(Object obj, String fieldName, int fallback) {
        Field f = findField(obj.getClass(), fieldName);
        if (f != null) {
            try {
                return f.getInt(obj);
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static boolean readBooleanField(Object obj, String fieldName, boolean fallback) {
        Field f = findField(obj.getClass(), fieldName);
        if (f != null) {
            try {
                return f.getBoolean(obj);
            } catch (Throwable ignored) {
            }
        }
        return fallback;
    }

    private static String readStringField(Object obj, String fieldName) {
        Field f = findField(obj.getClass(), fieldName);
        if (f != null) {
            try {
                Object v = f.get(obj);
                return v instanceof String ? (String) v : "";
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    private static byte[] readByteArrayField(Object obj, String fieldName) {
        Field f = findField(obj.getClass(), fieldName);
        if (f != null) {
            try {
                Object v = f.get(obj);
                if (v instanceof byte[]) {
                    return (byte[]) v;
                }
            } catch (Throwable ignored) {
            }
        }
        for (Class<?> k = obj.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field df : k.getDeclaredFields()) {
                if (!Modifier.isStatic(df.getModifiers()) && byte[].class.equals(df.getType())) {
                    try {
                        df.setAccessible(true);
                        Object v = df.get(obj);
                        if (v instanceof byte[]) {
                            return (byte[]) v;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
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
