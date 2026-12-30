package dev.miums.verifier.model;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thread-safe persistent registry & callback event store.
 * Tracks per-package registration status across Channel 2 (IntelligentIntent),
 * Channel 4 (sharedDataCentre), and optional LSPosed hook diagnostics.
 */
public final class RegistryStore {

    public static final String LOG_TAG = "MiUmsVerifier";
    public static final String AMAP_PKG = "com.autonavi.minimap";
    public static final String TMAP_PKG = "com.tencent.map";
    public static final String OPUSH_PKG = "com.coloros.mcs";
    public static final String MIPUSH_PKG = "com.xiaomi.xmsf";
    public static final String SCENESERVICE_PKG = "com.coloros.sceneservice";
    public static final String UMS_PKG = "com.oplus.pantanal.ums";
    private static final int MAX_EVENTS = 200;
    private static final String STATE_FILE = "registry_state.json";

    public static final String CH2_INTENT = "CH2_INTENT";
    public static final String CH4_SHARED = "CH4_SHARED";
    public static final String CH5_OPUSH = "CH5_OPUSH";
    public static final String CH6_MIPUSH = "CH6_MIPUSH";
    public static final String CH_HOOK = "HOOK_TRACE";

    public interface Listener {
        void onRegistryChanged();
    }

    public static final class AppRecord {
        public final String pkg;
        public long firstSeenMs;
        public long lastSeenMs;
        public long lastCh2Ms;
        public long lastCh4Ms;
        public long lastCh5Ms;
        public long lastCh6Ms;
        public long lastHookMs;
        public int ch2ProbeCount;
        public int ch2ShareCount;
        public int ch2DeleteCount;
        public int ch4PushCount;
        public int ch4EndCount;
        public int opushRegCount;
        public int opushDownlinkCount;
        public int opushFluidCloudCount;
        public int opushSkipRejectCount;
        public int mipushRegCount;
        public int mipushDownlinkCount;
        public int mipushFocusCount;
        public int mipushPreservedCount;
        public int mipushProbeCount;
        public int hookTraceCount;
        public String lastOpushRegIdMasked = "";
        public String lastMipushRegIdMasked = "";
        public final Set<String> intentNames = new LinkedHashSet<>();
        public final Set<String> ch4Targets = new LinkedHashSet<>();
        public final Set<String> serviceIds = new LinkedHashSet<>();
        public final Set<String> activeEntities = new LinkedHashSet<>();
        public final Set<String> opushEventTypes = new LinkedHashSet<>();
        public final Set<String> mipushEventTypes = new LinkedHashSet<>();

        public AppRecord(String pkg) {
            this.pkg = pkg;
        }

        public AppRecord copy() {
            AppRecord c = new AppRecord(pkg);
            c.firstSeenMs = firstSeenMs;
            c.lastSeenMs = lastSeenMs;
            c.lastCh2Ms = lastCh2Ms;
            c.lastCh4Ms = lastCh4Ms;
            c.lastCh5Ms = lastCh5Ms;
            c.lastCh6Ms = lastCh6Ms;
            c.lastHookMs = lastHookMs;
            c.ch2ProbeCount = ch2ProbeCount;
            c.ch2ShareCount = ch2ShareCount;
            c.ch2DeleteCount = ch2DeleteCount;
            c.ch4PushCount = ch4PushCount;
            c.ch4EndCount = ch4EndCount;
            c.opushRegCount = opushRegCount;
            c.opushDownlinkCount = opushDownlinkCount;
            c.opushFluidCloudCount = opushFluidCloudCount;
            c.opushSkipRejectCount = opushSkipRejectCount;
            c.mipushRegCount = mipushRegCount;
            c.mipushDownlinkCount = mipushDownlinkCount;
            c.mipushFocusCount = mipushFocusCount;
            c.mipushPreservedCount = mipushPreservedCount;
            c.mipushProbeCount = mipushProbeCount;
            c.hookTraceCount = hookTraceCount;
            c.lastOpushRegIdMasked = lastOpushRegIdMasked;
            c.lastMipushRegIdMasked = lastMipushRegIdMasked;
            c.intentNames.addAll(intentNames);
            c.ch4Targets.addAll(ch4Targets);
            c.serviceIds.addAll(serviceIds);
            c.activeEntities.addAll(activeEntities);
            c.opushEventTypes.addAll(opushEventTypes);
            c.mipushEventTypes.addAll(mipushEventTypes);
            return c;
        }

        public String statusLabel() {
            if (ch2ShareCount > 0 || ch4PushCount > 0) {
                return "已注册并回调数据";
            }
            if (mipushPreservedCount > 0) {
                return "已保留超级岛载荷 (CH6)";
            }
            if (mipushFocusCount > 0) {
                return "命中超级岛 (CH6)";
            }
            if (opushFluidCloudCount > 0) {
                return "命中云侧流体云 (CH5)";
            }
            if (mipushDownlinkCount > 0) {
                return "已收到 MiPush 下行";
            }
            if (opushDownlinkCount > 0) {
                return "已收到 OPush 下行";
            }
            if (ch2ProbeCount > 0 || ch2DeleteCount > 0 || ch4EndCount > 0) {
                return "已探测注册";
            }
            if (mipushRegCount > 0) {
                return "已注册 MiPush";
            }
            if (opushRegCount > 0) {
                return "已注册 OPush";
            }
            if (mipushProbeCount > 0) {
                return "已探测超级岛能力";
            }
            if (opushSkipRejectCount > 0) {
                return "OPush 跳过/拒绝";
            }
            if (hookTraceCount > 0) {
                return "仅 Hook 轨迹";
            }
            return "未注册";
        }

