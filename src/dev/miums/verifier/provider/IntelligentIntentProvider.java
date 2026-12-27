package dev.miums.verifier.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import dev.miums.verifier.feed.FeedManager;
import dev.miums.verifier.model.RegistryStore;

/**
 * 通道 2: content://IntelligentIntent
 * 实现高德实际调用的 queryFeature / shareIntent / deleteIntent / deleteEntity / getSid 契约。
 * 注意：外层 result JSON 中的 data 必须是 JSON 字符串（非嵌套 JSONObject），
 * 因为高德使用 new JSONObject(jSONObject.optString("data")).optBoolean("querySupportIntent")。
 */
public final class IntelligentIntentProvider extends ContentProvider {

    public static final String AUTHORITY = "IntelligentIntent";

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

        if ("queryFeature".equals(safeMethod)) {
            return handleQueryFeature(store, caller, arg, extras);
        }
        if ("shareIntent".equals(safeMethod)) {
            return handleShareIntent(ctx, store, caller, extras);
        }
        if ("deleteIntent".equals(safeMethod) || "deleteEntity".equals(safeMethod)) {
            return handleDelete(ctx, store, caller, safeMethod, extras);
        }
        if ("getSid".equals(safeMethod)) {
            return handleGetSid(store, caller, extras);
        }

