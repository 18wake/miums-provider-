package dev.miums.verifier.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import dev.miums.verifier.feed.FeedManager;
import dev.miums.verifier.model.RegistryStore;

/**
 * 通道 4: content://com.nearme.instant.platform.sharedDataCentre
 * 实现 org.hapjs.storage.StorageImpl.setSharedData 的调用契约。
 * 200 = CODE_WRITE_SHARED_SUCCESS。
 */
public final class SharedDataCentreProvider extends ContentProvider {

    public static final String AUTHORITY = "com.nearme.instant.platform.sharedDataCentre";
    public static final int CODE_WRITE_SHARED_SUCCESS = 200;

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
        RegistryStore store = RegistryStore.get(ctx);
        String caller = resolveCaller(ctx);
        String safeMethod = method == null ? "" : method;

        Bundle out = new Bundle();
        out.putInt("result", CODE_WRITE_SHARED_SUCCESS);
        String respText = "{\"result\":200}";

        if ("setOrUpdateSharedData".equals(safeMethod)) {
            String target = extras != null ? extras.getString("__target", "") : "";
            String key = extras != null ? extras.getString("__key", "") : "";
            String data = extras != null ? extras.getString("__data", "") : "";
            long expired = extras != null ? extras.getLong("__expired", 0L) : 0L;

            String serviceId = "";
            String instanceId = "";
            boolean isEnd = false;
            String summary;
            String raw;

            try {
                JSONObject env = new JSONObject();
                env.put("__target", target);
                env.put("__key", key);
                env.put("__expired", expired);
                if (data != null && !data.isEmpty()) {
                    try {
                        JSONObject dataObj = new JSONObject(data);
                        env.put("__data", dataObj);
                        serviceId = dataObj.optString("serviceId", "");
                        instanceId = dataObj.optString("serviceInstanceId", "");
                        int eventType = dataObj.optInt("eventType", -1);
                        isEnd = (eventType == 2);
                        summary = summarize(target, key, serviceId, eventType, dataObj);
                    } catch (Throwable parseErr) {
                        env.put("__data", data);
                        summary = "target=" + target + " key=" + key + " (非JSON len=" + data.length() + ")";
                    }
                } else {
                    env.put("__data", "");
                    summary = "target=" + target + " key=" + key + " (空数据)";
                }
                raw = env.toString();
            } catch (Throwable t) {
                raw = RegistryStore.bundleToJsonString(extras);
                summary = "target=" + target + " key=" + key;
            }

            store.recordCh4Push(caller, target, key, serviceId, instanceId, isEnd, summary, raw, respText);
            try {
                FeedManager.get(ctx).ingestCh4Shared(caller, target, key, data, expired);
            } catch (Throwable ignored) {
            }
            return out;
        }

        String raw = RegistryStore.bundleToJsonString(extras);
        store.recordCh4Other(caller, safeMethod, arg == null ? "unknown" : arg,
                "未知方法 arg=" + (arg == null ? "" : arg), raw, respText);
        return out;
    }

    private String summarize(String target, String key, String serviceId, int eventType, JSONObject dataObj) {
        List<String> parts = new ArrayList<>();
        if (!serviceId.isEmpty()) {
            parts.add("sid=" + serviceId);
        }
        String evLabel = eventType == 0 ? "START" : (eventType == 1 ? "UPDATE" : (eventType == 2 ? "END" : String.valueOf(eventType)));
        if (eventType >= 0) {
            parts.add("ev=" + evLabel);
        }
        if (!key.isEmpty()) {
            parts.add("key=" + key);
        }
        JSONObject body = dataObj.optJSONObject("eventBody");
        if (body != null) {
            addIf(parts, "1st", body, "first_desc");
            addIf(parts, "2nd", body, "second_desc");
            addIf(parts, "remain", body, "route_remain_dist");
            addIf(parts, "rtime", body, "route_remain_time");
            addIf(parts, "order", body, "orderStatus");
            addIf(parts, "driver", body, "driverName");
            addIf(parts, "plate", body, "plateNo");
        }
        if (parts.isEmpty()) {
            return "target=" + target;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static void addIf(List<String> out, String label, JSONObject o, String key) {
        if (o.has(key) && !o.isNull(key)) {
            String v = String.valueOf(o.opt(key));
            if (!v.isEmpty()) {
                out.add(label + "=" + v);
            }
        }
    }

    private String resolveCaller(Context ctx) {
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
        return "uid:" + uid;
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
