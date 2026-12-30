package dev.miums.verifier.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import org.json.JSONArray;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

import dev.miums.verifier.feed.FeedEnvelope;
import dev.miums.verifier.feed.FeedManager;
import dev.miums.verifier.feed.FeedProtocolV1;
import dev.miums.verifier.feed.FeedSessionRegistry;

/**
 * Exported read-only MiUMS Feed Protocol v1 endpoint:
 * {@code content://dev.miums.provider.feed}
 *
 * <p>Strictly isolated from internal telemetry ({@link ControlProvider}).
 * Only allows self UID, root/shell (0/2000), {@code com.heytap.health},
 * and {@code dev.ohealth.bridge}.</p>
 */
public final class LiveFeedProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        Context ctx = getContext();
        if (ctx != null) {
            FeedManager.get(ctx);
        }
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        enforceConsumerAllowed(ctx);
        FeedManager mgr = FeedManager.get(ctx);
        String safeMethod = method == null ? "" : method;

        if (FeedProtocolV1.METHOD_PING.equals(safeMethod)) {
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            out.putInt("protocolVersion", FeedProtocolV1.PROTOCOL_VERSION);
            out.putLong("latestSeq", mgr.currentSeq());
            out.putLong("uptimeMs", mgr.uptimeMs());
            return out;
        }

        if (FeedProtocolV1.METHOD_GET_CAPABILITIES.equals(safeMethod)) {
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            out.putInt("protocolVersion", FeedProtocolV1.PROTOCOL_VERSION);
            out.putString("providerPkg", ctx.getPackageName());
            out.putString("providerVersion", getSelfVersion(ctx));
            out.putStringArray("channels", new String[]{
                    FeedProtocolV1.CH_CH2_INTENT,
                    FeedProtocolV1.CH_CH4_SHARED,
                    FeedProtocolV1.CH_CH6_MIPUSH,
                    FeedProtocolV1.CH_CH6_LOCAL_FOCUS,
                    FeedProtocolV1.CH_AMAP_HOOK
            });
            out.putLong("currentSeq", mgr.currentSeq());
            out.putInt("activeCount", mgr.activeCount());
            out.putInt("assetCount", mgr.assets().assetCount());
            return out;
        }

        if (FeedProtocolV1.METHOD_GET_EVENTS_SINCE.equals(safeMethod)) {
            long sinceSeq = extras != null ? extras.getLong("sinceSeq", 0L) : 0L;
            int limit = extras != null ? extras.getInt("limit", FeedProtocolV1.MAX_EVENT_LOG)
                    : FeedProtocolV1.MAX_EVENT_LOG;
            FeedSessionRegistry.DeltaResult delta = mgr.getEventsSince(sinceSeq, limit);
            JSONArray arr = new JSONArray();
            for (FeedEnvelope env : delta.events) {
                arr.put(env.toJson());
            }
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            out.putInt("protocolVersion", FeedProtocolV1.PROTOCOL_VERSION);
            out.putLong("latestSeq", delta.latestSeq);
            out.putBoolean("resetRequired", delta.resetRequired);
            out.putString("eventsJson", arr.toString());
            return out;
        }

        if (FeedProtocolV1.METHOD_LIST_ACTIVE_SESSIONS.equals(safeMethod)) {
            String channel = extras != null ? extras.getString("channel", "") : "";
            String pkg = extras != null ? extras.getString("pkg", "") : "";
            FeedSessionRegistry.SnapshotResult snap = mgr.listActiveSessions(channel, pkg);
            JSONArray arr = new JSONArray();
            for (FeedEnvelope env : snap.sessions) {
                arr.put(env.toJson());
            }
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            out.putInt("protocolVersion", FeedProtocolV1.PROTOCOL_VERSION);
            out.putLong("latestSeq", snap.latestSeq);
            out.putInt("activeCount", snap.sessions.size());
            out.putString("sessionsJson", arr.toString());
            return out;
        }

        if (FeedProtocolV1.METHOD_GET_SESSION.equals(safeMethod)) {
            String sessionKey = (arg != null && !arg.isEmpty())
                    ? arg
                    : (extras != null ? extras.getString("sessionKey", "") : "");
            FeedEnvelope env = mgr.getSession(sessionKey);
            Bundle out = new Bundle();
            out.putBoolean("ok", env != null);
            out.putInt("protocolVersion", FeedProtocolV1.PROTOCOL_VERSION);
            if (env != null) {
                out.putString("sessionJson", env.toJson().toString());
            }
            return out;
        }

        Bundle out = new Bundle();
        out.putBoolean("ok", false);
        out.putString("error", "unsupported_method:" + safeMethod);
        return out;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null) {
            throw new FileNotFoundException("Provider context unavailable");
        }
        enforceConsumerAllowed(ctx);
        if (!"r".equals(mode)) {
            throw new SecurityException("Read-only provider: mode=" + mode);
        }
        if (uri == null || !FeedProtocolV1.AUTHORITY.equals(uri.getAuthority())) {
            throw new FileNotFoundException("Invalid URI");
        }
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() != 2 || !"asset".equals(segs.get(0))) {
            throw new FileNotFoundException("Unsupported path: " + uri.getPath());
        }
        String hash = segs.get(1);
        File assetFile = FeedManager.get(ctx).assets().resolveAssetFile(hash);
        if (assetFile == null || !assetFile.isFile()) {
            throw new FileNotFoundException("Asset not found: " + hash);
        }
        return ParcelFileDescriptor.open(assetFile, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        Context ctx = getContext();
        if (ctx == null || uri == null) {
            return null;
        }
        List<String> segs = uri.getPathSegments();
        if (segs != null && segs.size() == 2 && "asset".equals(segs.get(0))) {
            return FeedManager.get(ctx).assets().resolveMime(segs.get(1));
        }
        if (segs != null && segs.size() == 1 && "sessions".equals(segs.get(0))) {
            return "application/json";
        }
        return null;
    }

    private void enforceConsumerAllowed(Context ctx) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid() || uid == 0 || uid == 2000) {
            return;
        }
        try {
            String cp = getCallingPackage();
            if (FeedProtocolV1.CONSUMER_HEALTH_PKG.equals(cp)
                    || FeedProtocolV1.CONSUMER_OHEALTH_BRIDGE_PKG.equals(cp)) {
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null) {
                for (String pkg : pkgs) {
                    if (FeedProtocolV1.CONSUMER_HEALTH_PKG.equals(pkg)
                            || FeedProtocolV1.CONSUMER_OHEALTH_BRIDGE_PKG.equals(pkg)) {
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        throw new SecurityException("Unauthorized MiUMS Feed consumer uid=" + uid);
    }

    private static String getSelfVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only feed provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only feed provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only feed provider");
    }
}