        public String statusKey() {
            if (ch2ShareCount > 0 || ch4PushCount > 0 || opushFluidCloudCount > 0
                    || opushDownlinkCount > 0 || mipushFocusCount > 0
                    || mipushPreservedCount > 0 || mipushDownlinkCount > 0) {
                return "ACTIVE";
            }
            if (ch2ProbeCount > 0 || ch2DeleteCount > 0 || ch4EndCount > 0
                    || opushRegCount > 0 || opushSkipRejectCount > 0
                    || mipushRegCount > 0 || mipushProbeCount > 0) {
                return "PROBED";
            }
            if (hookTraceCount > 0) {
                return "HOOK_ONLY";
            }
            return "IDLE";
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("pkg", pkg);
            o.put("firstSeenMs", firstSeenMs);
            o.put("lastSeenMs", lastSeenMs);
            o.put("lastCh2Ms", lastCh2Ms);
            o.put("lastCh4Ms", lastCh4Ms);
            o.put("lastCh5Ms", lastCh5Ms);
            o.put("lastCh6Ms", lastCh6Ms);
            o.put("lastHookMs", lastHookMs);
            o.put("ch2ProbeCount", ch2ProbeCount);
            o.put("ch2ShareCount", ch2ShareCount);
            o.put("ch2DeleteCount", ch2DeleteCount);
            o.put("ch4PushCount", ch4PushCount);
            o.put("ch4EndCount", ch4EndCount);
            o.put("opushRegCount", opushRegCount);
            o.put("opushDownlinkCount", opushDownlinkCount);
            o.put("opushFluidCloudCount", opushFluidCloudCount);
            o.put("opushSkipRejectCount", opushSkipRejectCount);
            o.put("mipushRegCount", mipushRegCount);
            o.put("mipushDownlinkCount", mipushDownlinkCount);
            o.put("mipushFocusCount", mipushFocusCount);
            o.put("mipushPreservedCount", mipushPreservedCount);
            o.put("mipushProbeCount", mipushProbeCount);
            o.put("hookTraceCount", hookTraceCount);
            o.put("lastOpushRegIdMasked", safe(lastOpushRegIdMasked));
            o.put("lastMipushRegIdMasked", safe(lastMipushRegIdMasked));
            o.put("intentNames", new JSONArray(intentNames));
            o.put("ch4Targets", new JSONArray(ch4Targets));
            o.put("serviceIds", new JSONArray(serviceIds));
            o.put("activeEntities", new JSONArray(activeEntities));
            o.put("opushEventTypes", new JSONArray(opushEventTypes));
            o.put("mipushEventTypes", new JSONArray(mipushEventTypes));
            return o;
        }

        static AppRecord fromJson(JSONObject o) {
            AppRecord r = new AppRecord(o.optString("pkg", "unknown"));
            r.firstSeenMs = o.optLong("firstSeenMs", 0L);
            r.lastSeenMs = o.optLong("lastSeenMs", 0L);
            r.lastCh2Ms = o.optLong("lastCh2Ms", 0L);
            r.lastCh4Ms = o.optLong("lastCh4Ms", 0L);
            r.lastCh5Ms = o.optLong("lastCh5Ms", 0L);
            r.lastCh6Ms = o.optLong("lastCh6Ms", 0L);
            r.lastHookMs = o.optLong("lastHookMs", 0L);
            r.ch2ProbeCount = o.optInt("ch2ProbeCount", 0);
            r.ch2ShareCount = o.optInt("ch2ShareCount", 0);
            r.ch2DeleteCount = o.optInt("ch2DeleteCount", 0);
            r.ch4PushCount = o.optInt("ch4PushCount", 0);
            r.ch4EndCount = o.optInt("ch4EndCount", 0);
            r.opushRegCount = o.optInt("opushRegCount", 0);
            r.opushDownlinkCount = o.optInt("opushDownlinkCount", 0);
            r.opushFluidCloudCount = o.optInt("opushFluidCloudCount", 0);
            r.opushSkipRejectCount = o.optInt("opushSkipRejectCount", 0);
            r.mipushRegCount = o.optInt("mipushRegCount", 0);
            r.mipushDownlinkCount = o.optInt("mipushDownlinkCount", 0);
            r.mipushFocusCount = o.optInt("mipushFocusCount", 0);
            r.mipushPreservedCount = o.optInt("mipushPreservedCount", 0);
            r.mipushProbeCount = o.optInt("mipushProbeCount", 0);
            r.hookTraceCount = o.optInt("hookTraceCount", 0);
            r.lastOpushRegIdMasked = o.optString("lastOpushRegIdMasked", "");
            r.lastMipushRegIdMasked = o.optString("lastMipushRegIdMasked", "");
            readSet(o.optJSONArray("intentNames"), r.intentNames);
            readSet(o.optJSONArray("ch4Targets"), r.ch4Targets);
            readSet(o.optJSONArray("serviceIds"), r.serviceIds);
            readSet(o.optJSONArray("activeEntities"), r.activeEntities);
            readSet(o.optJSONArray("opushEventTypes"), r.opushEventTypes);
            readSet(o.optJSONArray("mipushEventTypes"), r.mipushEventTypes);
            return r;
        }
    }

    public static final class HookStatus {
        public String pkg = "";
        public long lastHeartbeatMs;
        public String processName = "";
        public String appVersion = "";
        public String mode = "NO_HEARTBEAT";
        public String dexKitStatus = "NOT_RUN";
        public String targetsJson = "{}";

        public HookStatus copy() {
            HookStatus c = new HookStatus();
            c.pkg = pkg;
            c.lastHeartbeatMs = lastHeartbeatMs;
            c.processName = processName;
            c.appVersion = appVersion;
            c.mode = mode;
            c.dexKitStatus = dexKitStatus;
            c.targetsJson = targetsJson;
            return c;
        }

        static HookStatus emptyFor(String pkg) {
            HookStatus h = new HookStatus();
            h.pkg = safe(pkg);
            return h;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("pkg", pkg);
            o.put("lastHeartbeatMs", lastHeartbeatMs);
            o.put("processName", processName);
            o.put("appVersion", appVersion);
            o.put("mode", mode);
            o.put("dexKitStatus", dexKitStatus);
            o.put("targetsJson", targetsJson);
            return o;
        }

        static HookStatus fromJson(JSONObject o, String fallbackPkg) {
            HookStatus h = new HookStatus();
            h.pkg = safe(fallbackPkg);
            if (o != null) {
                String p = o.optString("pkg", "");
                if (!p.isEmpty()) {
                    h.pkg = p;
                }
                h.lastHeartbeatMs = o.optLong("lastHeartbeatMs", 0L);
                h.processName = o.optString("processName", "");
                String ver = o.optString("appVersion", "");
                if (ver.isEmpty()) {
                    ver = o.optString("amapVersion", "");
                }
                h.appVersion = ver;
                h.mode = o.optString("mode", "NO_HEARTBEAT");
                h.dexKitStatus = o.optString("dexKitStatus", "NOT_RUN");
                h.targetsJson = o.optString("targetsJson", "{}");
            }
            return h;
        }
    }

    public static final class EventRecord {
        public final long id;
        public final long timestampMs;
        public final String channel;
        public final String kind;
        public final String callingPkg;
        public final String method;
        public final String tag;
        public final String summary;
        public final String rawPayload;
        public final String response;

        public EventRecord(long id,
                           long timestampMs,
                           String channel,
                           String kind,
                           String callingPkg,
                           String method,
                           String tag,
                           String summary,
                           String rawPayload,
                           String response) {
            this.id = id;
            this.timestampMs = timestampMs;
            this.channel = channel;
            this.kind = kind;
            this.callingPkg = callingPkg;
            this.method = method;
            this.tag = tag;
            this.summary = summary;
            this.rawPayload = rawPayload;
            this.response = response;
        }

        EventRecord withFoldedPayload() {
            String folded = truncate(foldBase64InJson(rawPayload), 65536);
            if (folded.equals(rawPayload)) {
                return this;
            }
            return new EventRecord(id, timestampMs, channel, kind, callingPkg,
                    method, tag, summary, folded, response);
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("timestampMs", timestampMs);
            o.put("channel", channel);
            o.put("kind", kind);
            o.put("callingPkg", callingPkg);
            o.put("method", method);
            o.put("tag", tag);
            o.put("summary", summary);
            o.put("rawPayload", rawPayload);
            o.put("response", response);
            return o;
        }