        // Catch-all for unknown methods so we capture every probe
        String resp = "{\"code\":0,\"message\":\"success\"}";
        String raw = RegistryStore.bundleToJsonString(extras);
        String summary = "未知方法 arg=" + (arg == null ? "" : arg);
        store.recordCh2Other(caller, safeMethod, arg == null ? "unknown" : arg, summary, raw, resp);
        Bundle out = new Bundle();
        out.putString("result", resp);
        return out;
    }

    private Bundle handleQueryFeature(RegistryStore store, String caller, String arg, Bundle extras) {
        String intentName = extras != null ? extras.getString("intentName") : null;
        List<String> intentNames = extras != null ? extras.getStringArrayList("intentNames") : null;

        JSONObject inner = new JSONObject();
        try {
            if ("enableIntelligentIntent".equals(arg)) {
                inner.put("enableIntelligentIntent", true);
            } else if ("querySupportIntent".equals(arg) || arg == null || arg.isEmpty()) {
                inner.put("querySupportIntent", true);
            } else if ("querySupportIntentByPackage".equals(arg)) {
                inner.put("querySupportIntent", true);
                inner.put("enableIntelligentIntent", true);
                if (intentNames != null && !intentNames.isEmpty()) {
                    JSONObject map = new JSONObject();
                    for (String name : intentNames) {
                        map.put(name, true);
                    }
                    inner.put("intentSupportMap", map);
                }
            } else {
                inner.put("querySupportIntent", true);
                inner.put("enableIntelligentIntent", true);
                inner.put(arg, true);
            }
        } catch (Throwable ignored) {
        }

        JSONObject outer = new JSONObject();
        try {
            outer.put("code", 0);
            outer.put("message", "call method success");
            // CRITICAL: data must be a JSON-encoded string!
            outer.put("data", inner.toString());
        } catch (Throwable ignored) {
        }
        String resp = outer.toString();

        String raw = makeMetaJson("queryFeature", arg, extras);
        StringBuilder sum = new StringBuilder();
        sum.append("arg=").append(arg == null ? "null" : arg);
        if (intentName != null && !intentName.isEmpty()) {
            sum.append(" intent=").append(intentName);
        } else if (intentNames != null && !intentNames.isEmpty()) {
            sum.append(" intents=").append(intentNames.size());
        }
        String tag = (intentName != null && !intentName.isEmpty())
                ? intentName : (arg == null || arg.isEmpty() ? "queryFeature" : arg);
        store.recordCh2Probe(caller, "queryFeature", tag, intentName, intentNames, sum.toString(), raw, resp);

        Bundle out = new Bundle();
        out.putString("result", resp);
        return out;
    }

    private Bundle handleShareIntent(Context ctx, RegistryStore store, String caller, Bundle extras) {
        String intentData = extras != null ? extras.getString("intentData") : null;
        String resp = "{\"code\":0,\"message\":\"success\"}";

        String intentName = "";
        String serviceId = "";
        String entityId = "";
        String summary;
        String raw = intentData != null && !intentData.isEmpty()
                ? intentData : RegistryStore.bundleToJsonString(extras);

        if (intentData != null && !intentData.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(intentData);
                intentName = obj.optString("intentName", "");
                entityId = obj.optString("identifier", obj.optString("entityId", ""));
                serviceId = extractServiceId(obj);
                JSONObject entity = obj.optJSONObject("intentEntity");
                if (serviceId.isEmpty() && entity != null) {
                    serviceId = extractServiceId(entity);
                }
                summary = summarizeShare(intentName, serviceId, obj, entity);
            } catch (Throwable t) {
                summary = "intentData 解析失败: " + t.getMessage() + " len=" + intentData.length();
            }
        } else {
            summary = "收到空 intentData";
        }

        store.recordCh2Share(caller, intentName, serviceId, entityId, summary, raw, resp);
        if (intentData != null && !intentData.isEmpty()) {
            try {
                FeedManager.get(ctx).ingestCh2Share(caller, intentData);
            } catch (Throwable ignored) {
            }
        }

        Bundle out = new Bundle();
        out.putString("result", resp);
        return out;
    }

    private static String extractServiceId(JSONObject obj) {
        if (obj == null || !obj.has("serviceId") || obj.isNull("serviceId")) {
            return "";
        }
        return extractServiceIdValue(obj.opt("serviceId"), 0);
    }

    private static String extractServiceIdValue(Object rawSid, int depth) {
        if (rawSid == null || rawSid == JSONObject.NULL || depth > 4) {
            return "";
        }
        if (rawSid instanceof JSONObject) {
            JSONObject sidObj = (JSONObject) rawSid;
            if (sidObj.has("default") && !sidObj.isNull("default")) {
                String def = extractServiceIdValue(sidObj.opt("default"), depth + 1);
                if (!def.isEmpty()) {
                    return def;
                }
            }
            if (sidObj.has("map") && !sidObj.isNull("map")) {
                String mapVal = extractServiceIdValue(sidObj.opt("map"), depth + 1);
                if (!mapVal.isEmpty()) {
                    return mapVal;
                }
            }
            java.util.Iterator<String> it = sidObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("default".equals(k) || "map".equals(k)) {
                    continue;
                }
                String v = extractServiceIdValue(sidObj.opt(k), depth + 1);
                if (!v.isEmpty()) {
                    return v;
                }
            }
            return sidObj.toString();
        }
        String s = String.valueOf(rawSid).trim();
        return "null".equals(s) ? "" : s;
    }

    private Bundle handleDelete(Context ctx, RegistryStore store, String caller, String method, Bundle extras) {
        String intentName = extras != null ? extras.getString("intentName") : "";
        ArrayList<String> ids = null;
        if (extras != null) {
            ids = extras.getStringArrayList("entityIds");
            if (ids == null || ids.isEmpty()) {
                ids = extras.getStringArrayList("identifiers");
            }
        }
        String resp = "{\"code\":0,\"message\":\"success\"}";
        String raw = RegistryStore.bundleToJsonString(extras);
        String summary = "intent=" + (intentName == null ? "" : intentName)
                + " ids=" + (ids == null ? "[]" : ids.toString());
        store.recordCh2Delete(caller, method, intentName, ids, summary, raw, resp);
        try {
            FeedManager.get(ctx).ingestCh2Delete(caller, intentName, ids);
        } catch (Throwable ignored) {
        }

        Bundle out = new Bundle();
        out.putString("result", resp);
        return out;
    }

    private Bundle handleGetSid(RegistryStore store, String caller, Bundle extras) {
        JSONObject inner = new JSONObject();
        JSONObject outer = new JSONObject();
        try {
            inner.put("sid", "miums_verifier_sid");
            inner.put("type", "sid");
            inner.put("expire_in", -1);
            outer.put("code", 0);
            outer.put("message", "call method success");
            outer.put("data", inner.toString());
        } catch (Throwable ignored) {
        }
        String resp = outer.toString();
        String raw = makeMetaJson("getSid", null, extras);
        store.recordCh2Probe(caller, "getSid", "getSid", null, null, "返回测试 sid", raw, resp);

        Bundle out = new Bundle();
        out.putString("result", resp);
        return out;
    }

    private String summarizeShare(String intentName, String serviceId, JSONObject root, JSONObject entity) {
        List<String> parts = new ArrayList<>();
        if (!serviceId.isEmpty()) {
            parts.add("sid=" + serviceId);
        }
        int status = root.optInt("status", Integer.MIN_VALUE);
        if (status != Integer.MIN_VALUE) {
            parts.add("status=" + status);
        }
        JSONObject src = entity != null ? entity : root;
        JSONObject nested = src.optJSONObject("intentBody");
        if (nested == null) {
            nested = root.optJSONObject("extra");
        }

        // Compact driving maneuver line if present
        String op = optStr(src, nested, "operation");
        String dist = optStr(src, nested, "distance");
        String unit = optStr(src, nested, "distanceUnit");
        String subTitle = optStr(src, nested, "subTitle");
        if (!op.isEmpty() || !dist.isEmpty() || !subTitle.isEmpty()) {
            StringBuilder move = new StringBuilder();
            if (!op.isEmpty()) move.append(op).append(' ');
            if (!dist.isEmpty()) move.append(dist).append(unit);
            if (!subTitle.isEmpty()) {
                if (move.length() > 0) move.append(" -> ");
                move.append(subTitle);
            }
            parts.add(move.toString().trim());
        } else {
            appendField(parts, "title", src, nested, "title");
            appendField(parts, "1st", src, nested, "first_desc");
            appendField(parts, "2nd", src, nested, "second_desc");
        }

        JSONArray lanes = src.optJSONArray("directionIcons");
        if (lanes == null && nested != null) {
            lanes = nested.optJSONArray("directionIcons");
        }
        if (lanes != null && lanes.length() > 0) {
            parts.add("lanes=" + lanes.length());
        }
        appendField(parts, "remain", src, nested, "route_remain_dist");
        appendField(parts, "rtime", src, nested, "route_remain_time");
        appendField(parts, "dist", src, nested, "remainDist");
        appendField(parts, "time", src, nested, "remainTime");
        appendField(parts, "tlStatus", src, nested, "trafficLightStatus");
        appendField(parts, "tlSec", src, nested, "trafficLightRemainSeconds");
        appendField(parts, "cdTs", src, nested, "countDownTimestamp");
        appendField(parts, "light", src, nested, "lightColor");
        appendField(parts, "cd", src, nested, "countdown");

        if (parts.isEmpty()) {
            return (intentName.isEmpty() ? "shareIntent" : intentName) + " (已收到 JSON)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static String optStr(JSONObject primary, JSONObject fallback, String key) {
        if (primary != null && primary.has(key) && !primary.isNull(key)) {
            return String.valueOf(primary.opt(key)).trim();
        }
        if (fallback != null && fallback.has(key) && !fallback.isNull(key)) {
            return String.valueOf(fallback.opt(key)).trim();
        }
        return "";
    }

    private static void appendField(List<String> out, String label, JSONObject primary,
                                    JSONObject fallback, String key) {
        String v = "";
        if (primary != null && primary.has(key) && !primary.isNull(key)) {
            v = String.valueOf(primary.opt(key));
        } else if (fallback != null && fallback.has(key) && !fallback.isNull(key)) {
            v = String.valueOf(fallback.opt(key));
        }
        if (!v.isEmpty()) {
            out.add(label + "=" + v);
        }
    }

    private static String makeMetaJson(String method, String arg, Bundle extras) {
        JSONObject o = new JSONObject();
        try {
            o.put("method", method);
            o.put("arg", arg == null ? JSONObject.NULL : arg);
            o.put("extras", new JSONObject(RegistryStore.bundleToJsonString(extras)));
        } catch (Throwable ignored) {
        }
        return o.toString();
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
        Context ctx = getContext();
        if (ctx != null) {
            RegistryStore.get(ctx).recordCh2Other(resolveCaller(ctx), "query",
                    uri != null ? uri.getLastPathSegment() : "null",
                    "URI=" + uri + " sel=" + selection,
                    "{\"uri\":\"" + uri + "\",\"selection\":\"" + selection + "\"}", "null");
        }
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        Context ctx = getContext();
        if (ctx != null) {
            RegistryStore.get(ctx).recordCh2Other(resolveCaller(ctx), "insert",
                    uri != null ? uri.getLastPathSegment() : "null",
                    "URI=" + uri, String.valueOf(values), "null");
        }
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        Context ctx = getContext();
        if (ctx != null) {
            RegistryStore.get(ctx).recordCh2Other(resolveCaller(ctx), "delete",
                    uri != null ? uri.getLastPathSegment() : "null",
                    "URI=" + uri, "sel=" + selection, "0");
        }
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        Context ctx = getContext();
        if (ctx != null) {
            RegistryStore.get(ctx).recordCh2Other(resolveCaller(ctx), "update",
                    uri != null ? uri.getLastPathSegment() : "null",
                    "URI=" + uri, String.valueOf(values), "0");
        }
        return 0;
    }
}
