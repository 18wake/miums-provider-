package dev.miums.verifier.feed;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Central Android runtime coordinator for MiUMS Feed Protocol v1.
 * Normalizes incoming CH2/CH4/CH6 events, tracks active sessions, caches binary
 * assets, persists state across restarts, and notifies authorized consumers.
 */
public final class FeedManager {

    private static final String TAG = "MiUmsVerifier.Feed";
    private static final String STATE_FILE = "feed_sessions.json";
    private static final Uri SESSIONS_URI = Uri.parse(FeedProtocolV1.URI_SESSIONS);

    public interface Listener {
        void onFeedChanged();
    }

    private static volatile FeedManager sInstance;

    public static FeedManager get(Context ctx) {
        if (sInstance == null) {
            synchronized (FeedManager.class) {
                if (sInstance == null) {
                    Context app = ctx.getApplicationContext();
                    sInstance = new FeedManager(app != null ? app : ctx);
                }
            }
        }
        return sInstance;
    }

    private final Context mAppCtx;
    private final FeedSessionRegistry mRegistry = new FeedSessionRegistry();
    private final AssetVault mAssets;
    private final File mStateFile;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final ExecutorService mIoExec = Executors.newSingleThreadExecutor();
    private final Object mSaveLock = new Object();
    private boolean mSaveScheduled = false;
    private final long mStartedAtMs = System.currentTimeMillis();

    private FeedManager(Context appCtx) {
        mAppCtx = appCtx;
        mAssets = new AssetVault(appCtx);
        mStateFile = new File(appCtx.getFilesDir(), STATE_FILE);
        loadFromDisk();
    }

    public FeedSessionRegistry registry() {
        return mRegistry;
    }

    public AssetVault assets() {
        return mAssets;
    }

    public long uptimeMs() {
        return Math.max(0L, System.currentTimeMillis() - mStartedAtMs);
    }

