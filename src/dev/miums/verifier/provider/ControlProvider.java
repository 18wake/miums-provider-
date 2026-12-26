package dev.miums.verifier.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import dev.miums.verifier.model.RegistryStore;
import dev.miums.verifier.model.VerifierConfig;

/**
 * 内部控制与遥测通道: content://dev.miums.verifier.control
 * 仅允许本应用自身 UID、com.autonavi.minimap、com.tencent.map 或 com.coloros.mcs 调用。
 */
public final class ControlProvider extends ContentProvider {

    public static final String AUTHORITY = "dev.miums.verifier.control";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY);

    public static final String METHOD_PING = "ping";
    public static final String METHOD_GET_CONFIG = "getConfig";
    public static final String METHOD_REPORT_HEARTBEAT = "reportHookHeartbeat";
    public static final String METHOD_REPORT_EVENT = "reportHookEvent";
    public static final String METHOD_REPORT_OPUSH_EVENT = "reportOpushEvent";

    @Override
    public boolean onCreate() {
        Context ctx = getContext();
        if (ctx != null) {
            RegistryStore.get(ctx);
        }
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        String callerPkg = resolveCallerPackage(ctx);
        if (!isAuthorized(callerPkg)) {
            Bundle deny = new Bundle();
            deny.putBoolean("ok", false);
            deny.putString("error", "unauthorized");
            return deny;
        }

        String safeMethod = method == null ? "" : method;
        if (METHOD_PING.equals(safeMethod)) {
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            out.putString("version", "0.1.3");
            return out;
        }
        if (METHOD_GET_CONFIG.equals(safeMethod)) {
            Bundle out = VerifierConfig.load(ctx).toBundle();
            out.putBoolean("ok", true);
            return out;
        }
        if (METHOD_REPORT_HEARTBEAT.equals(safeMethod)) {
            if (extras != null) {
                String pkg = extras.getString("pkg", "");
                if (pkg == null || pkg.isEmpty()) {
                    pkg = callerPkg;
                }
                String appVer = extras.getString("appVersion", "");
                if (appVer == null || appVer.isEmpty()) {
                    appVer = extras.getString("amapVersion", "");
                }
                RegistryStore.get(ctx).recordHookHeartbeat(
                        pkg,
                        extras.getString("processName", ""),
                        appVer,
                        extras.getString("mode", ""),
                        extras.getString("dexKitStatus", ""),
                        extras.getString("targetsJson", "{}")
                );
            }
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            return out;
        }
        if (METHOD_REPORT_EVENT.equals(safeMethod)) {
            if (extras != null) {
                String pkg = (callerPkg != null && !callerPkg.isEmpty())
                        ? callerPkg
                        : extras.getString("pkg", RegistryStore.AMAP_PKG);
                RegistryStore.get(ctx).recordHookEvent(
                        pkg,
                        extras.getString("method", ""),
                        extras.getString("tag", ""),
                        extras.getString("summary", ""),
                        extras.getString("rawPayload", "")
                );
            }
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            return out;
        }
        if (METHOD_REPORT_OPUSH_EVENT.equals(safeMethod)) {
            if (Binder.getCallingUid() != Process.myUid()
                    && !RegistryStore.OPUSH_PKG.equals(callerPkg)) {
                Bundle deny = new Bundle();
                deny.putBoolean("ok", false);
                deny.putString("error", "opush_only");
                return deny;
            }
            if (extras != null) {
                String targetPkg = extras.getString("targetPkg", "");
                if (targetPkg == null || targetPkg.isEmpty()) {
                    targetPkg = RegistryStore.OPUSH_PKG;
                }
                RegistryStore.get(ctx).recordOpushEvent(
                        targetPkg,
                        extras.getString("kind", ""),
                        extras.getString("method", ""),
                        extras.getString("tag", ""),
                        extras.getString("summary", ""),
                        extras.getString("rawPayload", ""),
                        extras.getString("maskedRegId", ""),
                        extras.getBoolean("isRegEvent", false),
                        extras.getBoolean("isDownlinkEvent", false),
                        extras.getBoolean("isFluidCloudHit", false),
                        extras.getBoolean("isSkipOrReject", false)
                );
            }
            Bundle out = new Bundle();
            out.putBoolean("ok", true);
            return out;
        }
        return null;
    }

    private boolean isAuthorized(String callerPkg) {
        if (Binder.getCallingUid() == Process.myUid()) {
            return true;
        }
        return RegistryStore.AMAP_PKG.equals(callerPkg)
                || RegistryStore.TMAP_PKG.equals(callerPkg)
                || RegistryStore.OPUSH_PKG.equals(callerPkg);
    }

    private String resolveCallerPackage(Context ctx) {
        try {
            String cp = getCallingPackage();
            if (cp != null && !cp.isEmpty()) {
                return cp;
            }
        } catch (Throwable ignored) {
        }
        int uid = Binder.getCallingUid();
        try {
            PackageManager pm = ctx.getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null && pkgs.length > 0 && pkgs[0] != null) {
                return pkgs[0];
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
