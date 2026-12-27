package dev.miums.verifier.xposed;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java inspector for HyperOS focus notification / Super Island payloads
 * (miui.focus.param, miui.focus.param.custom, miui.focus.pic_*).
 * Zero Android imports so it can be unit tested directly on host JVM.
 */
final class FocusParamInspector {

    static final String KEY_FOCUS_PARAM = "miui.focus.param";
    static final String KEY_FOCUS_PARAM_CUSTOM = "miui.focus.param.custom";
    static final String KEY_FOCUS_PICS = "miui.focus.pics";
    static final String KEY_PIC_PREFIX = "miui.focus.pic_";

    private static final Pattern ATTACH_PATTERN = Pattern.compile("attachMiuiFocusExtras\\s*=\\s*(true|false)");
    private static final Pattern PROXY_PATTERN = Pattern.compile("allowIslandProxy\\s*=\\s*(true|false)");

    private FocusParamInspector() {
    }

    static final class InspectionResult {
        final boolean hasFocus;
        final String protocolShape;
        final String orderId;
        final String notifyId;
        final String scene;
        final String business;
        final String sequence;
        final boolean cancel;
        final boolean updatable;
        final int timeout;
        final boolean hasParamIsland;
        final boolean hasProgressBar;
        final int progress;
        final String title;
        final String content;
        final String islandSummary;
        final boolean hasCustomParam;
        final List<String> picKeys;
        final Map<String, String> sanitizedPicSources;
        final String summary;
        final String rawJson;