        static EventRecord fromJson(JSONObject o) {
            return new EventRecord(
                    o.optLong("id", 0L),
                    o.optLong("timestampMs", 0L),
                    o.optString("channel", ""),
                    o.optString("kind", ""),
                    o.optString("callingPkg", "unknown"),
                    o.optString("method", ""),
                    o.optString("tag", ""),
                    o.optString("summary", ""),
                    o.optString("rawPayload", ""),
                    o.optString("response", "")
            );
        }
    }

    public static final class Snapshot {
        public final List<AppRecord> apps;
        public final List<EventRecord> events;
        public final Map<String, HookStatus> hookStatuses;

        Snapshot(List<AppRecord> apps, List<EventRecord> events, Map<String, HookStatus> hookStatuses) {
            this.apps = apps;
            this.events = events;
            this.hookStatuses = hookStatuses;
        }

        public HookStatus getHookStatus(String pkg) {
            HookStatus hs = hookStatuses.get(pkg);
            return hs != null ? hs : HookStatus.emptyFor(pkg);
        }
    }

    private static volatile RegistryStore sInstance;

    private final File mStateFile;
    private final Object mLock = new Object();
    private final ExecutorService mIoExec = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();

    private final Map<String, AppRecord> mApps = new LinkedHashMap<>();
    private final List<EventRecord> mEvents = new ArrayList<>();
    private final Map<String, HookStatus> mHookStatuses = new LinkedHashMap<>();
    private long mNextEventId = 1L;
    private boolean mSaveScheduled = false;

    private RegistryStore(Context ctx) {
        Context app = ctx.getApplicationContext();
        File dir = (app != null ? app : ctx).getFilesDir();
        mStateFile = new File(dir, STATE_FILE);
        loadFromDisk();
    }

    public static RegistryStore get(Context ctx) {
        RegistryStore inst = sInstance;
        if (inst == null) {
            synchronized (RegistryStore.class) {
                inst = sInstance;
                if (inst == null) {
                    inst = new RegistryStore(ctx);
                    sInstance = inst;
                }
            }
        }
        return inst;
    }

    public void addListener(Listener l) {
        if (l != null) {
            mListeners.addIfAbsent(l);
        }
    }

    public void removeListener(Listener l) {
        mListeners.remove(l);
    }

