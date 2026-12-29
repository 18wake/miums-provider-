package dev.miums.verifier.feed;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java thread-safe session registry and ordered delta event log for
 * MiUMS Feed Protocol v1.
 */
public final class FeedSessionRegistry {

    public static final class DeltaResult {
        public final long latestSeq;
        public final boolean resetRequired;
        public final List<FeedEnvelope> events;

        public DeltaResult(long latestSeq, boolean resetRequired, List<FeedEnvelope> events) {
            this.latestSeq = latestSeq;
            this.resetRequired = resetRequired;
            this.events = events == null
                    ? Collections.<FeedEnvelope>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(events));
        }
    }

    public static final class SnapshotResult {
        public final long latestSeq;
        public final List<FeedEnvelope> sessions;

        public SnapshotResult(long latestSeq, List<FeedEnvelope> sessions) {
            this.latestSeq = latestSeq;
            this.sessions = sessions == null
                    ? Collections.<FeedEnvelope>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(sessions));
        }
    }

    private final Object mLock = new Object();
    private final int mMaxSessions;
    private final int mMaxEventLog;
    private final LinkedHashMap<String, FeedEnvelope> mActiveSessions = new LinkedHashMap<>(16, 0.75f, false);
    private final Map<String, Set<String>> mNotifIdIndex = new LinkedHashMap<>();
    private final Map<String, Set<String>> mEntityIdIndex = new LinkedHashMap<>();
    private final Map<String, Set<String>> mCh2IntentIndex = new LinkedHashMap<>();
    private final Deque<FeedEnvelope> mEventLog = new ArrayDeque<>();
    private long mLatestSeq = 0L;

    public FeedSessionRegistry() {
        this(FeedProtocolV1.MAX_ACTIVE_SESSIONS, FeedProtocolV1.MAX_EVENT_LOG);
    }

    public FeedSessionRegistry(int maxSessions, int maxEventLog) {
        this.mMaxSessions = Math.max(1, maxSessions);
        this.mMaxEventLog = Math.max(1, maxEventLog);
    }

    public FeedEnvelope upsert(FeedEnvelope envelope, long nowMs) {
        if (envelope == null || envelope.sessionKey.isEmpty()) {
            return null;
        }
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            if (FeedProtocolV1.EVENT_REMOVE.equals(envelope.eventType)) {
                return removeSessionLocked(envelope.sessionKey, envelope, nowMs);
            }
            FeedEnvelope prev = mActiveSessions.remove(envelope.sessionKey);
            if (prev != null) {
                unindexLocked(prev);
                if (prev.lifecycle.postTimeMs > 0L) {
                    envelope = envelope.withPreservedPostTime(prev.lifecycle.postTimeMs);
                }
                if (FeedProtocolV1.CH_CH2_INTENT.equals(envelope.sourceChannel)
                        && !envelope.assets.containsKey(FeedProtocolV1.ASSET_TURN_ICON)
                        && !envelope.payload.optBoolean("isNavigationIconChanged", false)) {
                    FeedEnvelope.AssetRef prevTurnIcon = prev.assets.get(FeedProtocolV1.ASSET_TURN_ICON);
                    if (prevTurnIcon != null) {
                        envelope = envelope.withCarriedAsset(FeedProtocolV1.ASSET_TURN_ICON, prevTurnIcon);
                    }
                }
            }
            FeedEnvelope stamped = envelope.withEventSeq(++mLatestSeq);
            mActiveSessions.put(stamped.sessionKey, stamped);
            indexLocked(stamped);
            appendEventLocked(stamped);

            while (mActiveSessions.size() > mMaxSessions) {
                Iterator<Map.Entry<String, FeedEnvelope>> it = mActiveSessions.entrySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                FeedEnvelope evicted = it.next().getValue();
                it.remove();
                unindexLocked(evicted);
                appendEventLocked(evicted.asRemoved(nowMs, "evicted_lru").withEventSeq(++mLatestSeq));
            }
            return stamped;
        }
    }

    public FeedEnvelope removeBySessionKey(String sessionKey, String reason, long nowMs) {
        if (sessionKey == null || sessionKey.isEmpty()) {
            return null;
        }
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            return removeSessionLocked(sessionKey, null, nowMs, reason);
        }
    }

    public List<FeedEnvelope> removeByNotificationId(String effectivePkg, int notificationId,
                                                     String reason, long nowMs) {
        if (notificationId == 0) {
            return Collections.emptyList();
        }
        String pkg = effectivePkg == null ? "" : effectivePkg;
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            Set<String> targets = new LinkedHashSet<>();
            String exactKey = pkg + "#" + notificationId;
            Set<String> exact = mNotifIdIndex.get(exactKey);
            if (exact != null) {
                targets.addAll(exact);
            }
            // Also check empty/xmsf fallback only if exact pkg didn't match and caller passed host pkg.
            if (targets.isEmpty() && "com.xiaomi.xmsf".equals(pkg)) {
                String suffix = "#" + notificationId;
                for (Map.Entry<String, Set<String>> e : mNotifIdIndex.entrySet()) {
                    if (e.getKey().endsWith(suffix)) {
                        targets.addAll(e.getValue());
                    }
                }
            }
            List<FeedEnvelope> removed = new ArrayList<>();
            for (String key : targets) {
                FeedEnvelope ev = removeSessionLocked(key, null, nowMs, reason);
                if (ev != null) {
                    removed.add(ev);
                }
            }
            return removed;
        }
    }

    public List<FeedEnvelope> removeByEntityIds(String effectivePkg, String intentName,
                                                List<String> entityIds, String reason, long nowMs) {
        String pkg = effectivePkg == null ? "" : effectivePkg;
        String safeIntent = intentName == null ? "" : intentName;
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            Set<String> targets = new LinkedHashSet<>();
            if (entityIds != null && !entityIds.isEmpty()) {
                for (String eid : entityIds) {
                    if (eid == null || eid.isEmpty()) {
                        continue;
                    }
                    Set<String> matched = mEntityIdIndex.get(pkg + "#" + eid);
                    if (matched != null) {
                        targets.addAll(matched);
                    }
                }
            }
            // If entity IDs were omitted or ephemeral (e.g., Amap driving singleton), match by CH2 intentName.
            if (targets.isEmpty() && !safeIntent.isEmpty()) {
                Set<String> matched = mCh2IntentIndex.get(pkg + "#" + safeIntent);
                if (matched != null) {
                    targets.addAll(matched);
                }
            }
            List<FeedEnvelope> removed = new ArrayList<>();
            for (String key : targets) {
                FeedEnvelope ev = removeSessionLocked(key, null, nowMs, reason);
                if (ev != null) {
                    removed.add(ev);
                }
            }
            return removed;
        }
    }

    public int pruneExpired(long nowMs) {
        synchronized (mLock) {
            return pruneExpiredLocked(nowMs);
        }
    }

    public DeltaResult getEventsSince(long sinceSeq, int limit, long nowMs) {
        int maxItems = limit <= 0 ? mMaxEventLog : Math.min(limit, mMaxEventLog);
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            if (sinceSeq >= mLatestSeq) {
                return new DeltaResult(mLatestSeq, false, Collections.<FeedEnvelope>emptyList());
            }
            if (mEventLog.isEmpty()) {
                return new DeltaResult(mLatestSeq, sinceSeq < mLatestSeq, Collections.<FeedEnvelope>emptyList());
            }
            long oldestSeq = mEventLog.peekFirst().eventSeq;
            if (sinceSeq < oldestSeq - 1L) {
                return new DeltaResult(mLatestSeq, true, Collections.<FeedEnvelope>emptyList());
            }
            List<FeedEnvelope> out = new ArrayList<>();
            for (FeedEnvelope ev : mEventLog) {
                if (ev.eventSeq > sinceSeq) {
                    out.add(ev);
                    if (out.size() >= maxItems) {
                        break;
                    }
                }
            }
            return new DeltaResult(mLatestSeq, false, out);
        }
    }

    public SnapshotResult listActiveSessions(String channelFilter, String pkgFilter, long nowMs) {
        String ch = channelFilter == null ? "" : channelFilter.trim();
        String pkg = pkgFilter == null ? "" : pkgFilter.trim();
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            List<FeedEnvelope> out = new ArrayList<>();
            for (FeedEnvelope env : mActiveSessions.values()) {
                if (!ch.isEmpty() && !ch.equals(env.sourceChannel)) {
                    continue;
                }
                if (!pkg.isEmpty() && !pkg.equals(env.effectivePkg)) {
                    continue;
                }
                out.add(env);
            }
            return new SnapshotResult(mLatestSeq, out);
        }
    }

    public FeedEnvelope getSession(String sessionKey, long nowMs) {
        if (sessionKey == null || sessionKey.isEmpty()) {
            return null;
        }
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            return mActiveSessions.get(sessionKey);
        }
    }

    public FeedEnvelope clearAll(long nowMs) {
        synchronized (mLock) {
            mActiveSessions.clear();
            mNotifIdIndex.clear();
            mEntityIdIndex.clear();
            mCh2IntentIndex.clear();
            FeedEnvelope clear = new FeedEnvelope(
                    FeedProtocolV1.PROTOCOL_VERSION,
                    ++mLatestSeq,
                    FeedProtocolV1.EVENT_CLEAR_ALL,
                    "",
                    "",
                    "",
                    "*",
                    "",
                    FeedProtocolV1.TPL_FOCUS_GENERIC,
                    "",
                    new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_CANCELLED, "", nowMs, nowMs, 0L),
                    new FeedEnvelope.DedupHint(0, "", "", "", "", "", false),
                    new JSONObject(),
                    Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                    "cleared_all"
            );
            appendEventLocked(clear);
            return clear;
        }
    }

    public long currentSeq() {
        synchronized (mLock) {
            return mLatestSeq;
        }
    }

    public int activeCount() {
        synchronized (mLock) {
            return mActiveSessions.size();
        }
    }

    public int activeCount(long nowMs) {
        synchronized (mLock) {
            pruneExpiredLocked(nowMs);
            return mActiveSessions.size();
        }
    }

    public String serializeState() {
        synchronized (mLock) {
            JSONObject root = new JSONObject();
            try {
                root.put("latestSeq", mLatestSeq);
                JSONArray sessions = new JSONArray();
                for (FeedEnvelope env : mActiveSessions.values()) {
                    sessions.put(env.toJson());
                }
                root.put("sessions", sessions);
            } catch (JSONException ignored) {
            }
            return root.toString();
        }
    }

    public void restoreState(String json, long nowMs) {
        if (json == null || json.trim().isEmpty()) {
            return;
        }
        try {
            JSONObject root = new JSONObject(json);
            synchronized (mLock) {
                mActiveSessions.clear();
                mNotifIdIndex.clear();
                mEntityIdIndex.clear();
                mCh2IntentIndex.clear();
                mLatestSeq = Math.max(mLatestSeq, root.optLong("latestSeq", 0L));
                JSONArray arr = root.optJSONArray("sessions");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        FeedEnvelope env = FeedEnvelope.fromJson(arr.optJSONObject(i));
                        if (env == null || env.sessionKey.isEmpty() || env.lifecycle.isExpiredAt(nowMs)) {
                            continue;
                        }
                        if (!FeedProtocolV1.EVENT_UPSERT.equals(env.eventType)) {
                            continue;
                        }
                        mActiveSessions.put(env.sessionKey, env);
                        indexLocked(env);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private FeedEnvelope removeSessionLocked(String sessionKey, FeedEnvelope providedRemoval, long nowMs) {
        return removeSessionLocked(sessionKey, providedRemoval, nowMs, "cancelled");
    }

    private FeedEnvelope removeSessionLocked(String sessionKey, FeedEnvelope providedRemoval,
                                             long nowMs, String reason) {
        FeedEnvelope existing = mActiveSessions.remove(sessionKey);
        if (existing != null) {
            unindexLocked(existing);
            FeedEnvelope ev = (providedRemoval != null ? providedRemoval : existing.asRemoved(nowMs, reason))
                    .withEventSeq(++mLatestSeq);
            appendEventLocked(ev);
            return ev;
        }
        if (providedRemoval != null) {
            FeedEnvelope ev = providedRemoval.withEventSeq(++mLatestSeq);
            appendEventLocked(ev);
            return ev;
        }
        return null;
    }

    private int pruneExpiredLocked(long nowMs) {
        if (nowMs <= 0L || mActiveSessions.isEmpty()) {
            return 0;
        }
        List<FeedEnvelope> expired = new ArrayList<>();
        Iterator<Map.Entry<String, FeedEnvelope>> it = mActiveSessions.entrySet().iterator();
        while (it.hasNext()) {
            FeedEnvelope env = it.next().getValue();
            if (env.lifecycle.isExpiredAt(nowMs)) {
                expired.add(env);
                it.remove();
            }
        }
        for (FeedEnvelope env : expired) {
            unindexLocked(env);
            appendEventLocked(env.asRemoved(nowMs, "ttl_expired").withEventSeq(++mLatestSeq));
        }
        return expired.size();
    }

    private void appendEventLocked(FeedEnvelope env) {
        mEventLog.addLast(env);
        while (mEventLog.size() > mMaxEventLog) {
            mEventLog.removeFirst();
        }
    }

    private void indexLocked(FeedEnvelope env) {
        if (env.dedupHint.notificationId != 0) {
            addIndex(mNotifIdIndex, env.effectivePkg + "#" + env.dedupHint.notificationId, env.sessionKey);
        }
        if (!env.dedupHint.entityId.isEmpty()) {
            addIndex(mEntityIdIndex, env.effectivePkg + "#" + env.dedupHint.entityId, env.sessionKey);
        }
        if (FeedProtocolV1.CH_CH2_INTENT.equals(env.sourceChannel) && !env.dedupHint.intentName.isEmpty()) {
            addIndex(mCh2IntentIndex, env.effectivePkg + "#" + env.dedupHint.intentName, env.sessionKey);
        }
    }

    private void unindexLocked(FeedEnvelope env) {
        if (env.dedupHint.notificationId != 0) {
            removeIndex(mNotifIdIndex, env.effectivePkg + "#" + env.dedupHint.notificationId, env.sessionKey);
        }
        if (!env.dedupHint.entityId.isEmpty()) {
            removeIndex(mEntityIdIndex, env.effectivePkg + "#" + env.dedupHint.entityId, env.sessionKey);
        }
        if (FeedProtocolV1.CH_CH2_INTENT.equals(env.sourceChannel) && !env.dedupHint.intentName.isEmpty()) {
            removeIndex(mCh2IntentIndex, env.effectivePkg + "#" + env.dedupHint.intentName, env.sessionKey);
        }
    }

    private static void addIndex(Map<String, Set<String>> map, String idxKey, String sessionKey) {
        Set<String> set = map.get(idxKey);
        if (set == null) {
            set = new LinkedHashSet<>();
            map.put(idxKey, set);
        }
        set.add(sessionKey);
    }

    private static void removeIndex(Map<String, Set<String>> map, String idxKey, String sessionKey) {
        Set<String> set = map.get(idxKey);
        if (set != null) {
            set.remove(sessionKey);
            if (set.isEmpty()) {
                map.remove(idxKey);
            }
        }
    }
}