        InspectionResult(boolean hasFocus,
                         String protocolShape,
                         String orderId,
                         String notifyId,
                         String scene,
                         String business,
                         String sequence,
                         boolean cancel,
                         boolean updatable,
                         int timeout,
                         boolean hasParamIsland,
                         boolean hasProgressBar,
                         int progress,
                         String title,
                         String content,
                         String islandSummary,
                         boolean hasCustomParam,
                         List<String> picKeys,
                         Map<String, String> sanitizedPicSources,
                         String summary,
                         String rawJson) {
            this.hasFocus = hasFocus;
            this.protocolShape = safe(protocolShape);
            this.orderId = safe(orderId);
            this.notifyId = safe(notifyId);
            this.scene = safe(scene);
            this.business = safe(business);
            this.sequence = safe(sequence);
            this.cancel = cancel;
            this.updatable = updatable;
            this.timeout = timeout;
            this.hasParamIsland = hasParamIsland;
            this.hasProgressBar = hasProgressBar;
            this.progress = progress;
            this.title = safe(title);
            this.content = safe(content);
            this.islandSummary = safe(islandSummary);
            this.hasCustomParam = hasCustomParam;
            this.picKeys = picKeys == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(picKeys));
            this.sanitizedPicSources = sanitizedPicSources == null
                    ? Collections.<String, String>emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(sanitizedPicSources));
            this.summary = safe(summary);
            this.rawJson = safe(rawJson);
        }

        static InspectionResult none() {
            return new InspectionResult(false, "none", "", "", "", "", "",
                    false, false, 0, false, false, -1, "", "", "", false,
                    null, null, "", "{}");
        }
    }

    static final class SessionIdentity {
        final String sessionKey;
        final String idStrategy;

        SessionIdentity(String sessionKey, String idStrategy) {
            this.sessionKey = safe(sessionKey);
            this.idStrategy = safe(idStrategy);
        }
    }

    /**
     * Resolves a deterministic per-session key distinguishing both different apps under
     * com.xiaomi.xmsf and multiple concurrent orders/scenes within the same app.
     */
    static SessionIdentity resolveSessionIdentity(String targetPkg, InspectionResult insp, int notificationId) {
        String pkg = (targetPkg != null && !targetPkg.isEmpty()) ? targetPkg : "unknown";
        String scene = insp != null ? nonBlank(insp.scene) : "";
        String biz = insp != null ? nonBlank(insp.business) : "";
        String scope = !scene.isEmpty() ? scene : (!biz.isEmpty() ? biz : "default");
        String orderId = insp != null ? nonBlank(insp.orderId) : "";
        String notifyId = insp != null ? nonBlank(insp.notifyId) : "";
        if (!orderId.isEmpty()) {
            return new SessionIdentity(pkg + "|" + scope + "|order:" + orderId + "|nid:" + notificationId, "orderId");
        }
        if (!notifyId.isEmpty()) {
            return new SessionIdentity(pkg + "|" + scope + "|notify:" + notifyId + "|nid:" + notificationId, "notifyId");
        }
        return new SessionIdentity(pkg + "|" + scope + "|nid:" + notificationId, "notificationId_fallback");
    }

    static InspectionResult inspect(Map<String, String> extrasMap, String notifTitle, String notifDesc) {
        if (extrasMap == null || extrasMap.isEmpty()) {
            return InspectionResult.none();
        }
        String focusParam = extrasMap.get(KEY_FOCUS_PARAM);
        String focusCustom = extrasMap.get(KEY_FOCUS_PARAM_CUSTOM);
        Map<String, String> picEntries = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : extrasMap.entrySet()) {
            String k = e.getKey();
            if (k != null && k.startsWith(KEY_PIC_PREFIX)) {
                picEntries.put(k, e.getValue());
            }
        }
        return inspectRaw(focusParam, focusCustom, picEntries, notifTitle, notifDesc);
    }

    static InspectionResult inspectRaw(String focusParamJson,
                                       String focusParamCustomJson,
                                       Map<String, String> picEntries,
                                       String notifTitle,
                                       String notifDesc) {
        boolean hasParam = focusParamJson != null && !focusParamJson.trim().isEmpty();
        boolean hasCustom = focusParamCustomJson != null && !focusParamCustomJson.trim().isEmpty();
        if (!hasParam && !hasCustom) {
            return InspectionResult.none();
        }

        List<String> picKeys = new ArrayList<>();
        Map<String, String> sanitizedPics = new LinkedHashMap<>();
        if (picEntries != null) {
            for (Map.Entry<String, String> e : picEntries.entrySet()) {
                String k = e.getKey();
                if (k == null || k.isEmpty()) {
                    continue;
                }
                picKeys.add(k);
                String val = e.getValue();
                if (val != null && !val.isEmpty()) {
                    sanitizedPics.put(k, sanitizeUrl(val));
                }
            }
        }

        String shape = "invalid";
        String orderId = "";
        String notifyId = "";
        String scene = "";
        String business = "";
        String sequence = "";
        boolean cancel = false;
        boolean updatable = false;
        int timeout = 0;
        boolean hasParamIsland = false;
        boolean hasProgressBar = false;
        int progress = -1;
        String title = "";
        String content = "";
        String islandSummary = "";
        String parseError = "";

        JSONObject parsedFocusObj = null;
        if (hasParam) {
            try {
                JSONObject root = new JSONObject(focusParamJson);
                parsedFocusObj = root;

                List<JSONObject> scopes = new ArrayList<>();
                JSONObject v2 = root.optJSONObject("param_v2");
                JSONObject v1 = root.optJSONObject("param_v1");
                if (v2 != null) {
                    shape = "param_v2";
                    scopes.add(v2);
                    if (v1 != null) {
                        scopes.add(v1);
                    }
                    scopes.add(root);
                } else if (v1 != null) {
                    shape = "param_v1";
                    scopes.add(v1);
                    scopes.add(root);
                } else {
                    shape = "flat";
                    scopes.add(root);
                }

                orderId = findFirstString(scopes, "orderId");
                notifyId = findFirstString(scopes, "notifyId");
                scene = findFirstString(scopes, "scene");
                business = findFirstString(scopes, "business");
                sequence = findFirstScalar(scopes, "sequence");
                cancel = findFirstBoolean(scopes, "cancel", false);
                updatable = findFirstBoolean(scopes, "updatable", false);
                timeout = findFirstInt(scopes, "timeout", 0);

                for (JSONObject sc : scopes) {
                    if (!hasParamIsland && sc.has("param_island") && !sc.isNull("param_island")) {
                        hasParamIsland = true;
                        Object islandObj = sc.opt("param_island");
                        if (islandObj instanceof JSONObject) {
                            islandSummary = extractIslandSummary((JSONObject) islandObj);
                        }
                    }
                    if (!hasProgressBar) {
                        JSONObject pb = sc.optJSONObject("progressBar");
                        if (pb == null) {
                            pb = sc.optJSONObject("multiProgressInfo");
                        }
                        if (pb != null) {
                            hasProgressBar = true;
                            if (pb.has("progress") && !pb.isNull("progress")) {
                                int p = pb.optInt("progress", -1);
                                if (p >= 0) {
                                    progress = Math.min(100, p);
                                }
                            }
                        }
                    }
                    if (title.isEmpty() || content.isEmpty()) {
                        JSONObject baseInfo = sc.optJSONObject("baseInfo");
                        if (baseInfo != null) {
                            if (title.isEmpty()) {
                                title = nonBlank(baseInfo.optString("title", ""));
                            }
                            if (content.isEmpty()) {
                                content = nonBlank(baseInfo.optString("content", ""));
                            }
                        }
                        JSONObject hintInfo = sc.optJSONObject("hintInfo");
                        if (hintInfo != null && title.isEmpty()) {
                            title = nonBlank(hintInfo.optString("title", ""));
                        }
                    }
                    if (title.isEmpty()) {
                        title = nonBlank(sc.optString("title", ""));
                    }
                    if (content.isEmpty()) {
                        content = nonBlank(sc.optString("content", ""));
                    }
                    JSONObject picInfo = sc.optJSONObject("picInfo");
                    if (picInfo != null) {
                        collectPicKeysFromObject(picInfo, picKeys);
                    }
                }
            } catch (Throwable t) {
                shape = "invalid";
                parseError = t.getClass().getSimpleName() + ": " + safe(t.getMessage());
            }
        } else {
            shape = "custom_only";
        }

        if (title.isEmpty()) {
            title = nonBlank(notifTitle);
        }
        if (content.isEmpty()) {
            content = nonBlank(notifDesc);
        }

        StringBuilder sum = new StringBuilder();
        sum.append("shape=").append(shape);
        if (!scene.isEmpty()) {
            sum.append(" scene=").append(scene);
        } else if (!business.isEmpty()) {
            sum.append(" biz=").append(business);
        }
        if (!orderId.isEmpty()) {
            sum.append(" orderId=").append(orderId);
        } else if (!notifyId.isEmpty()) {
            sum.append(" notifyId=").append(notifyId);
        }
        if (!sequence.isEmpty()) {
            sum.append(" seq=").append(sequence);
        }
        if (cancel) {
            sum.append(" cancel=true");
        } else if (updatable) {
            sum.append(" updatable=true");
        }
        if (hasParamIsland) {
            sum.append(" island=true");
        }
        if (hasProgressBar) {
            sum.append(" progress=").append(progress >= 0 ? String.valueOf(progress) : "?");
        }
        if (!picKeys.isEmpty()) {
            sum.append(" pics=").append(picKeys.size());
        }
        if (hasCustom) {
            sum.append(" custom=true");
        }
        if (!title.isEmpty()) {
            sum.append(" title=").append(truncate(title, 40));
        }
        if (!parseError.isEmpty()) {
            sum.append(" err=").append(parseError);
        }

        JSONObject raw = new JSONObject();
        try {
            raw.put("protocolShape", shape);
            if (!orderId.isEmpty()) raw.put("orderId", orderId);
            if (!notifyId.isEmpty()) raw.put("notifyId", notifyId);
            if (!scene.isEmpty()) raw.put("scene", scene);
            if (!business.isEmpty()) raw.put("business", business);
            if (!sequence.isEmpty()) raw.put("sequence", sequence);
            raw.put("cancel", cancel);
            raw.put("updatable", updatable);
            if (timeout > 0) raw.put("timeout", timeout);
            raw.put("hasParamIsland", hasParamIsland);
            if (!islandSummary.isEmpty()) raw.put("islandSummary", islandSummary);
            raw.put("hasProgressBar", hasProgressBar);
            if (progress >= 0) raw.put("progress", progress);
            if (!title.isEmpty()) raw.put("title", title);
            if (!content.isEmpty()) raw.put("content", content);
            raw.put("hasCustomParam", hasCustom);
            if (!parseError.isEmpty()) raw.put("parseError", parseError);

            JSONArray pkArr = new JSONArray();
            for (String pk : picKeys) {
                pkArr.put(pk);
            }
            raw.put("picKeys", pkArr);

            JSONObject picSrcObj = new JSONObject();
            for (Map.Entry<String, String> e : sanitizedPics.entrySet()) {
                picSrcObj.put(e.getKey(), e.getValue());
            }
            raw.put("picSources", picSrcObj);

            if (hasParam) {
                raw.put(KEY_FOCUS_PARAM, parsedFocusObj != null ? parsedFocusObj : focusParamJson);
            }
            if (hasCustom) {
                try {
                    raw.put(KEY_FOCUS_PARAM_CUSTOM, new JSONObject(focusParamCustomJson));
                } catch (Throwable ignored) {
                    raw.put(KEY_FOCUS_PARAM_CUSTOM, focusParamCustomJson);
                }
            }
        } catch (Throwable ignored) {
        }

        return new InspectionResult(
                true, shape, orderId, notifyId, scene, business, sequence,
                cancel, updatable, timeout, hasParamIsland, hasProgressBar, progress,
                title, content, islandSummary, hasCustom, picKeys, sanitizedPics,
                sum.toString(), raw.toString()
        );
    }

    /**
     * Strips query parameters and fragments from picture URLs to avoid leaking signed tokens.
     * Preserves scheme://host[:port]/path (or raw non-URL marker like a bundle key).
     */
    static String sanitizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            try {
                URI uri = new URI(trimmed);
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if (scheme != null && host != null) {
                    StringBuilder sb = new StringBuilder();
                    sb.append(scheme).append("://").append(host);
                    if (uri.getPort() > 0) {
                        sb.append(':').append(uri.getPort());
                    }
                    String path = uri.getRawPath();
                    if (path != null && !path.isEmpty()) {
                        sb.append(path);
                    }
                    return sb.toString();
                }
            } catch (Throwable ignored) {
            }
            int q = trimmed.indexOf('?');
            int h = trimmed.indexOf('#');
            int cut = trimmed.length();
            if (q >= 0 && q < cut) cut = q;
            if (h >= 0 && h < cut) cut = h;
            return trimmed.substring(0, cut);
        }
        int q = trimmed.indexOf('?');
        int h = trimmed.indexOf('#');
        int cut = trimmed.length();
        if (q >= 0 && q < cut) cut = q;
        if (h >= 0 && h < cut) cut = h;
        return trimmed.substring(0, cut);
    }

    static Boolean parseAttachFlagFromPlanString(String planToString) {
        return parseBooleanFromPattern(ATTACH_PATTERN, planToString);
    }

    static Boolean parseProxyFlagFromPlanString(String planToString) {
        return parseBooleanFromPattern(PROXY_PATTERN, planToString);
    }

    private static Boolean parseBooleanFromPattern(Pattern pattern, String input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        Matcher m = pattern.matcher(input);
        if (!m.find()) {
            return null;
        }
        return "true".equals(m.group(1));
    }

    private static String extractIslandSummary(JSONObject island) {
        StringBuilder sb = new StringBuilder();
        String bigLeft = extractText(island.optJSONObject("bigIslandArea"), "imageTextInfoLeft", "textInfo", "title");
        String bigRight = extractText(island.optJSONObject("bigIslandArea"), "imageTextInfoRight", "textInfo", "title");
        String smallText = extractText(island.optJSONObject("smallIslandArea"), "combinePicInfo", "picInfo", "title");
        String islandStatus = nonBlank(island.optString("islandProperty", ""));
        if (!bigLeft.isEmpty()) sb.append("L:").append(bigLeft);
        if (!bigRight.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append("R:").append(bigRight);
        }
        if (sb.length() == 0 && !smallText.isEmpty()) {
            sb.append(smallText);
        }
        if (sb.length() == 0 && !islandStatus.isEmpty()) {
            sb.append("prop=").append(islandStatus);
        }
        return sb.toString();
    }

    private static String extractText(JSONObject parent, String childKey, String nestedKey, String field) {
        if (parent == null) {
            return "";
        }
        JSONObject child = parent.optJSONObject(childKey);
        if (child == null) {
            return "";
        }
        JSONObject nested = child.optJSONObject(nestedKey);
        if (nested != null) {
            String t = nonBlank(nested.optString(field, ""));
            if (!t.isEmpty()) {
                return t;
            }
        }
        return nonBlank(child.optString(field, ""));
    }

    private static void collectPicKeysFromObject(JSONObject obj, List<String> out) {
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = obj.opt(k);
            if (v instanceof String) {
                String sv = (String) v;
                if (sv.startsWith(KEY_PIC_PREFIX) && !out.contains(sv)) {
                    out.add(sv);
                }
            }
        }
    }

    private static String findFirstString(List<JSONObject> scopes, String key) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                String val = nonBlank(sc.optString(key, ""));
                if (!val.isEmpty()) {
                    return val;
                }
            }
        }
        return "";
    }

    private static String findFirstScalar(List<JSONObject> scopes, String key) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                Object v = sc.opt(key);
                if (v != null) {
                    String s = String.valueOf(v).trim();
                    if (!s.isEmpty() && !"null".equals(s)) {
                        return s;
                    }
                }
            }
        }
        return "";
    }

    private static boolean findFirstBoolean(List<JSONObject> scopes, String key, boolean fallback) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                Object v = sc.opt(key);
                if (v instanceof Boolean) {
                    return (Boolean) v;
                }
                if (v instanceof String) {
                    String s = ((String) v).trim();
                    if ("true".equalsIgnoreCase(s)) return true;
                    if ("false".equalsIgnoreCase(s)) return false;
                }
            }
        }
        return fallback;
    }

    private static int findFirstInt(List<JSONObject> scopes, String key, int fallback) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                int v = sc.optInt(key, Integer.MIN_VALUE);
                if (v != Integer.MIN_VALUE) {
                    return v;
                }
            }
        }
        return fallback;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String nonBlank(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return "null".equals(t) ? "" : t;
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s == null ? "" : s;
        }
        return s.substring(0, max) + "...";
    }
}