    public void recordCh2Probe(String callingPkg, String method, String tag,
                               String intentName, List<String> intentNames,
                               String summary, String rawPayload, String response) {
        long now = System.currentTimeMillis();
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(callingPkg, now);
            rec.lastCh2Ms = now;
            rec.ch2ProbeCount++;
            addNonEmpty(rec.intentNames, intentName);
            if (intentNames != null) {
                for (String n : intentNames) {
                    addNonEmpty(rec.intentNames, n);
                }
            }
            appendEventLocked(now, CH2_INTENT, "PROBE", callingPkg, method, tag, summary, rawPayload, response);
        }
        logEvent(CH2_INTENT, "PROBE", callingPkg, method, tag, summary);
        schedulePersistAndNotify();
    }

    public void recordCh2Share(String callingPkg, String intentName, String serviceId,
                               String entityId, String summary, String rawPayload, String response) {
        long now = System.currentTimeMillis();
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(callingPkg, now);
            rec.lastCh2Ms = now;
            rec.ch2ShareCount++;
            addNonEmpty(rec.intentNames, intentName);
            addNonEmpty(rec.serviceIds, serviceId);
            if (nonEmpty(entityId) && (rec.activeEntities.size() < 32 || rec.activeEntities.contains(entityId))) {
                rec.activeEntities.add(entityId);
            }
            String tag = nonEmpty(serviceId) ? serviceId : nonEmptyOr(intentName, "shareIntent");
            appendEventLocked(now, CH2_INTENT, "SHARE", callingPkg, "shareIntent", tag, summary, rawPayload, response);
        }
        logEvent(CH2_INTENT, "SHARE", callingPkg, "shareIntent", serviceId, summary);
        schedulePersistAndNotify();
    }

    public void recordCh2Delete(String callingPkg, String method, String intentName,
                                List<String> entityIds, String summary, String rawPayload, String response) {
        long now = System.currentTimeMillis();
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(callingPkg, now);
            rec.lastCh2Ms = now;
            rec.ch2DeleteCount++;
            addNonEmpty(rec.intentNames, intentName);
            if (entityIds != null) {
                for (String eid : entityIds) {
                    if (eid != null) {
                        rec.activeEntities.remove(eid);
                    }
                }
            }
            if (AMAP_PKG.equals(callingPkg) && intentName != null && intentName.contains("Driving")) {
                Iterator<String> it = rec.activeEntities.iterator();
                while (it.hasNext()) {
                    String eid = it.next();
                    if (eid != null && eid.matches("^\\d{10,}$")) {
                        it.remove();
                    }
                }
            }
            String tag = nonEmptyOr(intentName, method);
            appendEventLocked(now, CH2_INTENT, "DELETE", callingPkg, method, tag, summary, rawPayload, response);
        }
        logEvent(CH2_INTENT, "DELETE", callingPkg, method, intentName, summary);
        schedulePersistAndNotify();
    }

    public void recordCh2Other(String callingPkg, String method, String tag,
                               String summary, String rawPayload, String response) {
        long now = System.currentTimeMillis();
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(callingPkg, now);
            rec.lastCh2Ms = now;
            rec.ch2ProbeCount++;
            appendEventLocked(now, CH2_INTENT, "OTHER", callingPkg, method, tag, summary, rawPayload, response);
        }
        logEvent(CH2_INTENT, "OTHER", callingPkg, method, tag, summary);
        schedulePersistAndNotify();
    }

    public void recordCh4Push(String callingPkg, String target, String key,
                              String serviceId, String instanceId, boolean isEnd,
                              String summary, String rawPayload, String response) {
        long now = System.currentTimeMillis();
        String kind = isEnd ? "END" : "PUSH";
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(callingPkg, now);
            rec.lastCh4Ms = now;
            if (isEnd) {
                rec.ch4EndCount++;
                if (nonEmpty(instanceId)) {
                    rec.activeEntities.remove(instanceId);
                }
            } else {
                rec.ch4PushCount++;
                addNonEmpty(rec.activeEntities, instanceId);
            }
            addNonEmpty(rec.ch4Targets, target);
            addNonEmpty(rec.serviceIds, serviceId);
            String tag = nonEmpty(serviceId) ? serviceId : nonEmptyOr(key, target);
            appendEventLocked(now, CH4_SHARED, kind, callingPkg, "setOrUpdateSharedData", tag, summary, rawPayload, response);
        }
        logEvent(CH4_SHARED, kind, callingPkg, "setOrUpdateSharedData", serviceId, summary);
        schedulePersistAndNotify();
    }

    public void recordCh4Other(String callingPkg, String method, String tag,
                               String summary, String rawPayload, String response) {
        long now = System.currentTimeMillis();
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(callingPkg, now);
            rec.lastCh4Ms = now;
            appendEventLocked(now, CH4_SHARED, "OTHER", callingPkg, method, tag, summary, rawPayload, response);
        }
        logEvent(CH4_SHARED, "OTHER", callingPkg, method, tag, summary);
        schedulePersistAndNotify();
    }

    public void recordHookHeartbeat(String pkg, String processName, String appVersion,
                                    String mode, String dexKitStatus, String targetsJson) {
        long now = System.currentTimeMillis();
        String key = nonEmptyOr(pkg, AMAP_PKG);
        synchronized (mLock) {
            HookStatus h = new HookStatus();
            h.pkg = key;
            h.lastHeartbeatMs = now;
            h.processName = safe(processName);
            h.appVersion = safe(appVersion);
            h.mode = safeOr(mode, "UNKNOWN");
            h.dexKitStatus = safeOr(dexKitStatus, "UNKNOWN");
            h.targetsJson = safeOr(targetsJson, "{}");
            mHookStatuses.put(key, h);
        }
        Log.i(LOG_TAG, "[HOOK_HEARTBEAT] pkg=" + key + " proc=" + processName + " ver=" + appVersion
                + " mode=" + mode + " dexkit=" + dexKitStatus);
        schedulePersistAndNotify();
    }

    public void recordHookEvent(String callingPkg, String method, String tag,
                                String summary, String rawPayload) {
        long now = System.currentTimeMillis();
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(nonEmptyOr(callingPkg, AMAP_PKG), now);
            rec.lastHookMs = now;
            rec.hookTraceCount++;
            appendEventLocked(now, CH_HOOK, "TRACE", nonEmptyOr(callingPkg, AMAP_PKG),
                    safe(method), safe(tag), safe(summary), safe(rawPayload), "");
        }
        logEvent(CH_HOOK, "TRACE", callingPkg, method, tag, summary);
        schedulePersistAndNotify();
    }

    public void recordOpushEvent(String targetPkg, String kind, String method, String tag,
                                 String summary, String rawPayload, String maskedRegId,
                                 boolean isRegEvent, boolean isDownlinkEvent,
                                 boolean isFluidCloudHit, boolean isSkipOrReject) {
        long now = System.currentTimeMillis();
        String pkg = nonEmptyOr(targetPkg, OPUSH_PKG);
        String safeKind = nonEmptyOr(kind, "EVENT");
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(pkg, now);
            rec.lastCh5Ms = now;
            if (isRegEvent) {
                rec.opushRegCount++;
            }
            if (isDownlinkEvent) {
                rec.opushDownlinkCount++;
            }
            if (isFluidCloudHit) {
                rec.opushFluidCloudCount++;
            }
            if (isSkipOrReject) {
                rec.opushSkipRejectCount++;
            }
            if (nonEmpty(maskedRegId)) {
                rec.lastOpushRegIdMasked = maskedRegId;
            }
            if (rec.opushEventTypes.size() < 20) {
                addNonEmpty(rec.opushEventTypes, safeKind);
                if (nonEmpty(tag) && tag.length() <= 48 && rec.opushEventTypes.size() < 20) {
                    rec.opushEventTypes.add(tag);
                }
            }
            appendEventLocked(now, CH5_OPUSH, safeKind, pkg,
                    safe(method), safe(tag), safe(summary), safe(rawPayload), "");
        }
        logEvent(CH5_OPUSH, safeKind, pkg, method, tag, summary);
        schedulePersistAndNotify();
    }

    public void recordMipushEvent(String targetPkg, String kind, String method, String tag,
                                  String summary, String rawPayload, String maskedRegId,
                                  boolean isRegEvent, boolean isDownlinkEvent,
                                  boolean isFocusHit, boolean isPreserved, boolean isProbe) {
        recordMipushEvent(targetPkg, kind, method, tag, summary, rawPayload, maskedRegId,
                isRegEvent, isDownlinkEvent, isFocusHit, isPreserved, isProbe, "", false, 0);
    }

    public void recordMipushEvent(String targetPkg, String kind, String method, String tag,
                                  String summary, String rawPayload, String maskedRegId,
                                  boolean isRegEvent, boolean isDownlinkEvent,
                                  boolean isFocusHit, boolean isPreserved, boolean isProbe,
                                  String sessionKey, boolean isCancel, int notificationId) {
        long now = System.currentTimeMillis();
        String pkg = nonEmptyOr(targetPkg, MIPUSH_PKG);
        String safeKind = nonEmptyOr(kind, "EVENT");
        synchronized (mLock) {
            AppRecord rec = touchAppLocked(pkg, now);
            rec.lastCh6Ms = now;
            if (isRegEvent) {
                rec.mipushRegCount++;
            }
            if (isDownlinkEvent) {
                rec.mipushDownlinkCount++;
            }
            if (isFocusHit) {
                rec.mipushFocusCount++;
            }
            if (isPreserved) {
                rec.mipushPreservedCount++;
            }
            if (isProbe) {
                rec.mipushProbeCount++;
            }
            if (isCancel) {
                if (nonEmpty(sessionKey)) {
                    rec.activeEntities.remove(sessionKey);
                }
                if (notificationId != 0) {
                    String nidSuffix = "|nid:" + notificationId;
                    Iterator<String> it = rec.activeEntities.iterator();
                    while (it.hasNext()) {
                        String existing = it.next();
                        if (existing != null && existing.endsWith(nidSuffix)) {
                            it.remove();
                        }
                    }
                }
            } else if (isFocusHit && nonEmpty(sessionKey)) {
                if (rec.activeEntities.size() < 32 || rec.activeEntities.contains(sessionKey)) {
                    rec.activeEntities.add(sessionKey);
                }
            }
            if (nonEmpty(maskedRegId)) {
                rec.lastMipushRegIdMasked = maskedRegId;
            }
            if (rec.mipushEventTypes.size() < 24) {
                addNonEmpty(rec.mipushEventTypes, safeKind);
                if (nonEmpty(tag) && tag.length() <= 48 && rec.mipushEventTypes.size() < 24) {
                    rec.mipushEventTypes.add(tag);
                }
            }
            appendEventLocked(now, CH6_MIPUSH, safeKind, pkg,
                    safe(method), safe(tag), safe(summary), safe(rawPayload), "");
        }
        logEvent(CH6_MIPUSH, safeKind, pkg, method, tag, summary);
        schedulePersistAndNotify();
    }

    public Snapshot snapshot() {
        synchronized (mLock) {
            List<AppRecord> appsCopy = new ArrayList<>();
            for (AppRecord r : mApps.values()) {
                appsCopy.add(r.copy());
            }
            List<EventRecord> eventsCopy = new ArrayList<>(mEvents);
            Collections.reverse(eventsCopy); // newest first
            Map<String, HookStatus> hsCopy = new LinkedHashMap<>();
            for (Map.Entry<String, HookStatus> e : mHookStatuses.entrySet()) {
                hsCopy.put(e.getKey(), e.getValue().copy());
            }
            return new Snapshot(appsCopy, eventsCopy, hsCopy);
        }
    }

    public void clearEventsOnly() {
        synchronized (mLock) {
            mEvents.clear();
            mNextEventId = 1L;
            // Preserve mApps, mHookStatuses, and Feed v1 active sessions so clearing logs doesn't look like unregistering.
        }
        schedulePersistAndNotify();
    }

    public void clearAll() {
        synchronized (mLock) {
            mApps.clear();
            mEvents.clear();
            mNextEventId = 1L;
            // Intentionally preserve mHookStatuses so clearing logs keeps cold-start heartbeat & DexKit state.
        }
        schedulePersistAndNotify();
    }

    public String buildReportText(Context ctx) {
        return buildMarkdownReport(ctx);
    }

    public String buildMarkdownReport(Context ctx) {
        Snapshot snap = snapshot();
        VerifierConfig cfg = VerifierConfig.load(ctx);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
        String nowStr = fmt.format(new Date());

        String selfVer = getInstalledVersion(ctx, ctx.getPackageName());
        long selfUpdatedMs = getSelfLastUpdateTime(ctx);
        String amapPkgVer = getInstalledVersion(ctx, AMAP_PKG);
        String tmapPkgVer = getInstalledVersion(ctx, TMAP_PKG);
        String opushPkgVer = getInstalledVersion(ctx, OPUSH_PKG);
        String mipushPkgVer = getInstalledVersion(ctx, MIPUSH_PKG);

        String ch2Owner = resolveOwner(ctx, "IntelligentIntent");
        String ch4Owner = resolveOwner(ctx, "com.nearme.instant.platform.sharedDataCentre");
        String focusOwner = resolveSystemProviderOwner(ctx, "miui.statusbar.notification.public");
        int nativeFocusProto = getNativeFocusProtocol(ctx);

        StringBuilder sb = new StringBuilder();
        sb.append("# MiUmsVerifier 诊断报告 (").append(selfVer).append(")\n\n");

        // 1. Environment & Hook Status
        sb.append("## 1. 运行环境与 Hook 状态\n\n");
        sb.append("- **导出时间**：`").append(nowStr).append("`\n");
        sb.append("- **设备信息**：brand=`").append(safe(Build.BRAND))
                .append("`, manufacturer=`").append(safe(Build.MANUFACTURER))
                .append("`, model=`").append(safe(Build.MODEL))
                .append("`, Android `").append(safe(Build.VERSION.RELEASE))
                .append("` (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("- **高德版本 (`").append(AMAP_PKG).append("`)**：`").append(amapPkgVer).append("`\n");
        sb.append("- **腾讯地图版本 (`").append(TMAP_PKG).append("`)**：`").append(tmapPkgVer).append("`\n");
        sb.append("- **OPush 版本 (`").append(OPUSH_PKG).append("`)**：`").append(opushPkgVer).append("`\n");
        sb.append("- **MiPush 版本 (`").append(MIPUSH_PKG).append("`)**：`").append(mipushPkgVer).append("`\n");
        sb.append("- **通道 2 (`IntelligentIntent`) 归属**：`").append(ch2Owner).append("`\n");
        sb.append("- **通道 4 (`sharedDataCentre`) 归属**：`").append(ch4Owner).append("`\n");
        sb.append("- **原生超级岛协议 (`notification_focus_protocol`)**：`").append(nativeFocusProto).append("`\n");
        sb.append("- **原生焦点 Provider (`miui.statusbar.notification.public`)**：`").append(focusOwner).append("`\n");
        sb.append("- **高德开关配置**：`observe=").append(cfg.hookObserve)
                .append(", driveTraffic=").append(cfg.unlockDriveTraffic)
                .append(", footRideTaxi=").append(cfg.unlockFootRideTaxi)
                .append(", ajxBrand=").append(cfg.unlockAjxBrand).append("`\n");
        sb.append("- **腾讯开关配置**：`tmapObserve=").append(cfg.tmapObserve)
                .append(", tmapForceOppo=").append(cfg.tmapForceOppo)
                .append(", tmapUnlockApollo=").append(cfg.tmapUnlockApollo).append("`\n");
        sb.append("- **OPush 开关配置**：`opushObserve=").append(cfg.opushObserve)
                .append(", opushDecryptNonCh1=").append(cfg.opushDecryptNonCh1).append("`\n");
        sb.append("- **MiPush/超级岛开关配置**：`mipushObserve=").append(cfg.mipushObserve)
                .append(", mipushPreserveFocus=").append(cfg.mipushPreserveFocus)
                .append(", mipushSpoofFocusCap=").append(cfg.mipushSpoofFocusCap).append("`\n\n");

        Set<String> hookPkgs = new LinkedHashSet<>();
        hookPkgs.add(AMAP_PKG);
        hookPkgs.add(TMAP_PKG);
        hookPkgs.add(OPUSH_PKG);
        hookPkgs.add(MIPUSH_PKG);
        hookPkgs.addAll(snap.hookStatuses.keySet());
        for (String pkg : hookPkgs) {
            HookStatus hs = snap.getHookStatus(pkg);
            sb.append("### Hook 状态：`").append(pkg).append("`\n\n");
            sb.append("- **hookMode**：`").append(hs.mode).append("`\n");
            sb.append("- **Hook 心跳进程**：`").append(safeOr(hs.processName, "-")).append("`");
            if (hs.lastHeartbeatMs > 0L) {
                sb.append("（`").append(fmt.format(new Date(hs.lastHeartbeatMs))).append("`）");
            }
            sb.append("\n");
            if (hs.lastHeartbeatMs > 0L && selfUpdatedMs > 0L && hs.lastHeartbeatMs < selfUpdatedMs) {
                sb.append("- **⚠ 版本提醒**：心跳早于当前 APK 更新时间，目标进程尚未重启加载新版\n");
            }
            sb.append("- **Hook 上报版本**：`").append(safeOr(hs.appVersion, "-")).append("`\n");
            sb.append("- **DexKit 状态**：`").append(hs.dexKitStatus).append("`\n\n");
            sb.append("```json\n");
            sb.append(prettyJson(hs.targetsJson)).append("\n");
            sb.append("```\n\n");
        }

        // 2. App Registration Status
        sb.append("## 2. 应用注册状态\n\n");
        if (snap.apps.isEmpty()) {
            sb.append("（暂无记录）\n\n");
        } else {
            for (AppRecord r : snap.apps) {
                sb.append("### `").append(r.pkg).append("` — **").append(r.statusLabel()).append("**\n\n");
                sb.append("- **通道 2**：探测 `").append(r.ch2ProbeCount)
                        .append("` · 推送 `").append(r.ch2ShareCount)
                        .append("` · 删除 `").append(r.ch2DeleteCount).append("`\n");
                sb.append("- **通道 4**：推送 `").append(r.ch4PushCount)
                        .append("` · 结束 `").append(r.ch4EndCount).append("`\n");
                if (r.lastCh5Ms > 0L || OPUSH_PKG.equals(r.pkg) || SCENESERVICE_PKG.equals(r.pkg)) {
                    sb.append("- **通道 5 (OPush)**：注册 `").append(r.opushRegCount)
                            .append("` · 下行 `").append(r.opushDownlinkCount)
                            .append("` · 流体云命中 `").append(r.opushFluidCloudCount)
                            .append("` · 跳过/拒绝 `").append(r.opushSkipRejectCount).append("`\n");
                    if (nonEmpty(r.lastOpushRegIdMasked)) {
                        sb.append("- **regId (脱敏)**：`").append(r.lastOpushRegIdMasked).append("`\n");
                    }
                    if (!r.opushEventTypes.isEmpty()) {
                        sb.append("- **opushEvents**：`").append(r.opushEventTypes).append("`\n");
                    }
                }
                if (r.lastCh6Ms > 0L || MIPUSH_PKG.equals(r.pkg)) {
                    sb.append("- **通道 6 (MiPush 超级岛)**：注册 `").append(r.mipushRegCount)
                            .append("` · 下行 `").append(r.mipushDownlinkCount)
                            .append("` · 超级岛 `").append(r.mipushFocusCount)
                            .append("` · 保留载荷 `").append(r.mipushPreservedCount)
                            .append("` · 能力探测 `").append(r.mipushProbeCount).append("`\n");
                    if (nonEmpty(r.lastMipushRegIdMasked)) {
                        sb.append("- **mipushRegId (脱敏)**：`").append(r.lastMipushRegIdMasked).append("`\n");
                    }
                    if (!r.mipushEventTypes.isEmpty()) {
                        sb.append("- **mipushEvents**：`").append(r.mipushEventTypes).append("`\n");
                    }
                }
                sb.append("- **Hook 轨迹**：`").append(r.hookTraceCount).append("`\n");
                if (!r.intentNames.isEmpty()) {
                    sb.append("- **intents**：`").append(r.intentNames).append("`\n");
                }
                if (!r.ch4Targets.isEmpty()) {
                    sb.append("- **targets**：`").append(r.ch4Targets).append("`\n");
                }
                if (!r.serviceIds.isEmpty()) {
                    sb.append("- **serviceIds**：`").append(r.serviceIds).append("`\n");
                }
                if (!r.activeEntities.isEmpty()) {
                    sb.append("- **activeEntities**：`").append(r.activeEntities).append("`\n");
                }
                if (r.lastSeenMs > 0L) {
                    sb.append("- **最近活动**：`").append(fmt.format(new Date(r.lastSeenMs))).append("`\n");
                }
                sb.append("\n");
            }
        }

        // 3. All events chronologically (base64 folded, no 50-item cap, no 8192 truncation)
        List<EventRecord> chronological = new ArrayList<>(snap.events);
        Collections.reverse(chronological);

        sb.append("## 3. 全部事件记录（共 ").append(chronological.size())
                .append(" 条，按时间顺序，仅折叠 Base64 大图，业务字段完整不截断）\n\n");
        if (chronological.isEmpty()) {
            sb.append("（暂无事件）\n\n");
        } else {
            for (EventRecord e : chronological) {
                sb.append("### #").append(e.id)
                        .append(" `[").append(e.channel).append('/').append(e.kind).append("]` ")
                        .append(e.method);
                if (nonEmpty(e.tag)) {
                    sb.append(" (`").append(e.tag).append("`)");
                }
                sb.append("\n\n");
                sb.append("- **时间**：`").append(fmt.format(new Date(e.timestampMs))).append("`\n");
                sb.append("- **来源**：`").append(e.callingPkg).append("`\n");
                sb.append("- **摘要**：").append(e.summary).append("\n");
                if (nonEmpty(e.rawPayload)) {
                    String folded = foldBase64InJson(e.rawPayload);
                    sb.append("\n```json\n").append(prettyJson(folded)).append("\n```\n");
                }
                if (nonEmpty(e.response)) {
                    sb.append("\n**Response**: `").append(e.response).append("`\n");
                }
                sb.append("\n");
            }
        }

        // 4. Last event raw unfolded & untruncated
        if (!chronological.isEmpty()) {
            EventRecord last = chronological.get(chronological.size() - 1);
            sb.append("## 4. 最后一条日志完整原文（#").append(last.id)
                    .append("，未折叠未截断）\n\n");
            sb.append("- **时间**：`").append(fmt.format(new Date(last.timestampMs))).append("`\n");
            sb.append("- **通道**：`").append(last.channel).append('/').append(last.kind).append("`\n");
            sb.append("- **来源**：`").append(last.callingPkg).append("`\n");
            sb.append("- **方法**：`").append(last.method).append("`\n");
            sb.append("- **标签**：`").append(safeOr(last.tag, "-")).append("`\n");
            sb.append("- **摘要**：").append(last.summary).append("\n\n");
            sb.append("### Raw Payload（原样未折叠）\n\n");
            sb.append("```json\n");
            sb.append(nonEmpty(last.rawPayload) ? prettyJson(last.rawPayload) : "{}");
            sb.append("\n```\n\n");
            if (nonEmpty(last.response)) {
                sb.append("### Raw Response\n\n");
                sb.append("```json\n");
                sb.append(prettyJson(last.response));
                sb.append("\n```\n\n");
            }
        }

        // 5. Standardized MiUMS Feed Protocol v1 active sessions
        try {
            dev.miums.verifier.feed.FeedManager fm = dev.miums.verifier.feed.FeedManager.get(ctx);
            dev.miums.verifier.feed.FeedSessionRegistry.SnapshotResult feedSnap = fm.listActiveSessions("", "");
            sb.append("## 5. Feed v1 标准化活跃会话（`content://dev.miums.provider.feed`）\n\n");
            sb.append("- **protocolVersion**：`").append(dev.miums.verifier.feed.FeedProtocolV1.PROTOCOL_VERSION).append("`\n");
            sb.append("- **latestSeq**：`").append(feedSnap.latestSeq).append("`\n");
            sb.append("- **活跃会话数**：`").append(feedSnap.sessions.size()).append("`\n");
            sb.append("- **缓存资产数**：`").append(fm.assets().assetCount()).append("`\n\n");
            if (feedSnap.sessions.isEmpty()) {
                sb.append("（当前无活跃标准化会话）\n\n");
            } else {
                for (dev.miums.verifier.feed.FeedEnvelope env : feedSnap.sessions) {
                    sb.append("- `").append(env.templateType).append("` | `")
                            .append(env.effectivePkg).append("` | `")
                            .append(env.sessionKey).append("` | state=`")
                            .append(env.lifecycle.state).append("` | ttl=`")
                            .append(formatTtl(env.lifecycle.ttlMs)).append("` | assets=`")
                            .append(env.assets.size()).append("` | ")
                            .append(env.summary).append("\n");
                }
                sb.append("\n");
            }
            long sinceSeq = Math.max(0L, feedSnap.latestSeq - 50L);
            dev.miums.verifier.feed.FeedSessionRegistry.DeltaResult tailDelta =
                    fm.getEventsSince(sinceSeq, 50);
            sb.append("### 最近 Feed v1 标准化事件（尾部最多 50 条）\n\n");
            if (tailDelta.events.isEmpty()) {
                sb.append(tailDelta.resetRequired
                        ? "（事件环形缓冲区已滚动或进程重启，暂无可回放尾部事件）\n\n"
                        : "（暂无标准化事件）\n\n");
            } else {
                dev.miums.verifier.feed.FeedEnvelope latestUpsert = null;
                for (dev.miums.verifier.feed.FeedEnvelope ev : tailDelta.events) {
                    sb.append("- `#").append(ev.eventSeq).append("` | `")
                            .append(ev.eventType).append("` | `")
                            .append(ev.templateType).append("` | `")
                            .append(ev.effectivePkg).append("` | `")
                            .append(ev.sessionKey).append("` | state=`")
                            .append(ev.lifecycle.state).append("` | ttl=`")
                            .append(formatTtl(ev.lifecycle.ttlMs)).append("` | assets=`")
                            .append(ev.assets.size()).append("` | ")
                            .append(ev.summary).append("\n");
                    if (dev.miums.verifier.feed.FeedProtocolV1.EVENT_UPSERT.equals(ev.eventType)) {
                        latestUpsert = ev;
                    }
                }
                sb.append("\n");
                if (latestUpsert != null) {
                    sb.append("#### 最新 UPSERT 标准化预览（`#").append(latestUpsert.eventSeq).append("`）\n\n");
                    sb.append("```json\n");
                    sb.append(formatFeedEnvelopePreview(latestUpsert)).append("\n");
                    sb.append("```\n\n");
                }
            }
        } catch (Throwable ignored) {
        }

        return sb.toString();
    }

    private static String getInstalledVersion(Context ctx, String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (code " + code + ")";
        } catch (PackageManager.NameNotFoundException ignored) {
            return "未安装";
        }
    }

    public static long getSelfLastUpdateTime(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.lastUpdateTime;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String resolveOwner(Context ctx, String authority) {
        try {
            ProviderInfo pi = ctx.getPackageManager().resolveContentProvider(authority, 0);
            if (pi == null) {
                return "未解析到";
            }
            return pi.packageName + (ctx.getPackageName().equals(pi.packageName) ? "（本验证器）" : "（其他应用！）");
        } catch (Throwable t) {
            return "查询异常: " + t.getMessage();
        }
    }

    private static String resolveSystemProviderOwner(Context ctx, String authority) {
        try {
            ProviderInfo pi = ctx.getPackageManager().resolveContentProvider(authority, 0);
            if (pi == null) {
                return "未解析到（非小米/类原生）";
            }
            return pi.packageName + "（系统宿主）";
        } catch (Throwable t) {
            return "查询异常: " + t.getMessage();
        }
    }

    public static int getNativeFocusProtocol(Context ctx) {
        try {
            return android.provider.Settings.System.getInt(ctx.getContentResolver(),
                    "notification_focus_protocol", 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private AppRecord touchAppLocked(String pkg, long now) {
        String key = nonEmptyOr(pkg, "unknown");
        AppRecord rec = mApps.get(key);
        if (rec == null) {
            rec = new AppRecord(key);
            rec.firstSeenMs = now;
            mApps.put(key, rec);
        }
        rec.lastSeenMs = now;
        return rec;
    }

    private void appendEventLocked(long now, String channel, String kind, String callingPkg,
                                   String method, String tag, String summary,
                                   String rawPayload, String response) {
        // Fold base64 on the previous tail entry so only the newest entry remains 100% raw & unfolded.
        if (!mEvents.isEmpty()) {
            int lastIdx = mEvents.size() - 1;
            mEvents.set(lastIdx, mEvents.get(lastIdx).withFoldedPayload());
        }
        long id = mNextEventId++;
        mEvents.add(new EventRecord(
                id, now, channel, kind, nonEmptyOr(callingPkg, "unknown"),
                safe(method), safe(tag), safe(summary),
                truncate(safe(rawPayload), 262144), truncate(safe(response), 16384)
        ));
        while (mEvents.size() > MAX_EVENTS) {
            mEvents.remove(0);
        }
    }

    private void logEvent(String channel, String kind, String pkg, String method, String tag, String summary) {
        Log.i(LOG_TAG, "[" + channel + "/" + kind + "] pkg=" + pkg
                + " method=" + method + " tag=" + tag + " | " + truncate(safe(summary), 320));
    }

    private void schedulePersistAndNotify() {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : mListeners) {
                    try {
                        l.onRegistryChanged();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        synchronized (mLock) {
            if (mSaveScheduled) {
                return;
            }
            mSaveScheduled = true;
        }
        mIoExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(120L);
                } catch (InterruptedException ignored) {
                }
                String json;
                synchronized (mLock) {
                    mSaveScheduled = false;
                    json = serializeLocked();
                }
                if (json != null) {
                    writeAtomically(json);
                }
            }
        });
    }

    private String serializeLocked() {
        try {
            JSONObject root = new JSONObject();
            root.put("nextEventId", mNextEventId);
            JSONObject hsObj = new JSONObject();
            for (Map.Entry<String, HookStatus> e : mHookStatuses.entrySet()) {
                hsObj.put(e.getKey(), e.getValue().toJson());
            }
            root.put("hookStatuses", hsObj);
            JSONArray appsArr = new JSONArray();
            for (AppRecord r : mApps.values()) {
                appsArr.put(r.toJson());
            }
            root.put("apps", appsArr);
            JSONArray evArr = new JSONArray();
            for (EventRecord e : mEvents) {
                evArr.put(e.toJson());
            }
            root.put("events", evArr);
            return root.toString();
        } catch (Throwable t) {
            Log.w(LOG_TAG, "serialize failed", t);
            return null;
        }
    }

    private void writeAtomically(String content) {
        File tmp = new File(mStateFile.getParentFile(), STATE_FILE + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (Throwable t) {
            Log.w(LOG_TAG, "write tmp failed", t);
            return;
        }
        if (!tmp.renameTo(mStateFile)) {
            // Fallback copy/delete if rename fails
            try (FileOutputStream fos = new FileOutputStream(mStateFile)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                Log.w(LOG_TAG, "write state failed", t);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private void loadFromDisk() {
        if (!mStateFile.isFile()) {
            return;
        }
        try (FileInputStream fis = new FileInputStream(mStateFile);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                bos.write(buf, 0, n);
            }
            String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(text);
            synchronized (mLock) {
                mNextEventId = root.optLong("nextEventId", 1L);
                mHookStatuses.clear();
                JSONObject hsMap = root.optJSONObject("hookStatuses");
                if (hsMap != null) {
                    Iterator<String> keys = hsMap.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        JSONObject item = hsMap.optJSONObject(k);
                        if (item != null) {
                            mHookStatuses.put(k, HookStatus.fromJson(item, k));
                        }
                    }
                } else {
                    JSONObject legacy = root.optJSONObject("hookStatus");
                    if (legacy != null) {
                        mHookStatuses.put(AMAP_PKG, HookStatus.fromJson(legacy, AMAP_PKG));
                    }
                }
                mApps.clear();
                JSONArray appsArr = root.optJSONArray("apps");
                if (appsArr != null) {
                    for (int i = 0; i < appsArr.length(); i++) {
                        JSONObject o = appsArr.optJSONObject(i);
                        if (o != null) {
                            AppRecord r = AppRecord.fromJson(o);
                            mApps.put(r.pkg, r);
                        }
                    }
                }
                mEvents.clear();
                JSONArray evArr = root.optJSONArray("events");
                if (evArr != null) {
                    for (int i = 0; i < evArr.length(); i++) {
                        JSONObject o = evArr.optJSONObject(i);
                        if (o != null) {
                            mEvents.add(EventRecord.fromJson(o));
                        }
                    }
                }
                while (mEvents.size() > MAX_EVENTS) {
                    mEvents.remove(0);
                }
            }
        } catch (Throwable t) {
            Log.w(LOG_TAG, "load state failed", t);
        }
    }

    private static void readSet(JSONArray arr, Set<String> out) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "");
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
    }

    private static void addNonEmpty(Set<String> set, String v) {
        if (nonEmpty(v)) {
            set.add(v);
        }
    }

    private static boolean nonEmpty(String s) {
        return s != null && !s.isEmpty();
    }

    private static String nonEmptyOr(String s, String fallback) {
        return nonEmpty(s) ? s : fallback;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String safeOr(String s, String fallback) {
        return nonEmpty(s) ? s : fallback;
    }

    private static String truncate(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, max) + "...(truncated " + s.length() + ")";
    }

    public static String bundleToJsonString(android.os.Bundle b) {
        if (b == null) {
            return "{}";
        }
        JSONObject o = new JSONObject();
        try {
            Iterator<String> it = b.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                Object v = b.get(k);
                if (v == null) {
                    o.put(k, JSONObject.NULL);
                } else if (v instanceof List<?>) {
                    JSONArray a = new JSONArray();
                    for (Object item : (List<?>) v) {
                        a.put(item == null ? JSONObject.NULL : String.valueOf(item));
                    }
                    o.put(k, a);
                } else {
                    o.put(k, v);
                }
            }
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    public static String foldBase64InJson(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String trimmed = raw.trim();
        try {
            if (trimmed.startsWith("{")) {
                JSONObject obj = new JSONObject(trimmed);
                foldJsonObject(obj);
                return obj.toString();
            }
            if (trimmed.startsWith("[")) {
                JSONArray arr = new JSONArray(trimmed);
                foldJsonArray("", arr);
                return arr.toString();
            }
        } catch (Throwable ignored) {
        }
        return raw;
    }

    private static void foldJsonObject(JSONObject obj) {
        List<String> keys = new ArrayList<>();
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            keys.add(it.next());
        }
        for (String k : keys) {
            Object v = obj.opt(k);
            if (v instanceof JSONObject) {
                foldJsonObject((JSONObject) v);
            } else if (v instanceof JSONArray) {
                foldJsonArray(k, (JSONArray) v);
            } else if (v instanceof String) {
                String s = (String) v;
                if (looksLikeBase64(k, s)) {
                    try {
                        obj.put(k, formatFoldedPlaceholder(s));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static void foldJsonArray(String parentKey, JSONArray arr) {
        for (int i = 0; i < arr.length(); i++) {
            Object v = arr.opt(i);
            if (v instanceof JSONObject) {
                foldJsonObject((JSONObject) v);
            } else if (v instanceof JSONArray) {
                foldJsonArray(parentKey, (JSONArray) v);
            } else if (v instanceof String) {
                String s = (String) v;
                if (looksLikeBase64(parentKey, s)) {
                    try {
                        arr.put(i, formatFoldedPlaceholder(s));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static boolean looksLikeBase64(String key, String value) {
        if (value == null || value.length() <= 256) {
            return false;
        }
        String lk = key == null ? "" : key.toLowerCase(Locale.US);
        if (lk.contains("logo") || lk.contains("icon") || lk.contains("image") || lk.contains("base64")) {
            return true;
        }
        if (value.startsWith("UklGR") || value.startsWith("iVBOR") || value.startsWith("/9j/")) {
            return true;
        }
        int base64Chars = 0;
        int sample = Math.min(value.length(), 1024);
        for (int i = 0; i < sample; i++) {
            char c = value.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '+' || c == '/' || c == '=' || c == '\n' || c == '\r') {
                base64Chars++;
            }
        }
        return (base64Chars * 100) / sample > 95;
    }

    private static String formatFoldedPlaceholder(String s) {
        String clean = s.replace("\n", "").replace("\r", "");
        String prefix = clean.length() > 16 ? clean.substring(0, 16) : clean;
        return "<base64 len=" + s.length() + " prefix=" + prefix + "...>";
    }

    private static String prettyJson(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "(空)";
        }
        String trimmed = raw.trim();
        try {
            if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed).toString(2);
            }
            if (trimmed.startsWith("[")) {
                return new JSONArray(trimmed).toString(2);
            }
        } catch (Throwable ignored) {
        }
        return raw;
    }

    private static String formatTtl(long ttlMs) {
        if (ttlMs <= 0L) {
            return "0s";
        }
        if (ttlMs % 3_600_000L == 0L) {
            return (ttlMs / 3_600_000L) + "h";
        }
        if (ttlMs % 60_000L == 0L) {
            return (ttlMs / 60_000L) + "m";
        }
        return (ttlMs / 1000L) + "s";
    }

    private static String formatFeedEnvelopePreview(dev.miums.verifier.feed.FeedEnvelope env) {
        JSONObject copy = env.toJson();
        JSONObject payload = copy.optJSONObject("payload");
        if (payload != null) {
            compactRawField(payload, "rawFocusParam");
            compactRawField(payload, "rawFocusCustom");
        }
        return prettyJson(copy.toString());
    }

    private static void compactRawField(JSONObject payload, String key) {
        String val = dev.miums.verifier.feed.FeedEnvelope.optStr(payload, key, "");
        if (val.length() > 256) {
            try {
                payload.put(key, "<omitted len=" + val.length() + ">");
            } catch (Throwable ignored) {
            }
        }
    }
}