    public void addListener(Listener l) {
        if (l != null && !mListeners.contains(l)) {
            mListeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        mListeners.remove(l);
    }

    public FeedEnvelope ingestCh2Share(String callerPkg, String intentDataJson) {
        long now = System.currentTimeMillis();
        FeedEnvelope env = FeedNormalizer.normalizeCh2Share(callerPkg, intentDataJson, now, mAssets);
        if (env == null) {
            return null;
        }
        FeedEnvelope stamped = mRegistry.upsert(env, now);
        if (stamped != null) {
            onMutated(stamped.eventType, stamped.sourceChannel, stamped.eventSeq);
        }
        return stamped;
    }

    public List<FeedEnvelope> ingestCh2Delete(String callerPkg, String intentName, List<String> entityIds) {
        long now = System.currentTimeMillis();
        List<FeedEnvelope> removed = mRegistry.removeByEntityIds(
                callerPkg, intentName, entityIds, "ch2_delete", now);
        if (!removed.isEmpty()) {
            FeedEnvelope last = removed.get(removed.size() - 1);
            onMutated(FeedProtocolV1.EVENT_REMOVE, FeedProtocolV1.CH_CH2_INTENT, last.eventSeq);
        }
        return removed;
    }

    public FeedEnvelope ingestCh4Shared(String callerPkg, String target, String key,
                                        String dataJson, long expired) {
        long now = System.currentTimeMillis();
        FeedEnvelope env = FeedNormalizer.normalizeCh4Shared(
                callerPkg, target, key, dataJson, expired, now, mAssets);
        if (env == null) {
            return null;
        }
        FeedEnvelope stamped = mRegistry.upsert(env, now);
        if (stamped != null) {
            onMutated(stamped.eventType, stamped.sourceChannel, stamped.eventSeq);
        }
        return stamped;
    }

    public void ingestCh6FromControl(String effectivePkg, String kind, String method, Bundle extras) {
        if (extras == null || kind == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if ("FOCUS_CANCEL".equals(kind) || "LOCAL_FOCUS_CANCEL".equals(kind)) {
            int notifId = extras.getInt("notificationId", 0);
            String sessionKey = extras.getString("sessionKey", "");
            FeedEnvelope removed = null;
            if (sessionKey != null && !sessionKey.isEmpty()) {
                removed = mRegistry.removeBySessionKey(sessionKey, kind.toLowerCase(java.util.Locale.US), now);
            }
            if (removed == null && notifId != 0) {
                List<FeedEnvelope> list = mRegistry.removeByNotificationId(
                        effectivePkg, notifId, kind.toLowerCase(java.util.Locale.US), now);
                if (!list.isEmpty()) {
                    removed = list.get(list.size() - 1);
                }
            }
            if (removed != null) {
                onMutated(FeedProtocolV1.EVENT_REMOVE, removed.sourceChannel, removed.eventSeq);
            }
            return;
        }

        if (!"FOCUS_PUBLISH".equals(kind) && !"LOCAL_FOCUS_NOTIFY".equals(kind)
                && !"FOCUS_PRESERVED".equals(kind)) {
            return;
        }

        String rawFocusParam = extras.getString("rawFocusParam", "");
        String rawFocusCustom = extras.getString("rawFocusCustom", "");
        if ((rawFocusParam == null || rawFocusParam.isEmpty())
                && (rawFocusCustom == null || rawFocusCustom.isEmpty())) {
            // Backward compatibility with self-tests or older hook payloads carrying nested focus JSON.
            String rawPayload = extras.getString("rawPayload", "");
            if (rawPayload != null && !rawPayload.isEmpty()) {
                try {
                    JSONObject obj = new JSONObject(rawPayload);
                    Object directParam = obj.opt("miui.focus.param");
                    if (directParam instanceof JSONObject) {
                        rawFocusParam = directParam.toString();
                    } else if (directParam instanceof String) {
                        rawFocusParam = (String) directParam;
                    } else {
                        JSONObject focusObj = obj.optJSONObject("focus");
                        if (focusObj != null) {
                            Object nested = focusObj.opt("miui.focus.param");
                            if (nested instanceof JSONObject) {
                                rawFocusParam = nested.toString();
                            } else if (nested instanceof String) {
                                rawFocusParam = (String) nested;
                            }
                            Object nestedCustom = focusObj.opt("miui.focus.param.custom");
                            if (nestedCustom instanceof JSONObject) {
                                rawFocusCustom = nestedCustom.toString();
                            } else if (nestedCustom instanceof String) {
                                rawFocusCustom = (String) nestedCustom;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        Map<String, String> picSources = parseStringMap(extras.getString("picSourcesJson", ""));
        Map<String, byte[]> picBinaries = extractPicBinaries(extras.getBundle("picBinaries"));
        String channel = "LOCAL_FOCUS_NOTIFY".equals(kind)
                ? FeedProtocolV1.CH_CH6_LOCAL_FOCUS
                : FeedProtocolV1.CH_CH6_MIPUSH;
        String hostPkg = FeedProtocolV1.CH_CH6_LOCAL_FOCUS.equals(channel)
                ? effectivePkg : "com.xiaomi.xmsf";
        String notifTitle = extras.getString("notifTitle", "");
        String notifText = extras.getString("notifText", "");
        int notifId = extras.getInt("notificationId", 0);
        String notifyIdStr = extras.getString("notifyIdStr", "");
        String postOwner = extras.getString("postOwner", "");
        boolean nativePosted = extras.getBoolean("nativePostedToTarget", false);

        FeedEnvelope env = FeedNormalizer.normalizeCh6Focus(
                channel,
                hostPkg,
                effectivePkg,
                rawFocusParam,
                rawFocusCustom,
                notifTitle,
                notifText,
                notifId,
                notifyIdStr,
                postOwner,
                nativePosted,
                picSources,
                picBinaries,
                now,
                mAssets
        );
        if (env == null) {
            return;
        }
        FeedEnvelope stamped = mRegistry.upsert(env, now);
        if (stamped != null) {
            onMutated(stamped.eventType, stamped.sourceChannel, stamped.eventSeq);
        }
    }

    public void ingestAmapHookFeed(String action, int bizType, int dataType, String dataJson) {
        if (action == null || action.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if ("naviMetrics".equals(action)) {
            if (dataJson == null || dataJson.isEmpty()) {
                return;
            }
            try {
                JSONObject obj = new JSONObject(dataJson);
                int total = obj.optInt("routeTotalDist", -1);
                int remain = obj.optInt("routeRemainDist", -1);
                int time = obj.optInt("routeRemainTime", -1);
                FeedEnvelope updated = mRegistry.updateAmapDriveMetrics(total, remain, time, now);
                if (updated != null) {
                    onMutated(updated.eventType, FeedProtocolV1.CH_AMAP_HOOK, updated.eventSeq);
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if ("lockScreen".equals(action) && bizType == 111) {
            JSONObject delta = FeedNormalizer.parseAmapDriveLockDelta(dataType, dataJson);
            if (delta != null) {
                FeedEnvelope updated = mRegistry.mergeAmapDriveDelta(delta, now);
                if (updated != null) {
                    onMutated(updated.eventType, FeedProtocolV1.CH_AMAP_HOOK, updated.eventSeq);
                }
            }
            return;
        }
        if ("transit".equals(action) && bizType == 103) {
            FeedEnvelope env = FeedNormalizer.normalizeAmapTransit103(dataJson, now);
            if (env != null) {
                FeedEnvelope stamped = mRegistry.upsertAmapTransit(env, 3, now);
                if (stamped != null) {
                    onMutated(stamped.eventType, stamped.sourceChannel, stamped.eventSeq);
                }
            }
            return;
        }
        if ("transitNotify".equals(action) && bizType == 103) {
            if (dataJson == null || dataJson.isEmpty()) {
                return;
            }
            try {
                JSONObject obj = new JSONObject(dataJson);
                String title = obj.optString("title", "");
                String content = obj.optString("content", "");
                FeedEnvelope env = FeedNormalizer.normalizeAmapTransitText(
                        "transit_notify_103", title, content, now);
                if (env != null) {
                    int prio = "transit_103".equals(env.dedupHint.intentName) ? 3 : 2;
                    FeedEnvelope stamped = mRegistry.upsertAmapTransit(env, prio, now);
                    if (stamped != null) {
                        onMutated(stamped.eventType, stamped.sourceChannel, stamped.eventSeq);
                    }
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if ("transitNotice".equals(action) && bizType == 103) {
            if (dataJson == null || dataJson.isEmpty()) {
                return;
            }
            try {
                JSONObject obj = new JSONObject(dataJson);
                String title = obj.optString("title", "");
                String content = obj.optString("content", "");
                FeedEnvelope env = FeedNormalizer.normalizeAmapTransitText(
                        "transit_notice_103", title, content, now);
                if (env != null) {
                    FeedEnvelope stamped = mRegistry.upsertAmapTransit(env, 1, now);
                    if (stamped != null) {
                        onMutated(stamped.eventType, stamped.sourceChannel, stamped.eventSeq);
                    }
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if ("transitNoticeCancel".equals(action) && bizType == 103) {
            FeedEnvelope removed = mRegistry.removeAmapTransitNoticeFallback("route_notice_cancel", now);
            if (removed != null) {
                onMutated(FeedProtocolV1.EVENT_REMOVE, FeedProtocolV1.CH_AMAP_HOOK, removed.eventSeq);
            }
            return;
        }
        if ("transitNoticeYield".equals(action) && bizType == 103) {
            FeedEnvelope removed = mRegistry.removeAmapTransitNoticeFallback(
                    "route_notice_yield_" + dataType, now);
            if (removed != null) {
                onMutated(FeedProtocolV1.EVENT_REMOVE, FeedProtocolV1.CH_AMAP_HOOK, removed.eventSeq);
            }
            return;
        }
        if ("bizEnd".equals(action)) {
            // Never end driving (111) on glasses channel bizEnd (113).
            List<FeedEnvelope> removed;
            if (bizType == 111) {
                removed = mRegistry.removeByPrefix("ch2:com.autonavi.minimap:driving:", "amap_biz_end_111", now);
            } else if (bizType == 103) {
                removed = new java.util.ArrayList<>();
                removed.addAll(mRegistry.removeByPrefix("hook:com.autonavi.minimap:transit:", "amap_biz_end_103", now));
                removed.addAll(mRegistry.removeByPrefix("ch2:com.autonavi.minimap:transit:", "amap_biz_end_103", now));
            } else if (bizType == 101) {
                removed = mRegistry.removeByPrefix("ch4:com.autonavi.minimap:walk:", "amap_biz_end_101", now);
            } else if (bizType == 102) {
                removed = mRegistry.removeByPrefix("ch4:com.autonavi.minimap:ride:", "amap_biz_end_102", now);
            } else if (bizType == 201 || bizType == 202) {
                removed = mRegistry.removeByPrefix("ch4:com.autonavi.minimap:taxi:", "amap_biz_end_" + bizType, now);
            } else {
                return;
            }
            if (!removed.isEmpty()) {
                FeedEnvelope last = removed.get(removed.size() - 1);
                onMutated(FeedProtocolV1.EVENT_REMOVE, FeedProtocolV1.CH_AMAP_HOOK, last.eventSeq);
            }
        }
    }

    public List<FeedEnvelope> handlePackageForceStopped(String pkg, String reason) {
        long now = System.currentTimeMillis();
        List<FeedEnvelope> removed = mRegistry.removeByPackage(pkg, reason, now);
        if (!removed.isEmpty()) {
            FeedEnvelope last = removed.get(removed.size() - 1);
            onMutated(FeedProtocolV1.EVENT_REMOVE, last.sourceChannel, last.eventSeq);
        }
        return removed;
    }

    public void clearAll() {
        long now = System.currentTimeMillis();
        FeedEnvelope clear = mRegistry.clearAll(now);
        mAssets.clear();
        onMutated(FeedProtocolV1.EVENT_CLEAR_ALL, "", clear.eventSeq);
    }

    public FeedSessionRegistry.SnapshotResult listActiveSessions(String channel, String pkg) {
        return mRegistry.listActiveSessions(channel, pkg, System.currentTimeMillis());
    }

    public FeedSessionRegistry.DeltaResult getEventsSince(long sinceSeq, int limit) {
        return mRegistry.getEventsSince(sinceSeq, limit, System.currentTimeMillis());
    }

    public FeedEnvelope getSession(String sessionKey) {
        return mRegistry.getSession(sessionKey, System.currentTimeMillis());
    }

    public int activeCount() {
        return mRegistry.activeCount(System.currentTimeMillis());
    }

    public long currentSeq() {
        return mRegistry.currentSeq();
    }

    private void onMutated(String eventType, String sourceChannel, long latestSeq) {
        try {
            mAppCtx.getContentResolver().notifyChange(SESSIONS_URI, null);
        } catch (Throwable t) {
            Log.w(TAG, "notifyChange failed", t);
        }
        // Lightweight non-sensitive wake-up broadcast carrying sequence only.
        try {
            Intent signal = new Intent(FeedProtocolV1.ACTION_FEED_CHANGED)
                    .setPackage(FeedProtocolV1.CONSUMER_HEALTH_PKG)
                    .putExtra("latestSeq", latestSeq)
                    .putExtra("eventType", eventType == null ? "" : eventType)
                    .putExtra("sourceChannel", sourceChannel == null ? "" : sourceChannel);
            if (Build.VERSION.SDK_INT >= 34) {
                Bundle opts = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
                mAppCtx.sendBroadcast(signal, null, opts);
            } else {
                mAppCtx.sendBroadcast(signal);
            }
        } catch (Throwable ignored) {
        }
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : mListeners) {
                    try {
                        l.onFeedChanged();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        schedulePersist();
    }

    private void schedulePersist() {
        synchronized (mSaveLock) {
            if (mSaveScheduled) {
                return;
            }
            mSaveScheduled = true;
        }
        mIoExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException ignored) {
                }
                synchronized (mSaveLock) {
                    mSaveScheduled = false;
                }
                writeAtomically(mRegistry.serializeState());
            }
        });
    }

    private void writeAtomically(String content) {
        if (content == null) {
            return;
        }
        File tmp = new File(mStateFile.getParentFile(), STATE_FILE + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (Throwable t) {
            Log.w(TAG, "persist feed tmp failed", t);
            return;
        }
        if (!tmp.renameTo(mStateFile)) {
            try (FileOutputStream fos = new FileOutputStream(mStateFile)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                Log.w(TAG, "persist feed state failed", t);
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
            mRegistry.restoreState(text, System.currentTimeMillis());
        } catch (Throwable t) {
            Log.w(TAG, "load feed state failed", t);
        }
    }

    private static Map<String, String> parseStringMap(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            JSONObject obj = new JSONObject(json);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = FeedEnvelope.optStr(obj, k, "");
                if (k != null && !k.isEmpty() && !v.isEmpty()) {
                    out.put(k, v);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static Map<String, byte[]> extractPicBinaries(Bundle b) {
        Map<String, byte[]> out = new LinkedHashMap<>();
        if (b == null || b.isEmpty()) {
            return out;
        }
        for (String k : b.keySet()) {
            if (k == null || k.isEmpty()) {
                continue;
            }
            try {
                byte[] bytes = b.getByteArray(k);
                if (bytes != null && bytes.length > 0) {
                    out.put(k, bytes);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }
}
