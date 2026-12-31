package dev.miums.verifier.feed;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java normalizer translating heterogeneous CH2 (IntelligentIntent),
 * CH4 (sharedDataCentre), and CH6 (MiPush / local focus) payloads into
 * modular {@link FeedEnvelope} records conforming to {@link FeedProtocolV1}.
 */
public final class FeedNormalizer {

    public interface AssetRegistrar {
        FeedEnvelope.AssetRef register(byte[] data, String mime, int width, int height, String sanitizedUrl);
    }

    private static final String AMAP_PKG = "com.autonavi.minimap";
    private static final String TMAP_PKG = "com.tencent.map";
    private static final String MIPUSH_HOST_PKG = "com.xiaomi.xmsf";

    private static final Pattern NUMBER_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern PLATE_PATTERN = Pattern.compile(
            "([京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领]"
                    + "[A-Z][·•\\-\\s]?[A-Z0-9*]{5,6})");
    private static final Pattern TRAIN_NO_PATTERN = Pattern.compile("\\b([GDCZTKYLSN]\\d{1,4})\\b");
    private static final Pattern FLIGHT_NO_PATTERN = Pattern.compile(
            "\\b((?:CA|MU|CZ|HU|ZH|MF|3U|SC|9C|HO|GS|FM|KN|EU|TV|GJ|JD|PN|8L|G5|OQ|DR|KY|QW|NS|DZ|RY|BK|GT|UQ|Y8)\\d{3,4})\\b");
    private static final Pattern PICKUP_CODE_PATTERN = Pattern.compile(
            "(?:取[件餐货]码|验证码|提货码)[：:\\s#]*([A-Za-z0-9][A-Za-z0-9\\-]{1,11})");
    private static final Pattern GATE_PATTERN = Pattern.compile(
            "((?:检票口|登机口|候车室|站台)[：:\\s]*[A-Za-z0-9\\u4e00-\\u9fa5\\-]{1,8})");
    private static final Pattern SEAT_PATTERN = Pattern.compile(
            "(\\d{1,2}车\\d{1,3}[A-Fa-f]?号?|\\d+排\\d+座)");

    private FeedNormalizer() {
    }

    public static FeedEnvelope normalizeCh6Focus(String sourceChannel,
                                                 String hostPkg,
                                                 String effectivePkg,
                                                 String focusParamJson,
                                                 String focusParamCustomJson,
                                                 String notifTitle,
                                                 String notifText,
                                                 int notificationId,
                                                 String notifyId,
                                                 String postOwner,
                                                 boolean nativePostedToTarget,
                                                 Map<String, String> picSources,
                                                 Map<String, byte[]> picBinaries,
                                                 long nowMs,
                                                 AssetRegistrar assets) {
        String channel = nonEmpty(sourceChannel, FeedProtocolV1.CH_CH6_MIPUSH);
        String effPkg = nonEmpty(effectivePkg, nonEmpty(hostPkg, "unknown"));
        String safeHost = nonEmpty(hostPkg, FeedProtocolV1.CH_CH6_LOCAL_FOCUS.equals(channel) ? effPkg : MIPUSH_HOST_PKG);
        boolean hasParam = focusParamJson != null && !focusParamJson.trim().isEmpty();
        boolean hasCustom = focusParamCustomJson != null && !focusParamCustomJson.trim().isEmpty();
        if (!hasParam && !hasCustom && nonBlank(notifTitle).isEmpty() && nonBlank(notifText).isEmpty()) {
            return null;
        }

        String scene = "";
        String business = "";
        String orderId = "";
        String resolvedNotifyId = nonBlank(notifyId);
        String sequence = "";
        boolean cancel = false;
        boolean updatable = false;
        int timeoutMin = 0;

        String title = "";
        String subTitle = "";
        String content = "";
        String subContent = "";
        String desc1 = "";
        String highlightTitle = "";
        String highlightContent = "";
        String islandLeft = "";
        String islandRight = "";
        String islandShort = "";
        String brandName = "";
        int baseInfoType = 0;

        int progress = -1;
        int progressPoints = 0;
        String progressColorHex = "";
        int progressColorArgb = 0;
        int islandTimeoutSec = 0;

        String mainPicKey = "";
        String progressPicKey = "";
        String islandPicKey = "";

        if (hasParam) {
            try {
                JSONObject root = new JSONObject(focusParamJson);
                List<JSONObject> scopes = new ArrayList<>();
                JSONObject v2 = root.optJSONObject("param_v2");
                JSONObject v1 = root.optJSONObject("param_v1");
                if (v2 != null) {
                    scopes.add(v2);
                }
                if (v1 != null) {
                    scopes.add(v1);
                }
                scopes.add(root);

                scene = findFirstString(scopes, "scene");
                business = findFirstString(scopes, "business");
                orderId = findFirstString(scopes, "orderId");
                if (resolvedNotifyId.isEmpty()) {
                    resolvedNotifyId = findFirstString(scopes, "notifyId");
                }
                sequence = findFirstScalar(scopes, "sequence");
                cancel = findFirstBoolean(scopes, "cancel", false);
                updatable = findFirstBoolean(scopes, "updatable", false);
                timeoutMin = findFirstInt(scopes, "timeout", 0);

                JSONObject primary = v2 != null ? v2 : (v1 != null ? v1 : root);

                JSONObject baseInfo = firstObj(scopes, "baseInfo");
                if (baseInfo != null) {
                    baseInfoType = baseInfo.optInt("type", 0);
                    title = firstNonEmpty(title, optStr(baseInfo, "title"));
                    subTitle = firstNonEmpty(subTitle, optStr(baseInfo, "subTitle"));
                    content = firstNonEmpty(content, optStr(baseInfo, "content"));
                    subContent = firstNonEmpty(subContent, optStr(baseInfo, "subContent"));
                    brandName = firstNonEmpty(brandName, shopName(baseInfo));
                }
                JSONObject chatInfo = firstObj(scopes, "chatInfo");
                if (chatInfo != null) {
                    title = firstNonEmpty(title, optStr(chatInfo, "title"));
                    content = firstNonEmpty(content, optStr(chatInfo, "content"));
                }
                JSONObject animTextInfo = firstObj(scopes, "animTextInfo");
                if (animTextInfo != null) {
                    title = firstNonEmpty(title, optStr(animTextInfo, "title"));
                    content = firstNonEmpty(content, optStr(animTextInfo, "content"));
                }
                JSONObject coverInfo = firstObj(scopes, "coverInfo");
                if (coverInfo != null) {
                    title = firstNonEmpty(title, optStr(coverInfo, "title"));
                    content = firstNonEmpty(content, optStr(coverInfo, "content"));
                }
                JSONObject hintInfo = firstObj(scopes, "hintInfo");
                if (hintInfo != null) {
                    subContent = firstNonEmpty(subContent,
                            joinNonEmpty(" ", optStr(hintInfo, "title"), optStr(hintInfo, "content")));
                }

                JSONObject hl = firstObj(scopes, "highlightInfo");
                if (hl != null) {
                    highlightTitle = firstNonEmpty(optStr(hl, "title"), optStr(hl, "highLightText"));
                    highlightContent = firstNonEmpty(optStr(hl, "content"), optStr(hl, "subContent"));
                }
                JSONObject hl3 = firstObj(scopes, "highlightInfoV3");
                if (hl3 != null) {
                    highlightTitle = firstNonEmpty(highlightTitle, optStr(hl3, "primaryText"));
                    highlightContent = firstNonEmpty(highlightContent, optStr(hl3, "secondaryText"));
                }

                title = firstNonEmpty(title, optStr(primary, "title"), optStr(root, "title"));
                content = firstNonEmpty(content, optStr(primary, "content"), optStr(root, "content"));
                subContent = firstNonEmpty(subContent, optStr(primary, "subTitle"), optStr(root, "subTitle"));
                desc1 = firstNonEmpty(desc1, optStr(primary, "desc1"), optStr(root, "desc1"));
                brandName = firstNonEmpty(brandName, shopName(primary), shopName(root));

                if (title.isEmpty() && !highlightTitle.isEmpty()) {
                    title = highlightTitle;
                }
                if (content.isEmpty() && !highlightContent.isEmpty()) {
                    content = highlightContent;
                }

                JSONObject multiProg = firstObj(scopes, "multiProgressInfo");
                if (multiProg != null) {
                    if (multiProg.has("progress") && !multiProg.isNull("progress")) {
                        progress = clampPercent(multiProg.optInt("progress", -1));
                    }
                    progressPoints = multiProg.optInt("points", 0);
                    String c = optStr(multiProg, "color");
                    if (!c.isEmpty()) {
                        progressColorHex = c;
                        progressColorArgb = parseColorSafe(c);
                    }
                    progressPicKey = firstNonEmpty(optStr(multiProg, "picForward"), optStr(multiProg, "picMiddle"));
                }
                JSONObject prog = firstObj(scopes, "progressInfo");
                if (prog == null) {
                    prog = firstObj(scopes, "progressBar");
                }
                if (prog != null) {
                    if (progress < 0 && prog.has("progress") && !prog.isNull("progress")) {
                        progress = clampPercent(prog.optInt("progress", -1));
                    }
                    if (progressColorArgb == 0) {
                        String c = firstNonEmpty(optStr(prog, "colorProgress"),
                                optStr(prog, "colorProgressEnd"), optStr(prog, "color"));
                        if (!c.isEmpty()) {
                            progressColorHex = c;
                            progressColorArgb = parseColorSafe(c);
                        }
                    }
                    if (progressPicKey.isEmpty()) {
                        progressPicKey = firstNonEmpty(optStr(prog, "picForward"), optStr(prog, "picEnd"));
                    }
                }
                if (progress < 0 && primary.has("progress") && !primary.isNull("progress")) {
                    progress = clampPercent(primary.optInt("progress", -1));
                }
                if (progress < 0 && root.has("progress") && !root.isNull("progress")) {
                    progress = clampPercent(root.optInt("progress", -1));
                }

                JSONObject island = firstObj(scopes, "param_island");
                if (island != null) {
                    islandTimeoutSec = island.optInt("islandTimeout", 0);
                    if (progressColorArgb == 0) {
                        String c = optStr(island, "highlightColor");
                        if (!c.isEmpty()) {
                            progressColorHex = c;
                            progressColorArgb = parseColorSafe(c);
                        }
                    }
                    JSONObject big = island.optJSONObject("bigIslandArea");
                    if (big != null) {
                        JSONObject right = big.optJSONObject("imageTextInfoRight");
                        JSONObject left = big.optJSONObject("imageTextInfoLeft");
                        JSONObject digit = big.optJSONObject("fixedWidthDigitInfo");
                        JSONObject sameDigit = big.optJSONObject("sameWidthDigitInfo");
                        JSONObject directText = big.optJSONObject("textInfo");
                        if (right != null) {
                            JSONObject ti = right.optJSONObject("textInfo");
                            if (ti != null) {
                                islandRight = firstNonEmpty(islandRight,
                                        joinNonEmpty("", optStr(ti, "title"), optStr(ti, "content")));
                                islandShort = firstNonEmpty(islandShort, optStr(ti, "title"), optStr(ti, "content"));
                            }
                        }
                        if (directText != null) {
                            String dt = joinNonEmpty("", optStr(directText, "title"), optStr(directText, "content"));
                            islandRight = firstNonEmpty(islandRight, dt);
                            if (islandShort.isEmpty()) {
                                islandShort = firstNonEmpty(optStr(directText, "title"), optStr(directText, "content"));
                            }
                        }
                        if (islandShort.isEmpty() && digit != null) {
                            islandShort = firstNonEmpty(optStr(digit, "digit"), optStr(digit, "content"));
                        }
                        if (sameDigit != null) {
                            String sd = joinNonEmpty("", optStr(sameDigit, "digit"), optStr(sameDigit, "content"));
                            islandRight = firstNonEmpty(islandRight, sd);
                            if (islandShort.isEmpty()) {
                                islandShort = firstNonEmpty(sd, optStr(sameDigit, "digit"), optStr(sameDigit, "content"));
                            }
                        }
                        if (left != null) {
                            JSONObject ti = left.optJSONObject("textInfo");
                            if (ti != null) {
                                islandLeft = firstNonEmpty(islandLeft, optStr(ti, "title"), optStr(ti, "content"));
                                if (islandShort.isEmpty()) {
                                    islandShort = firstNonEmpty(optStr(ti, "title"), optStr(ti, "content"));
                                }
                            }
                            JSONObject pi = left.optJSONObject("picInfo");
                            if (pi != null) {
                                islandPicKey = firstNonEmpty(optStr(pi, "pic"), optStr(pi, "picDark"), optStr(pi, "picLight"));
                            }
                        }
                    }
                    if (islandPicKey.isEmpty()) {
                        JSONObject small = island.optJSONObject("smallIslandArea");
                        if (small != null) {
                            JSONObject spi = small.optJSONObject("picInfo");
                            if (spi != null) {
                                islandPicKey = firstNonEmpty(optStr(spi, "pic"), optStr(spi, "picDark"), optStr(spi, "picLight"));
                            }
                            if (islandPicKey.isEmpty()) {
                                JSONObject cpi = small.optJSONObject("combinePicInfo");
                                JSONObject inner = cpi != null ? cpi.optJSONObject("picInfo") : null;
                                if (inner != null) {
                                    islandPicKey = firstNonEmpty(optStr(inner, "pic"), optStr(inner, "picDark"));
                                }
                            }
                        }
                    }
                }
                if (islandRight.isEmpty()) {
                    islandRight = firstNonEmpty(optStr(primary, "aodTitle"), optStr(root, "aodTitle"));
                }
                if (islandShort.isEmpty()) {
                    islandShort = firstNonEmpty(optStr(primary, "aodTitle"), optStr(root, "aodTitle"),
                            optStr(primary, "ticker"), optStr(root, "ticker"));
                }

                boolean isMapPkg = AMAP_PKG.equals(effPkg) || "com.baidu.BaiduMap".equals(effPkg) || TMAP_PKG.equals(effPkg);
                if (isMapPkg && !islandPicKey.isEmpty()) {
                    mainPicKey = islandPicKey;
                }
                if (mainPicKey.isEmpty()) {
                    JSONObject picInfo = firstObj(scopes, "picInfo");
                    if (picInfo != null) {
                        mainPicKey = firstNonEmpty(optStr(picInfo, "pic"), optStr(picInfo, "picDark"), optStr(picInfo, "picLight"));
                    }
                }
                if (mainPicKey.isEmpty() && hl != null) {
                    mainPicKey = optStr(hl, "picFunction");
                }
                if (mainPicKey.isEmpty() && chatInfo != null) {
                    mainPicKey = optStr(chatInfo, "picProfile");
                }
                if (mainPicKey.isEmpty() && coverInfo != null) {
                    mainPicKey = optStr(coverInfo, "picCover");
                }
                if (mainPicKey.isEmpty()) {
                    mainPicKey = firstNonEmpty(islandPicKey, optStr(primary, "tickerPic"),
                            optStr(primary, "pic"), optStr(root, "pic"));
                }
            } catch (Throwable ignored) {
            }
        }

        title = stripHtml(firstNonEmpty(title, notifTitle));
        subTitle = stripHtml(subTitle);
        content = stripHtml(firstNonEmpty(content, notifText));
        subContent = stripHtml(subContent);
        desc1 = stripHtml(desc1);
        highlightTitle = stripHtml(highlightTitle);
        highlightContent = stripHtml(highlightContent);
        islandLeft = stripHtml(islandLeft);
        islandRight = stripHtml(islandRight);
        islandShort = stripHtml(islandShort);
        brandName = stripHtml(brandName);

        if (brandName.isEmpty() && "com.taobao.taobao".equals(effPkg) && baseInfoType == 2
                && isFoodDelivery(scene, business) && !subContent.isEmpty()
                && subContent.length() <= 32 && !subContent.contains("://")) {
            brandName = subContent;
        }

        String scope = nonEmpty(scene, nonEmpty(business, "default"));
        String sessionKey;
        String idStrategy;
        if (!orderId.isEmpty()) {
            sessionKey = "ch6:" + effPkg + ":" + scope + ":order:" + orderId;
            idStrategy = FeedProtocolV1.ID_ORDER;
        } else if (!resolvedNotifyId.isEmpty()) {
            sessionKey = "ch6:" + effPkg + ":" + scope + ":notify:" + resolvedNotifyId;
            idStrategy = FeedProtocolV1.ID_NOTIFY;
        } else {
            sessionKey = "ch6:" + effPkg + ":" + scope + ":nid:" + notificationId;
            idStrategy = FeedProtocolV1.ID_NOTIFICATION;
        }

        String allText = joinAll(title, subTitle, content, subContent, desc1, highlightTitle, highlightContent,
                islandLeft, islandRight, islandShort);
        String templateType = classifyCh6Template(effPkg, scene, business, allText, progress);
        String serviceIdHint = hintServiceId(effPkg, templateType, scene, business);
        String state = cancel ? FeedProtocolV1.STATE_CANCELLED : resolveLifecycleState(allText, templateType);
        long ttlMs = resolveCh6TtlMs(timeoutMin, state, templateType);

        FeedEnvelope.DedupHint dedup = new FeedEnvelope.DedupHint(
                notificationId, orderId, resolvedNotifyId, "", "", safe(postOwner), nativePostedToTarget);
        FeedEnvelope.Lifecycle lifecycle = new FeedEnvelope.Lifecycle(
                state, sequence, nowMs, nowMs, cancel ? 0L : ttlMs);

        if (cancel) {
            return new FeedEnvelope(
                    FeedProtocolV1.PROTOCOL_VERSION,
                    0L,
                    FeedProtocolV1.EVENT_REMOVE,
                    channel,
                    safeHost,
                    effPkg,
                    sessionKey,
                    idStrategy,
                    templateType,
                    serviceIdHint,
                    lifecycle,
                    dedup,
                    makeReasonPayload("cancel_flag"),
                    Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                    "cancel " + effPkg + " (" + idStrategy + ")"
            );
        }

        JSONObject payload = new JSONObject();
        try {
            // Common FocusData superset fields for zero-loss conversion in OHealthBridge.
            putIfNotEmpty(payload, "scene", scene);
            putIfNotEmpty(payload, "business", business);
            putIfNotEmpty(payload, "brandName", brandName);
            putIfNotEmpty(payload, "title", title);
            putIfNotEmpty(payload, "subTitle", subTitle);
            putIfNotEmpty(payload, "content", content);
            putIfNotEmpty(payload, "subContent", subContent);
            putIfNotEmpty(payload, "desc1", desc1);
            putIfNotEmpty(payload, "highlightTitle", highlightTitle);
            putIfNotEmpty(payload, "highlightContent", highlightContent);
            putIfNotEmpty(payload, "islandLeft", islandLeft);
            putIfNotEmpty(payload, "islandRight", islandRight);
            putIfNotEmpty(payload, "islandShort", islandShort);
            putIfNotEmpty(payload, "islandPicKey", islandPicKey);
            payload.put("progress", progress);
            if (progressPoints > 0) {
                payload.put("progressPoints", progressPoints);
            }
            if (!progressColorHex.isEmpty()) {
                payload.put("progressColorHex", progressColorHex);
            }
            if (progressColorArgb != 0) {
                payload.put("progressColorArgb", progressColorArgb);
            }
            if (timeoutMin > 0) {
                payload.put("timeoutMin", timeoutMin);
            }
            if (islandTimeoutSec > 0) {
                payload.put("islandTimeoutSec", islandTimeoutSec);
            }
            payload.put("updatable", updatable);

            // Module-specific normalized fields.
            if (FeedProtocolV1.TPL_FOCUS_TRAVEL.equals(templateType)) {
                Matcher fm = FLIGHT_NO_PATTERN.matcher(allText);
                Matcher tm = TRAIN_NO_PATTERN.matcher(allText);
                if (fm.find()) {
                    payload.put("travelMode", "flight");
                    payload.put("tripNo", fm.group(1));
                } else if (tm.find()) {
                    payload.put("travelMode", "train");
                    payload.put("tripNo", tm.group(1));
                }
                Matcher gm = GATE_PATTERN.matcher(allText);
                if (gm.find()) {
                    payload.put("gate", gm.group(1).trim());
                }
                Matcher sm = SEAT_PATTERN.matcher(allText);
                if (sm.find()) {
                    payload.put("seat", sm.group(1).trim());
                }
                putIfNotEmpty(payload, "status", firstNonEmpty(islandLeft, title));
            } else if (FeedProtocolV1.TPL_FOCUS_ACCESS_CODE.equals(templateType)) {
                String codeCategory = inferCodeCategory(effPkg, allText);
                payload.put("codeCategory", codeCategory);
                String code = extractPickupCode(allText, highlightTitle, islandRight);
                putIfNotEmpty(payload, "code", code);
                putIfNotEmpty(payload, "storeOrStation", firstNonEmpty(brandName, subContent));
            } else if (FeedProtocolV1.TPL_FOCUS_PROGRESS.equals(templateType)) {
                Matcher pm = PLATE_PATTERN.matcher(allText);
                if (pm.find()) {
                    payload.put("plateNumber", pm.group(1).trim());
                }
                putIfNotEmpty(payload, "stage", firstNonEmpty(islandLeft, state));
            }

            if (picSources != null && !picSources.isEmpty()) {
                JSONObject ps = new JSONObject();
                for (Map.Entry<String, String> e : picSources.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        ps.put(e.getKey(), e.getValue());
                    }
                }
                if (ps.length() > 0) {
                    payload.put("picSources", ps);
                }
            }
            if (hasParam && focusParamJson.length() <= FeedProtocolV1.MAX_RAW_FOCUS_PARAM_CHARS) {
                payload.put("rawFocusParam", focusParamJson);
            }
            if (hasCustom && focusParamCustomJson.length() <= FeedProtocolV1.MAX_RAW_FOCUS_PARAM_CHARS) {
                payload.put("rawFocusCustom", focusParamCustomJson);
            }
        } catch (JSONException ignored) {
        }

        Map<String, FeedEnvelope.AssetRef> assetRefs = new LinkedHashMap<>();
        registerFocusAssets(assetRefs, mainPicKey, progressPicKey, picSources, picBinaries, assets);

        String sum = templateType + " " + effPkg
                + (title.isEmpty() ? "" : (" | " + truncate(title, 32)))
                + (islandLeft.isEmpty() ? "" : (" [" + truncate(islandLeft, 16) + "]"))
                + (progress >= 0 ? (" " + progress + "%") : "");

        return new FeedEnvelope(
                FeedProtocolV1.PROTOCOL_VERSION,
                0L,
                FeedProtocolV1.EVENT_UPSERT,
                channel,
                safeHost,
                effPkg,
                sessionKey,
                idStrategy,
                templateType,
                serviceIdHint,
                lifecycle,
                dedup,
                payload,
                assetRefs,
                sum
        );
    }

    public static FeedEnvelope normalizeCh2Share(String callerPkg,
                                                 String intentDataJson,
                                                 long nowMs,
                                                 AssetRegistrar assets) {
        if (intentDataJson == null || intentDataJson.trim().isEmpty()) {
            return null;
        }
        String effPkg = nonEmpty(callerPkg, "unknown");
        JSONObject root;
        try {
            root = new JSONObject(intentDataJson);
        } catch (Throwable ignored) {
            return null;
        }

        String intentName = optStr(root, "intentName");
        String entityId = firstNonEmpty(optStr(root, "identifier"), optStr(root, "entityId"));
        String serviceId = extractNestedServiceId(root.opt("serviceId"), 0);
        JSONObject entity = root.optJSONObject("intentEntity");
        if (entity != null) {
            if (entityId.isEmpty()) {
                entityId = optStr(entity, "entityId");
            }
            if (serviceId.isEmpty()) {
                serviceId = extractNestedServiceId(entity.opt("serviceId"), 0);
            }
        }
        String lowerIntent = intentName.toLowerCase(Locale.US);
        boolean isTransit = lowerIntent.contains("transit") || lowerIntent.contains("bus")
                || lowerIntent.contains("subway") || "10200".equals(serviceId);
        boolean isCruiseTraffic = lowerIntent.contains("trafficlight") || lowerIntent.contains("cruise")
                || "536878516".equals(serviceId);
        boolean isDriveOrNav = isCruiseTraffic || lowerIntent.contains("navigation")
                || lowerIntent.contains("driving") || "536879303".equals(serviceId) || "111".equals(serviceId);

        String templateType = isTransit
                ? FeedProtocolV1.TPL_NAVI_TRANSIT
                : (isDriveOrNav ? FeedProtocolV1.TPL_NAVI_TURN : FeedProtocolV1.TPL_FOCUS_GENERIC);

        String sessionKey;
        String idStrategy;
        if (AMAP_PKG.equals(effPkg) && (isDriveOrNav || isTransit)) {
            String mode = isTransit ? "transit" : (isCruiseTraffic ? "cruise_traffic" : "driving");
            sessionKey = "ch2:" + effPkg + ":" + mode + ":default";
            idStrategy = FeedProtocolV1.ID_SINGLETON;
        } else if (!entityId.isEmpty()) {
            String mode = isTransit ? "transit"
                    : (isCruiseTraffic ? "cruise_traffic" : (isDriveOrNav ? "driving" : nonEmpty(intentName, "intent")));
            sessionKey = "ch2:" + effPkg + ":" + mode + ":" + entityId;
            idStrategy = FeedProtocolV1.ID_ENTITY;
        } else {
            sessionKey = "ch2:" + effPkg + ":" + nonEmpty(intentName, "default") + ":default";
            idStrategy = FeedProtocolV1.ID_SINGLETON;
        }

        JSONObject src = entity != null ? entity : root;
        String brandName = optStr(src, "brandName");
        String mainTitle = firstNonEmpty(optStr(src, "mainTitle"), optStr(src, "title"));
        String subTitle = firstNonEmpty(optStr(src, "subTitle"), optStr(src, "roadName"));
        String operation = optStr(src, "operation");
        String distanceText = optStr(src, "distance");
        String distanceUnit = optStr(src, "distanceUnit");
        int distanceMeters = parseDistanceMeters(distanceText, distanceUnit);
        int remainMeters = src.optInt("remainDistance", src.optInt("route_remain_dist", -1));
        int remainSeconds = src.optInt("remainTime", src.optInt("route_remain_time", -1));
        int progress = src.has("progress") && !src.isNull("progress") ? clampPercent(src.optInt("progress", -1)) : -1;
        String iconB64 = optStr(src, "navigationIcon");
        boolean iconChanged = src.optBoolean("isNavigationIconChanged", !iconB64.isEmpty());
        String distCombined = distanceText.isEmpty() ? "" : (distanceText + distanceUnit);
        String combinedNavTitle;
        if (!distCombined.isEmpty() && !operation.isEmpty()) {
            combinedNavTitle = operation.contains(distCombined)
                    ? operation
                    : (distCombined + (operation.startsWith("后") ? "" : "后") + operation);
        } else {
            combinedNavTitle = !distCombined.isEmpty() ? distCombined : operation;
        }
        String effectiveTitle = !mainTitle.isEmpty()
                ? mainTitle
                : firstNonEmpty(combinedNavTitle, subTitle);

        JSONObject payload = new JSONObject();
        try {
            putIfNotEmpty(payload, "intentName", intentName);
            putIfNotEmpty(payload, "intentVersion", optStr(root, "intentVersion"));
            putIfNotEmpty(payload, "serviceId", serviceId);
            putIfNotEmpty(payload, "brandName", brandName);
            putIfNotEmpty(payload, "title", effectiveTitle);
            putIfNotEmpty(payload, "mainTitle", mainTitle);
            putIfNotEmpty(payload, "subTitle", subTitle);
            putIfNotEmpty(payload, "roadName", subTitle);
            putIfNotEmpty(payload, "operation", operation);
            putIfNotEmpty(payload, "distanceText", distanceText);
            putIfNotEmpty(payload, "distanceUnit", distanceUnit);
            payload.put("distanceMeters", distanceMeters);
            payload.put("remainMeters", remainMeters);
            payload.put("remainSeconds", remainSeconds);
            payload.put("progress", progress);
            payload.put("isNavigationIconChanged", iconChanged);
            JSONArray dirIcons = src.optJSONArray("directionIcons");
            if (dirIcons != null && dirIcons.length() > 0) {
                payload.put("directionCount", Math.min(dirIcons.length(), 32));
            }
            putRawIfPresent(payload, src, "trafficLightStatus");
            putRawIfPresent(payload, src, "trafficLightDirection");
            putRawIfPresent(payload, src, "trafficLightRemainSeconds");
            putRawIfPresent(payload, src, "countDownTimestamp");
            putIfNotEmpty(payload, "navMode", isTransit ? "transit" : (isCruiseTraffic ? "cruise_traffic" : "drive"));
            putIfNotEmpty(payload, "deeplink", optStr(src, "deeplink"));
            JSONObject action = root.optJSONObject("intentAction");
            if (action != null && action.has("actionStatus") && !action.isNull("actionStatus")) {
                payload.put("actionStatus", action.optInt("actionStatus", 0));
            }
        } catch (JSONException ignored) {
        }

        Map<String, FeedEnvelope.AssetRef> assetRefs = new LinkedHashMap<>();
        if (!iconB64.isEmpty() && assets != null) {
            byte[] decoded = decodeBase64Image(iconB64);
            if (decoded != null && decoded.length > 0) {
                String mime = sniffImageMime(decoded);
                FeedEnvelope.AssetRef ref = assets.register(decoded, mime, 0, 0, "");
                if (ref != null) {
                    assetRefs.put(FeedProtocolV1.ASSET_TURN_ICON, ref);
                }
            }
        }

        String serviceIdHint = !serviceId.isEmpty() ? serviceId
                : (AMAP_PKG.equals(effPkg) ? "536879184" : "");
        String sum = templateType + " " + effPkg
                + (serviceId.isEmpty() ? "" : (" sid=" + serviceId))
                + (distanceText.isEmpty() ? "" : (" " + truncate(distanceText, 20)))
                + (subTitle.isEmpty() ? "" : (" · " + truncate(subTitle, 20)));

        long ch2TtlMs = isTransit ? FeedProtocolV1.DEFAULT_TTL_TRANSIT_MS : FeedProtocolV1.DEFAULT_TTL_NAVI_MS;
        return new FeedEnvelope(
                FeedProtocolV1.PROTOCOL_VERSION,
                0L,
                FeedProtocolV1.EVENT_UPSERT,
                FeedProtocolV1.CH_CH2_INTENT,
                effPkg,
                effPkg,
                sessionKey,
                idStrategy,
                templateType,
                serviceIdHint,
                new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_ACTIVE,
                        String.valueOf(root.optLong("timestamp", nowMs)),
                        nowMs, nowMs, ch2TtlMs),
                new FeedEnvelope.DedupHint(0, "", "", entityId, intentName, effPkg, false),
                payload,
                assetRefs,
                sum
        );
    }

    public static FeedEnvelope normalizeCh4Shared(String callerPkg,
                                                  String target,
                                                  String key,
                                                  String dataJson,
                                                  long expired,
                                                  long nowMs,
                                                  AssetRegistrar assets) {
        String effPkg = nonEmpty(callerPkg, "unknown");
        JSONObject dataObj;
        try {
            dataObj = (dataJson == null || dataJson.trim().isEmpty())
                    ? new JSONObject() : new JSONObject(dataJson);
        } catch (Throwable ignored) {
            return null;
        }
        String safeTarget = safe(target);
        String safeKey = safe(key);
        String serviceId = optStr(dataObj, "serviceId");
        String serviceType = optStr(dataObj, "serviceType");
        String instanceId = optStr(dataObj, "serviceInstanceId");
        int eventType = dataObj.optInt("eventType", 1);
        JSONObject body = dataObj.optJSONObject("eventBody");

        boolean isTaxi = safeTarget.toLowerCase(Locale.US).contains("taxi")
                || safeKey.toLowerCase(Locale.US).contains("taxi")
                || "rideHailingData".equalsIgnoreCase(safeKey)
                || "ridehailing".equalsIgnoreCase(serviceType)
                || "202".equals(serviceId)
                || "536877203".equals(serviceId)
                || (body != null && (body.has("plateNo") || body.has("orderStatus") || body.has("driverName")));
        String navMode = "drive";
        boolean unknownFootMode = false;
        String combinedHint = (safeTarget + " " + safeKey).toLowerCase(Locale.US);
        int routeType = (body != null && body.has("route_type") && !body.isNull("route_type"))
                ? body.optInt("route_type", -1) : -1;
        if (!isTaxi) {
            if (routeType == 0) {
                navMode = "walk";
            } else if (routeType == 1) {
                navMode = "ride";
            } else if (combinedHint.contains("walk") || "101".equals(serviceId)) {
                navMode = "walk";
            } else if (combinedHint.contains("ride") || combinedHint.contains("bike") || combinedHint.contains("cycle")
                    || "102".equals(serviceId)) {
                navMode = "ride";
            } else if ("navigation".equalsIgnoreCase(serviceType)
                    && body != null && (body.has("first_desc") || body.has("second_desc"))) {
                navMode = "walk";
                unknownFootMode = true;
            }
        }

        String scope = isTaxi ? "taxi" : navMode;
        String idPart = !instanceId.isEmpty() ? instanceId : "default";
        String idStrategy = !instanceId.isEmpty() ? FeedProtocolV1.ID_ENTITY : FeedProtocolV1.ID_SINGLETON;
        String sessionKey = "ch4:" + effPkg + ":" + scope + ":" + idPart;
        String templateType = isTaxi ? FeedProtocolV1.TPL_FOCUS_PROGRESS : FeedProtocolV1.TPL_NAVI_TURN;
        String serviceIdHint = isTaxi
                ? (AMAP_PKG.equals(effPkg) ? "536879321" : serviceId)
                : (!serviceId.isEmpty() ? serviceId : (AMAP_PKG.equals(effPkg) ? "536879184" : ""));

        boolean arrived = body != null && (body.optBoolean("isArrived", false) || body.optInt("isArrived", 0) == 1);
        boolean statusEnded = !isTaxi && body != null && body.optInt("status", -1) == 3;
        boolean isEnd = (eventType == 2) || arrived || statusEnded;
        long ttlMs = FeedProtocolV1.DEFAULT_TTL_NAVI_MS;
        if (expired > nowMs && expired < Long.MAX_VALUE / 2) {
            ttlMs = clampTtl(expired - nowMs);
        } else if (isTaxi) {
            ttlMs = FeedProtocolV1.DEFAULT_TTL_FOCUS_MS;
        }

        FeedEnvelope.DedupHint dedup = new FeedEnvelope.DedupHint(0, "", "", instanceId, safeKey, effPkg, false);
        FeedEnvelope.Lifecycle lifecycle = new FeedEnvelope.Lifecycle(
                isEnd ? FeedProtocolV1.STATE_CANCELLED : FeedProtocolV1.STATE_ACTIVE,
                String.valueOf(eventType),
                nowMs, nowMs, isEnd ? 0L : ttlMs);

        if (isEnd) {
            String endReason = eventType == 2 ? "eventType_2" : (arrived ? "arrived" : "status_3");
            JSONObject endPayload = makeReasonPayload(endReason);
            try {
                endPayload.put("navMode", scope);
                if (arrived) {
                    endPayload.put("arrived", true);
                }
            } catch (JSONException ignored) {
            }
            return new FeedEnvelope(
                    FeedProtocolV1.PROTOCOL_VERSION,
                    0L,
                    FeedProtocolV1.EVENT_REMOVE,
                    FeedProtocolV1.CH_CH4_SHARED,
                    effPkg,
                    effPkg,
                    sessionKey,
                    idStrategy,
                    templateType,
                    serviceIdHint,
                    lifecycle,
                    dedup,
                    endPayload,
                    Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                    "end " + scope + " " + effPkg
            );
        }

        JSONObject payload = new JSONObject();
        String summaryTitle = "";
        try {
            putIfNotEmpty(payload, "target", safeTarget);
            putIfNotEmpty(payload, "key", safeKey);
            putIfNotEmpty(payload, "serviceId", serviceId);
            payload.put("eventType", eventType);
            if (isTaxi) {
                JSONObject params = (body != null && body.optJSONObject("param") != null)
                        ? body.optJSONObject("param") : body;
                putIfNotEmpty(payload, "navMode", "taxi");
                putIfNotEmpty(payload, "scene", "carHailing");
                putIfNotEmpty(payload, "business", "taxi");
                if (params != null) {
                    String taxiTitle = firstNonEmpty(
                            optStr(params, "title"),
                            optStr(params, "shortTitle"),
                            optStr(params, "ticker"),
                            optStr(params, "first_desc"),
                            optStr(params, "plateNo"));
                    String taxiContent = firstNonEmpty(optStr(params, "content"), optStr(params, "second_desc"));
                    String taxiDes = firstNonEmpty(optStr(params, "des"), optStr(params, "desc1"));
                    String taxiSub = taxiContent;
                    if (!taxiDes.isEmpty() && !taxiSub.contains(taxiDes)) {
                        taxiSub = taxiSub.isEmpty() ? taxiDes : (taxiSub + " · " + taxiDes);
                    }
                    summaryTitle = taxiTitle;
                    putIfNotEmpty(payload, "title", taxiTitle);
                    putIfNotEmpty(payload, "content", taxiContent);
                    putIfNotEmpty(payload, "desc1", taxiDes);
                    putIfNotEmpty(payload, "subTitle", taxiSub);
                    putIfNotEmpty(payload, "plateNumber", optStr(params, "plateNo"));
                    putIfNotEmpty(payload, "driverName", optStr(params, "driverName"));
                    putIfNotEmpty(payload, "stage", optStr(params, "orderStatus"));
                    payload.put("progress", params.has("progress") && !params.isNull("progress")
                            ? clampPercent(params.optInt("progress", -1)) : -1);
                }
            } else {
                putIfNotEmpty(payload, "navMode", navMode);
                if (unknownFootMode) {
                    payload.put("unknownFootMode", true);
                }
                if (body != null) {
                    String firstDesc = optStr(body, "first_desc");
                    String secondDesc = optStr(body, "second_desc");
                    if (firstDesc.isEmpty() && !secondDesc.isEmpty()) {
                        firstDesc = secondDesc;
                        secondDesc = "";
                    }
                    summaryTitle = firstDesc;
                    int remainMeters = body.optInt("route_remain_dist", body.optInt("route_remain_length", -1));
                    int totalMeters = body.optInt("route_total_dist", body.optInt("route_total_length", -1));
                    int remainSeconds = body.optInt("route_remain_time", -1);
                    int progress = (body.has("progress") && !body.isNull("progress"))
                            ? clampPercent(body.optInt("progress", -1)) : -1;
                    if (progress < 0) {
                        progress = computeRouteProgress(totalMeters, remainMeters);
                    }
                    putIfNotEmpty(payload, "title", firstDesc);
                    putIfNotEmpty(payload, "mainTitle", firstDesc);
                    putIfNotEmpty(payload, "subTitle", secondDesc);
                    putIfNotEmpty(payload, "roadName", secondDesc);
                    putIfNotEmpty(payload, "icon", optStr(body, "icon"));
                    int stepMeters = body.optInt("remain_length", -1);
                    if (stepMeters >= 0) {
                        payload.put("stepMeters", stepMeters);
                    }
                    if (body.has("gpsSignalStatus") && !body.isNull("gpsSignalStatus")) {
                        payload.put("gpsSignalStatus", body.optInt("gpsSignalStatus", -1));
                    }
                    if (body.has("isOverview") && !body.isNull("isOverview")) {
                        payload.put("isOverview", body.optBoolean("isOverview", false)
                                || body.optInt("isOverview", 0) == 1);
                    }
                    payload.put("remainMeters", remainMeters);
                    payload.put("remainSeconds", remainSeconds);
                    payload.put("progress", progress);
                }
            }
        } catch (JSONException ignored) {
        }

        String sum = templateType + " " + effPkg + " scope=" + scope
                + (!summaryTitle.isEmpty() ? (" | " + truncate(summaryTitle, 30)) : "");

        return new FeedEnvelope(
                FeedProtocolV1.PROTOCOL_VERSION,
                0L,
                FeedProtocolV1.EVENT_UPSERT,
                FeedProtocolV1.CH_CH4_SHARED,
                effPkg,
                effPkg,
                sessionKey,
                idStrategy,
                templateType,
                serviceIdHint,
                lifecycle,
                dedup,
                payload,
                Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                sum
        );
    }

    private static final Pattern TRANSIT_STOP_COUNT = Pattern.compile(
            "(?:(?:距离|距|目的地|终点|剩余|还剩|还有|还需|需要|剩|还差|再坐|再乘|约|大约)"
                    + "\\s*(?:目的地|终点|下车|到站)?\\s*(?:还有|还剩|剩余|剩|余)?\\s*"
                    + "(?:[0-9]{1,2}|[一二两三四五六七八九十])|[0-9]{1,2})"
                    + "\\s*站(?:左右|路程)?(?:后)?(?:下车|到达)?");
    private static final Pattern TRANSIT_TIME_TEXT_PATTERN = Pattern.compile(
            "(?:分钟|小时|到达|[0-9]+\\s*分(?![钟]))");
    private static final Pattern TRANSIT_STOP_ONLY_PATTERN = Pattern.compile(
            "^(?:剩|剩余|共|约|还有|还剩|大约)?\\s*(?:[0-9]{1,2}|[一二两三四五六七八九十])"
                    + "\\s*站(?:左右|路程)?(?:后)?(?:下车|换乘|到达)?$");
    private static final Pattern TRANSIT_NEXT_STATION_PATTERN = Pattern.compile(
            "(?:下一站|即将到达|即将到站)[：:\\s·\\-]*([\\u4e00-\\u9fa5A-Za-z0-9()（）]{2,18})");
    private static final Pattern TRANSIT_DURATION_HM_PATTERN = Pattern.compile(
            "([0-9]{1,2})\\s*小时(?:\\s*([0-9]{1,2})\\s*分)?");
    private static final Pattern TRANSIT_DURATION_MIN_PATTERN = Pattern.compile(
            "([0-9]{1,3})\\s*分钟");
    private static final Pattern TRANSIT_LINE_TEXT_PATTERN = Pattern.compile(
            "(地铁[0-9A-Za-z一二三四五六七八九十]+号线|[0-9A-Za-z一二三四五六七八九十]+号线|[0-9]{1,4}路)");
    private static final Pattern TRANSIT_DIGIT_UNIT_PATTERN = Pattern.compile(
            ".*[0-9]+(?:\\.[0-9]+)?\\s*(?:站|分|分钟|小时|秒|米|公里|千米|km|m).*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRANSIT_CLOCK_PATTERN = Pattern.compile(".*\\d{1,2}:\\d{2}.*");
    private static final String[] TRANSIT_NON_STATION_KEYWORDS = {
            "方向", "开往", "步行", "换乘", "进站", "出站", "候车", "等待",
            "偏航", "导航", "乘坐", "预计", "约", "剩", "共", "还有", "还剩",
            "到达", "下车", "上车", "出发", "目的地", "起点", "出口", "入口",
            "号线", "公交", "地铁"
    };
    private static final String[] TRANSIT_REMAIN_TIME_KEYS = {
            "pathRemainTime", "route_remain_time", "routeRemainTime", "totalRemainTime", "remainTime"
    };
    private static final String[] TRANSIT_NEXT_STATION_KEYS = {
            "nextStation", "nextStationName", "nextStopName", "nextStop", "next_station", "next_stop_name"
    };

    public static boolean hasTransitTimeText(String text) {
        return text != null && !text.isEmpty() && TRANSIT_TIME_TEXT_PATTERN.matcher(text).find();
    }

    public static String formatTransitRemainMinutes(int remainSeconds) {
        if (remainSeconds <= 0) {
            return "";
        }
        long min = (remainSeconds + 59L) / 60L;
        if (min >= 60L) {
            long hours = min / 60L;
            long remMin = min % 60L;
            return remMin == 0L ? ("剩余" + hours + "小时") : ("剩余" + hours + "小时" + remMin + "分钟");
        }
        return "剩余" + min + "分钟";
    }

    static int parsePositiveSeconds(Object raw) {
        if (raw == null || raw == JSONObject.NULL) {
            return -1;
        }
        double v;
        if (raw instanceof Number) {
            v = ((Number) raw).doubleValue();
        } else if (raw instanceof String) {
            String s = ((String) raw).trim();
            if (s.isEmpty()) {
                return -1;
            }
            try {
                v = Double.parseDouble(s);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        } else {
            return -1;
        }
        if (Double.isNaN(v) || Double.isInfinite(v) || v <= 0.0 || v > 2_592_000.0) {
            return -1;
        }
        return (int) Math.round(v);
    }

    static int parseDurationSecondsFromText(String text) {
        if (text == null || text.isEmpty()) {
            return -1;
        }
        Matcher hm = TRANSIT_DURATION_HM_PATTERN.matcher(text);
        if (hm.find()) {
            try {
                int h = Integer.parseInt(hm.group(1));
                int m = hm.group(2) != null ? Integer.parseInt(hm.group(2)) : 0;
                int total = h * 3600 + m * 60;
                if (total > 0 && total <= 2_592_000) {
                    return total;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher mm = TRANSIT_DURATION_MIN_PATTERN.matcher(text);
        if (mm.find()) {
            try {
                int m = Integer.parseInt(mm.group(1));
                int total = m * 60;
                if (total > 0 && total <= 2_592_000) {
                    return total;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    static int extractTransitRemainSeconds(JSONObject card, JSONObject location,
                                           JSONObject root, String... texts) {
        JSONObject[] sources = {card, location, root};
        for (JSONObject src : sources) {
            if (src == null) {
                continue;
            }
            for (String key : TRANSIT_REMAIN_TIME_KEYS) {
                if (src.has(key) && !src.isNull(key)) {
                    int sec = parsePositiveSeconds(src.opt(key));
                    if (sec > 0) {
                        return sec;
                    }
                }
            }
        }
        if (texts != null) {
            for (String t : texts) {
                int sec = parseDurationSecondsFromText(t);
                if (sec > 0) {
                    return sec;
                }
            }
        }
        return -1;
    }

    static String extractNextStationFromText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher m = TRANSIT_NEXT_STATION_PATTERN.matcher(text);
        if (!m.find()) {
            return "";
        }
        String raw = m.group(1);
        if (raw == null) {
            return "";
        }
        String cleaned = raw.trim()
                .replaceFirst("(?:剩余|还剩|还有|剩|约).*$", "")
                .replaceFirst("(?:下车|换乘|方向)$", "")
                .trim();
        return cleaned.length() >= 2 ? cleaned : "";
    }

    static String extractStationFromSubText(String subText) {
        if (subText == null) {
            return "";
        }
        String s = subText.trim();
        if (s.isEmpty()) {
            return "";
        }
        String fromPrefix = extractNextStationFromText(s);
        if (!fromPrefix.isEmpty()) {
            return fromPrefix;
        }
        if (s.length() < 2 || s.length() > 20) {
            return "";
        }
        if (TRANSIT_STOP_ONLY_PATTERN.matcher(s).matches()) {
            return "";
        }
        if (s.indexOf('·') >= 0 || s.indexOf('|') >= 0 || s.indexOf('，') >= 0
                || s.indexOf(',') >= 0 || s.indexOf('；') >= 0 || s.indexOf(';') >= 0) {
            return "";
        }
        if (TRANSIT_DIGIT_UNIT_PATTERN.matcher(s).matches()
                || TRANSIT_CLOCK_PATTERN.matcher(s).matches()) {
            return "";
        }
        for (String kw : TRANSIT_NON_STATION_KEYWORDS) {
            if (s.contains(kw)) {
                return "";
            }
        }
        return s;
    }

    static String stripRedundantNextStation(String text, String nextStation) {
        if (text == null || text.isEmpty() || nextStation == null || nextStation.trim().isEmpty()) {
            return text == null ? "" : text.trim();
        }
        String st = Pattern.quote(nextStation.trim());
        String cleaned = text.replaceAll("(?:下一站|即将到达|即将到站)[：:\\s·\\-]*" + st, "");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        cleaned = cleaned.replaceAll("^[·,，、;；/|\\-]+\\s*|\\s*[·,，、;；/|\\-]+$", "").trim();
        return cleaned;
    }

    public static String currentTransitStage(String plan, int index) {
        if (plan == null || plan.isEmpty() || index < 0) {
            return "";
        }
        String[] stages = plan.split("\\|", -1);
        if (index >= stages.length) {
            return "";
        }
        return stages[index].trim();
    }

    public static String applyTransitNextStationTitle(String currentTitle, String line,
                                                      String instruction, String nextStation,
                                                      boolean riding, boolean offRoute) {
        String safeTitle = currentTitle == null ? "" : currentTitle.trim();
        if (!riding || offRoute || nextStation == null || nextStation.trim().isEmpty()) {
            return safeTitle;
        }
        String station = nextStation.trim()
                .replaceFirst("^(?:下一站|即将到达|即将到站)[：:\\s·\\-]*", "").trim();
        if (station.isEmpty() || safeTitle.contains(station)) {
            return safeTitle;
        }
        String safeInstr = instruction == null ? "" : instruction;
        String action = (safeInstr.contains("即将到") || safeInstr.contains("准备下车"))
                ? ("即将到达 " + station)
                : ("下一站 " + station);
        String linePart = line == null ? "" : line.trim();
        if (linePart.isEmpty()) {
            int sep = safeTitle.indexOf(" · ");
            if (sep > 0) {
                String prefix = safeTitle.substring(0, sep).trim();
                if (prefix.contains("号线") || prefix.contains("路") || prefix.contains("地铁")
                        || prefix.contains("公交") || prefix.contains("快线") || prefix.contains("线")) {
                    linePart = prefix;
                }
            }
        }
        return linePart.isEmpty() ? action : (linePart + " · " + action);
    }

    private static JSONObject optJsonObj(JSONObject parent, String key) {
        if (parent == null || key == null) {
            return null;
        }
        Object val = parent.opt(key);
        if (val instanceof JSONObject) {
            return (JSONObject) val;
        }
        if (val instanceof String) {
            String s = ((String) val).trim();
            if (s.startsWith("{")) {
                try {
                    return new JSONObject(s);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    public static int computeRouteProgress(int totalMeters, int remainMeters) {
        if (totalMeters <= 0 || remainMeters < 0 || remainMeters > totalMeters) {
            return -1;
        }
        return (int) ((totalMeters - remainMeters) * 100L / totalMeters);
    }

    public static JSONObject parseAmapDriveLockDelta(int dataType, String dataJson) {
        if (dataJson == null || dataJson.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject out = new JSONObject();
            if (dataType == 2) {
                out.put("isLaneInfo", true);
                return out;
            }
            if (dataType == 6) {
                out.put("resetDrive", true);
                return out;
            }
            if (dataType == 4) {
                JSONArray arr = new JSONArray(dataJson.trim());
                out.put("directionCount", Math.min(arr.length(), 32));
                return out;
            }
            if (dataType == 5) {
                JSONObject obj = new JSONObject(dataJson.trim());
                int icon = obj.optInt("iconType", -1);
                if (icon >= 0 && icon < 1000) {
                    out.put("iconType", icon);
                    return out;
                }
                return null;
            }
            if (dataType == 1) {
                JSONObject obj = new JSONObject(dataJson.trim());
                JSONArray statuses = obj.optJSONArray("statusInfos");
                JSONObject item = (statuses != null && statuses.length() > 0) ? statuses.optJSONObject(0) : null;
                if (item == null || item.optInt("showType", -1) != 2) {
                    return null;
                }
                int status = item.optInt("status", -1);
                int action = item.optInt("mainAction", -1);
                out.put("trafficLightStatus", status == 2 || status == 3 ? 1
                        : status == 4 || status == 5 ? 2 : status == 8 ? 3 : 0);
                out.put("trafficLightDirection", action == 1 ? 2 : action == 2 ? 1 : action == 8 ? 3 : 0);
                out.put("trafficLightRemainSeconds", item.optInt("remainTime", -1));
                return out;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static FeedEnvelope normalizeAmapTransit103(String dataJson, long nowMs) {
        if (dataJson == null || dataJson.trim().isEmpty()) {
            return null;
        }
        JSONObject root;
        try {
            root = new JSONObject(dataJson);
        } catch (Throwable ignored) {
            return null;
        }
        JSONObject message = optJsonObj(root, "message");
        JSONObject searchRoot = message != null ? message : root;
        JSONObject dataObj = optJsonObj(searchRoot, "data");
        String sessionKey = "hook:" + AMAP_PKG + ":transit:default";
        JSONObject card = optJsonObj(searchRoot, "cardData");
        if (card == null && dataObj != null) {
            card = optJsonObj(dataObj, "cardData");
        }
        if (card == null && searchRoot != root) {
            card = optJsonObj(root, "cardData");
        }
        FeedEnvelope.DedupHint dedup = new FeedEnvelope.DedupHint(0, "", "", "", "transit_103", AMAP_PKG, false);

        if (card != null) {
            boolean userStop = optFlag(card, "userStop");
            boolean arrived = optFlag(card, "arrived");
            if (userStop || arrived) {
                JSONObject endPayload = makeReasonPayload(arrived ? "arrived" : "userStop");
                try {
                    endPayload.put("navMode", "transit");
                    if (arrived) {
                        endPayload.put("arrived", true);
                    }
                } catch (JSONException ignored) {
                }
                return new FeedEnvelope(
                        FeedProtocolV1.PROTOCOL_VERSION, 0L, FeedProtocolV1.EVENT_REMOVE,
                        FeedProtocolV1.CH_AMAP_HOOK, AMAP_PKG, AMAP_PKG, sessionKey,
                        FeedProtocolV1.ID_SINGLETON, FeedProtocolV1.TPL_NAVI_TRANSIT, "536879184",
                        new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_CANCELLED, "", nowMs, nowMs, 0L),
                        dedup, endPayload, Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                        "end transit " + AMAP_PKG
                );
            }
            String line = optStr(card, "mainText");
            String instruction = optStr(card, "title");
            String station = optStr(card, "subText");
            String remaining = optStr(card, "remainMessage");
            String tip = optStr(card, "tip");
            if (line.isEmpty() && instruction.isEmpty() && station.isEmpty()) {
                return null; // Skip planData-only frames.
            }
            String direction = "";
            String subItemTime = "";
            String subItemNextStation = "";
            JSONArray subtitles = card.optJSONArray("subTitleItems");
            if (subtitles != null) {
                for (int i = 0; i < subtitles.length(); i++) {
                    JSONObject item = subtitles.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String text = optStr(item, "text");
                    if (text.isEmpty()) {
                        continue;
                    }
                    if (direction.isEmpty() && text.contains("方向")) {
                        direction = text.replace("(", "").replace(")", "")
                                .replace("（", "").replace("）", "").trim();
                    }
                    if (subItemTime.isEmpty() && hasTransitTimeText(text)) {
                        subItemTime = text;
                    }
                    if (subItemNextStation.isEmpty()) {
                        subItemNextStation = extractNextStationFromText(text);
                    }
                }
            }
            String directionText = direction.isEmpty() ? ""
                    : (direction.startsWith("开往") ? direction : ("开往" + direction));
            String etaFallback = firstNonEmpty(optStr(card, "etaText"), optStr(card, "eta"),
                    optStr(card, "remainTimeText"), optStr(card, "arriveTime"));

            StringBuilder plan = new StringBuilder();
            StringBuilder planColors = new StringBuilder();
            boolean anyColor = false;
            JSONArray stages = card.optJSONArray("planData");
            if (stages != null) {
                for (int i = 0; i < stages.length() && i < 12; i++) {
                    if (i > 0) {
                        plan.append('|');
                        planColors.append('|');
                    }
                    JSONObject stage = stages.optJSONObject(i);
                    if (stage == null) {
                        continue;
                    }
                    String stageText = optStr(stage, "text");
                    String suffix = optStr(stage, "subText");
                    if (stageText.isEmpty() && "bus_foot_a".equals(optStr(stage, "icon"))) {
                        stageText = "步行" + suffix + "分";
                    } else if (stageText.isEmpty()) {
                        stageText = suffix;
                    }
                    plan.append(stageText);
                    String stageColor = extractPlanStageColor(stage);
                    if (!stageColor.isEmpty()) {
                        planColors.append(stageColor);
                        anyColor = true;
                    }
                }
            }
            String transitNodes = plan.length() > 640 ? "" : plan.toString();
            String transitColors = (anyColor && planColors.length() <= 256) ? planColors.toString() : "";
            JSONObject location = optJsonObj(card, "location");
            int transitIndex = location == null ? -1 : location.optInt("index", -1);
            boolean riding = isTransitRiding(transitNodes, transitIndex);
            String currentStage = currentTransitStage(transitNodes, transitIndex);
            int remainStations = -1;
            if (riding && location != null && location.has("remainStations") && !location.isNull("remainStations")) {
                Object rawStops = location.opt("remainStations");
                if (rawStops instanceof Number) {
                    double v = ((Number) rawStops).doubleValue();
                    if (!Double.isNaN(v) && !Double.isInfinite(v) && v == Math.rint(v) && v >= 0 && v < 1000) {
                        remainStations = (int) v;
                    }
                }
            }
            if (!riding) {
                remaining = stripTransitStopCount(remaining);
            }
            if (remainStations >= 0 && remaining.isEmpty()) {
                remaining = "剩" + remainStations + "站";
            }
            if (!hasTransitTimeText(remaining)) {
                String extraTime = firstNonEmpty(subItemTime, etaFallback);
                if (!extraTime.isEmpty()) {
                    remaining = joinNonEmpty(" · ", remaining, extraTime);
                }
            }
            int remainSeconds = extractTransitRemainSeconds(card, location, searchRoot,
                    remaining, subItemTime, etaFallback);
            if (remainSeconds <= 0 && searchRoot != root) {
                remainSeconds = extractTransitRemainSeconds(null, null, root);
            }

            // Priority 1: explicit JSON keys
            String nextStation = "";
            JSONObject[] nsSources = {card, location, searchRoot, root};
            for (JSONObject nsSrc : nsSources) {
                if (nsSrc == null) {
                    continue;
                }
                for (String key : TRANSIT_NEXT_STATION_KEYS) {
                    String cand = optStr(nsSrc, key);
                    if (!cand.isEmpty()) {
                        nextStation = cand;
                        break;
                    }
                }
                if (!nextStation.isEmpty()) {
                    break;
                }
            }
            // Priority 2: subText station recognition (only when riding)
            String subTextStation = riding ? extractStationFromSubText(station) : "";
            if (nextStation.isEmpty() && !subTextStation.isEmpty()) {
                nextStation = subTextStation;
            }
            // Priority 3: text extraction
            if (nextStation.isEmpty()) {
                nextStation = firstNonEmpty(
                        extractNextStationFromText(instruction),
                        subItemNextStation,
                        extractNextStationFromText(remaining),
                        extractNextStationFromText(tip)
                );
            }

            boolean offRoute = optFlag(card, "offRoute");
            boolean stationPromotedToTitle = false;
            String title;
            if (!line.isEmpty() && !instruction.isEmpty()) {
                title = joinNonEmpty(" · ", line, instruction);
            } else if (!instruction.isEmpty()) {
                title = instruction;
            } else if (!line.isEmpty()) {
                if (!station.isEmpty() && !TRANSIT_STOP_ONLY_PATTERN.matcher(station).matches()) {
                    title = joinNonEmpty(" · ", line, station);
                    stationPromotedToTitle = true;
                } else {
                    title = line;
                }
            } else {
                title = joinNonEmpty(" · ", currentStage, station);
                stationPromotedToTitle = true;
            }

            if (riding && !offRoute && !nextStation.isEmpty()) {
                String lineHint = line.isEmpty() ? currentStage : line;
                String promoted = applyTransitNextStationTitle(
                        title, lineHint, instruction, nextStation, true, false);
                if (promoted.contains(nextStation)) {
                    title = promoted;
                    if (station.equals(nextStation) || (!subTextStation.isEmpty() && subTextStation.equals(nextStation))) {
                        stationPromotedToTitle = true;
                    }
                    remaining = stripRedundantNextStation(remaining, nextStation);
                }
            }

            String stationPart = stationPromotedToTitle ? "" : station;
            if (!stationPart.isEmpty() && title.contains(stationPart)) {
                stationPart = "";
            }
            String parsedBody = joinNonEmpty(" · ", directionText, remaining);
            String detail = offRoute ? joinNonEmpty(" · ", "已偏航", tip)
                    : (parsedBody.isEmpty() ? remaining : parsedBody);
            String body = joinNonEmpty(" · ", stationPart, detail);
            if (!offRoute && remainSeconds > 0 && !hasTransitTimeText(body)) {
                body = joinNonEmpty(" · ", body, formatTransitRemainMinutes(remainSeconds));
            }

            JSONObject payload = new JSONObject();
            try {
                payload.put("navMode", "transit");
                putIfNotEmpty(payload, "title", title);
                putIfNotEmpty(payload, "subTitle", body);
                putIfNotEmpty(payload, "nextStation", nextStation);
                putIfNotEmpty(payload, "transitLine", line);
                if (!transitNodes.isEmpty()) {
                    payload.put("transitNodes", transitNodes);
                }
                putIfNotEmpty(payload, "transitColors", transitColors);
                payload.put("transitIndex", transitIndex);
                if (remainStations >= 0) {
                    payload.put("remainStations", remainStations);
                }
                if (offRoute) {
                    payload.put("offRoute", true);
                }
                payload.put("remainMeters", -1);
                payload.put("remainSeconds", remainSeconds);
                payload.put("progress", -1);
            } catch (JSONException ignored) {
            }
            return new FeedEnvelope(
                    FeedProtocolV1.PROTOCOL_VERSION, 0L, FeedProtocolV1.EVENT_UPSERT,
                    FeedProtocolV1.CH_AMAP_HOOK, AMAP_PKG, AMAP_PKG, sessionKey,
                    FeedProtocolV1.ID_SINGLETON, FeedProtocolV1.TPL_NAVI_TRANSIT, "536879184",
                    new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_ACTIVE, "", nowMs, nowMs,
                            FeedProtocolV1.DEFAULT_TTL_TRANSIT_MS),
                    dedup, payload, Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                    FeedProtocolV1.TPL_NAVI_TRANSIT + " " + AMAP_PKG + " | " + truncate(title, 30)
            );
        }

        // Fallback infos payload (mirrors AmapSceneData.fromPayload TRANSIT).
        JSONObject info = optJsonObj(searchRoot, "infos");
        if (info == null && dataObj != null) {
            info = optJsonObj(dataObj, "infos");
        }
        if (info == null && searchRoot != root) {
            info = optJsonObj(root, "infos");
        }
        if (info != null && info.has("startSecond") && info.has("endSecond")) {
            JSONObject endPayload = makeReasonPayload("infos_end");
            try {
                endPayload.put("navMode", "transit");
            } catch (JSONException ignored) {
            }
            return new FeedEnvelope(
                    FeedProtocolV1.PROTOCOL_VERSION, 0L, FeedProtocolV1.EVENT_REMOVE,
                    FeedProtocolV1.CH_AMAP_HOOK, AMAP_PKG, AMAP_PKG, sessionKey,
                    FeedProtocolV1.ID_SINGLETON, FeedProtocolV1.TPL_NAVI_TRANSIT, "536879184",
                    new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_CANCELLED, "", nowMs, nowMs, 0L),
                    dedup, endPayload, Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                    "end transit " + AMAP_PKG
            );
        }
        JSONObject src = info != null ? info : (dataObj != null ? dataObj : searchRoot);
        String line = firstNonEmpty(optStr(src, "lineName"), optStr(src, "routeName"));
        String titlePart = firstNonEmpty(optStr(src, "title"), optStr(src, "mainTitle"));
        String bodyPart = firstNonEmpty(optStr(src, "msg"), optStr(src, "content"), optStr(src, "subTitle"));
        String next = firstNonEmpty(optStr(src, "nextStation"), optStr(src, "nextStationName"),
                optStr(src, "nextStopName"));
        String etaText = firstNonEmpty(optStr(src, "etaText"), optStr(src, "eta"));
        int stops = src.optInt("remainStations", src.optInt("leftStationCount", src.optInt("remainStopNum", -1)));
        int remainSeconds = extractTransitRemainSeconds(src, null, searchRoot, bodyPart, etaText);
        if (remainSeconds <= 0 && searchRoot != root) {
            remainSeconds = extractTransitRemainSeconds(null, null, root);
        }
        if (line.isEmpty() && titlePart.isEmpty() && bodyPart.isEmpty() && next.isEmpty() && stops < 0) {
            return null;
        }
        String title = !next.isEmpty()
                ? (line.isEmpty() ? ("下一站 " + next) : (line + " · 下一站 " + next))
                : firstNonEmpty(joinNonEmpty(" · ", line, titlePart), "公交地铁导航");
        String body = joinNonEmpty(" · ", bodyPart, stops < 0 ? "" : ("剩 " + stops + " 站"));
        if (!hasTransitTimeText(body) && !etaText.isEmpty()) {
            body = joinNonEmpty(" · ", body, etaText);
        }
        if (remainSeconds > 0 && !hasTransitTimeText(body)) {
            body = joinNonEmpty(" · ", body, formatTransitRemainMinutes(remainSeconds));
        }
        JSONObject payload = new JSONObject();
        try {
            payload.put("navMode", "transit");
            putIfNotEmpty(payload, "title", title);
            putIfNotEmpty(payload, "subTitle", body);
            putIfNotEmpty(payload, "nextStation", next);
            putIfNotEmpty(payload, "transitLine", line);
            payload.put("remainMeters", -1);
            payload.put("remainSeconds", remainSeconds);
            payload.put("progress", -1);
        } catch (JSONException ignored) {
        }
        return new FeedEnvelope(
                FeedProtocolV1.PROTOCOL_VERSION, 0L, FeedProtocolV1.EVENT_UPSERT,
                FeedProtocolV1.CH_AMAP_HOOK, AMAP_PKG, AMAP_PKG, sessionKey,
                FeedProtocolV1.ID_SINGLETON, FeedProtocolV1.TPL_NAVI_TRANSIT, "536879184",
                new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_ACTIVE, "", nowMs, nowMs,
                        FeedProtocolV1.DEFAULT_TTL_TRANSIT_MS),
                dedup, payload, Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                FeedProtocolV1.TPL_NAVI_TRANSIT + " " + AMAP_PKG + " | " + truncate(title, 30)
        );
    }

    public static FeedEnvelope normalizeAmapTransitText(String intentName, String rawTitle,
                                                        String rawContent, long nowMs) {
        String title = rawTitle == null ? "" : rawTitle.trim();
        String content = rawContent == null ? "" : rawContent.trim();
        if (content.startsWith("{")) {
            return normalizeAmapTransit103(content, nowMs);
        }
        if (title.startsWith("{")) {
            return normalizeAmapTransit103(title, nowMs);
        }
        if (title.isEmpty() && content.isEmpty()) {
            return null;
        }
        boolean genericTitle = title.isEmpty() || "高德地图".equals(title) || "高德导航".equals(title);
        boolean placeholderContent = content.isEmpty() || "高德地图".equals(content)
                || content.contains("正在后台运行") || content.contains("后台定位");
        if (genericTitle && placeholderContent) {
            return null;
        }
        String nextStation = firstNonEmpty(
                extractNextStationFromText(title),
                extractNextStationFromText(content));
        int remainSeconds = extractTransitRemainSeconds(null, null, null, title, content);
        String all = title + " " + content;
        String matchedLine = "";
        Matcher lm = TRANSIT_LINE_TEXT_PATTERN.matcher(all);
        if (lm.find()) {
            matchedLine = lm.group(1);
        }
        boolean looksRiding = all.contains("地铁") || all.contains("号线") || all.contains("路")
                || all.contains("公交") || all.contains("乘车") || all.contains("下一站")
                || all.contains("即将到");
        boolean isWalkOrOffRoute = title.contains("步行") || all.contains("偏航");
        String outTitle = firstNonEmpty(title, content);
        String outBody = title.isEmpty() ? "" : content;
        if (!nextStation.isEmpty() && !outTitle.contains(nextStation) && looksRiding && !isWalkOrOffRoute) {
            outTitle = applyTransitNextStationTitle(outTitle, matchedLine, outTitle, nextStation, true, false);
            outBody = stripRedundantNextStation(outBody, nextStation);
        }
        if (remainSeconds > 0 && !hasTransitTimeText(outBody)) {
            outBody = joinNonEmpty(" · ", outBody, formatTransitRemainMinutes(remainSeconds));
        }
        String safeIntent = (intentName == null || intentName.isEmpty()) ? "transit_notify_103" : intentName;
        String sessionKey = "hook:" + AMAP_PKG + ":transit:default";
        FeedEnvelope.DedupHint dedup = new FeedEnvelope.DedupHint(0, "", "", "", safeIntent, AMAP_PKG, false);
        JSONObject payload = new JSONObject();
        try {
            payload.put("navMode", "transit");
            putIfNotEmpty(payload, "title", outTitle);
            putIfNotEmpty(payload, "subTitle", outBody);
            putIfNotEmpty(payload, "nextStation", nextStation);
            putIfNotEmpty(payload, "transitLine", matchedLine);
            payload.put("remainMeters", -1);
            payload.put("remainSeconds", remainSeconds);
            payload.put("progress", -1);
        } catch (JSONException ignored) {
        }
        return new FeedEnvelope(
                FeedProtocolV1.PROTOCOL_VERSION, 0L, FeedProtocolV1.EVENT_UPSERT,
                FeedProtocolV1.CH_AMAP_HOOK, AMAP_PKG, AMAP_PKG, sessionKey,
                FeedProtocolV1.ID_SINGLETON, FeedProtocolV1.TPL_NAVI_TRANSIT, "536879184",
                new FeedEnvelope.Lifecycle(FeedProtocolV1.STATE_ACTIVE, "", nowMs, nowMs,
                        FeedProtocolV1.DEFAULT_TTL_TRANSIT_MS),
                dedup, payload, Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                FeedProtocolV1.TPL_NAVI_TRANSIT + " " + AMAP_PKG + " | " + truncate(outTitle, 30)
        );
    }

    private static boolean optFlag(JSONObject obj, String key) {
        return obj != null && (obj.optBoolean(key, false) || obj.optInt(key, 0) == 1);
    }

    public static boolean isTransitRiding(String plan, int index) {
        if (plan == null || plan.isEmpty() || index < 0) {
            return false;
        }
        String[] stages = plan.split("\\|", -1);
        if (index >= stages.length) {
            return false;
        }
        String current = stages[index].trim();
        if (current.isEmpty()) {
            return false;
        }
        return !(current.contains("步行") || current.contains("换乘")
                || current.contains("进站") || current.contains("前往车站")
                || current.contains("候车") || current.contains("等待上车")
                || current.contains("起点") || current.contains("出站")
                || current.equals("目的地") || current.contains("到达目的地") || current.contains("终点"));
    }

    private static String stripTransitStopCount(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String cleaned = TRANSIT_STOP_COUNT.matcher(text).replaceAll("");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        cleaned = cleaned.replaceAll("^[·,，、;；/|\\-]+\\s*|\\s*[·,，、;；/|\\-]+$", "").trim();
        return cleaned;
    }

    public static String sniffImageMime(byte[] data) {
        if (data == null || data.length < 4) {
            return "application/octet-stream";
        }
        if ((data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return "image/png";
        }
        if (data.length >= 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "image/webp";
        }
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        return "application/octet-stream";
    }

    public static byte[] decodeBase64Image(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String s = raw.trim();
        int comma = s.indexOf(',');
        if (s.startsWith("data:") && comma > 0) {
            s = s.substring(comma + 1);
        }
        String cleaned = s.replace("\n", "").replace("\r", "").replace(" ", "").replace("\t", "");
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(cleaned);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static String stripHtml(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        if (s.indexOf('<') < 0 && s.indexOf('&') < 0) {
            return s.trim();
        }
        return s.replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .trim();
    }

    static String extractNestedServiceId(Object rawSid, int depth) {
        if (rawSid == null || rawSid == JSONObject.NULL || depth > 4) {
            return "";
        }
        if (rawSid instanceof JSONObject) {
            JSONObject sidObj = (JSONObject) rawSid;
            if (sidObj.has("default") && !sidObj.isNull("default")) {
                String def = extractNestedServiceId(sidObj.opt("default"), depth + 1);
                if (!def.isEmpty()) {
                    return def;
                }
            }
            if (sidObj.has("map") && !sidObj.isNull("map")) {
                String mapVal = extractNestedServiceId(sidObj.opt("map"), depth + 1);
                if (!mapVal.isEmpty()) {
                    return mapVal;
                }
            }
            Iterator<String> it = sidObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("default".equals(k) || "map".equals(k)) {
                    continue;
                }
                String v = extractNestedServiceId(sidObj.opt(k), depth + 1);
                if (!v.isEmpty()) {
                    return v;
                }
            }
            return "";
        }
        String s = String.valueOf(rawSid).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static void registerFocusAssets(Map<String, FeedEnvelope.AssetRef> out,
                                            String mainPicKey,
                                            String progressPicKey,
                                            Map<String, String> picSources,
                                            Map<String, byte[]> picBinaries,
                                            AssetRegistrar assets) {
        if (assets == null) {
            return;
        }
        String chosenMainKey = pickBinaryKey(mainPicKey, progressPicKey, picBinaries, true);
        if (!chosenMainKey.isEmpty()) {
            byte[] bin = picBinaries.get(chosenMainKey);
            String url = picSources != null ? safe(picSources.get(chosenMainKey)) : "";
            FeedEnvelope.AssetRef ref = assets.register(bin, sniffImageMime(bin), 0, 0, url);
            if (ref != null) {
                out.put(FeedProtocolV1.ASSET_MAIN_ICON, ref);
            }
        }
        String chosenProgKey = pickBinaryKey(progressPicKey, chosenMainKey, picBinaries, false);
        if (!chosenProgKey.isEmpty() && !chosenProgKey.equals(chosenMainKey)) {
            byte[] bin = picBinaries.get(chosenProgKey);
            String url = picSources != null ? safe(picSources.get(chosenProgKey)) : "";
            FeedEnvelope.AssetRef ref = assets.register(bin, sniffImageMime(bin), 0, 0, url);
            if (ref != null) {
                out.put(FeedProtocolV1.ASSET_PROGRESS_ICON, ref);
            }
        }
    }

    private static String pickBinaryKey(String preferredKey, String skipKey,
                                        Map<String, byte[]> picBinaries, boolean allowFallback) {
        if (picBinaries == null || picBinaries.isEmpty()) {
            return "";
        }
        if (preferredKey != null && !preferredKey.isEmpty()) {
            byte[] exact = picBinaries.get(preferredKey);
            if (exact != null && exact.length > 0) {
                return preferredKey;
            }
            if (!preferredKey.startsWith("miui.focus.pic_")) {
                String prefixed = "miui.focus.pic_" + preferredKey;
                byte[] p = picBinaries.get(prefixed);
                if (p != null && p.length > 0) {
                    return prefixed;
                }
            }
        }
        if (!allowFallback) {
            return "";
        }
        String fallback = "";
        for (Map.Entry<String, byte[]> e : picBinaries.entrySet()) {
            String k = e.getKey();
            if (k == null || k.equals(skipKey) || e.getValue() == null || e.getValue().length == 0) {
                continue;
            }
            String low = k.toLowerCase(Locale.US);
            if (low.contains("turn") || low.contains("arrow") || low.contains("island")
                    || low.contains("ticker") || low.contains("app_icon")) {
                return k;
            }
            if (fallback.isEmpty()) {
                fallback = k;
            }
        }
        return fallback;
    }

    private static String classifyCh6Template(String pkg, String scene, String business,
                                                String allText, int progress) {
        String sLow = scene.toLowerCase(Locale.US);
        String bLow = business.toLowerCase(Locale.US);
        if ("com.MobileTicket".equals(pkg) || sLow.contains("train") || sLow.contains("flight")
                || bLow.contains("train") || bLow.contains("flight")
                || FLIGHT_NO_PATTERN.matcher(allText).find() || TRAIN_NO_PATTERN.matcher(allText).find()) {
            return FeedProtocolV1.TPL_FOCUS_TRAVEL;
        }
        if (!isFoodDelivery(scene, business)
                && (sLow.contains("pickup") || sLow.contains("express") || sLow.contains("ticket")
                || bLow.contains("pickup") || "com.taobao.movie.android".equals(pkg) || "cn.damai".equals(pkg)
                || allText.contains("取件码") || allText.contains("取餐码") || allText.contains("提货码")
                || PICKUP_CODE_PATTERN.matcher(allText).find())) {
            return FeedProtocolV1.TPL_FOCUS_ACCESS_CODE;
        }
        if (sLow.contains("transit") || sLow.contains("bus") || sLow.contains("subway")
                || allText.contains("下一站") || allText.contains("即将到站") || allText.contains("站后下车")) {
            return FeedProtocolV1.TPL_NAVI_TRANSIT;
        }
        if (sLow.contains("navi") || bLow.contains("navi")
                || (AMAP_PKG.equals(pkg) && !allText.contains("打车") && !PLATE_PATTERN.matcher(allText).find())) {
            return FeedProtocolV1.TPL_NAVI_TURN;
        }
        if (isFoodDelivery(scene, business) || isCarHailing(scene, business)
                || sLow.contains("delivery") || bLow.contains("bike") || progress >= 0
                || "com.jingyao.easybike".equals(pkg) || "com.sdu.didi.psnger".equals(pkg)) {
            return FeedProtocolV1.TPL_FOCUS_PROGRESS;
        }
        return FeedProtocolV1.TPL_FOCUS_GENERIC;
    }

    private static String hintServiceId(String pkg, String templateType, String scene, String business) {
        if ("com.taobao.taobao".equals(pkg) && isFoodDelivery(scene, business)) return "536878642";
        if ("com.sankuai.meituan".equals(pkg) || "com.sankuai.meituan.takeoutnew".equals(pkg)) return "536878029";
        if ("me.ele".equals(pkg)) return "536878973";
        if ("com.jingdong.app.mall".equals(pkg) && isFoodDelivery(scene, business)) return "536878631";
        if ("com.pupumall.customer".equals(pkg)) return "536878835";
        if ("com.sdu.didi.psnger".equals(pkg)) return "536879187";
        if (AMAP_PKG.equals(pkg) && isCarHailing(scene, business)) return "536879321";
        if (AMAP_PKG.equals(pkg) && FeedProtocolV1.TPL_NAVI_TURN.equals(templateType)) return "536879184";
        if ("com.baidu.BaiduMap".equals(pkg)) return "536879239";
        if ("com.jingyao.easybike".equals(pkg)) return "536878855";
        if ("com.taobao.movie.android".equals(pkg)) return "536878360";
        if ("cn.damai".equals(pkg)) return "536878300";
        if ("com.MobileTicket".equals(pkg)) return "536877079";
        if (FeedProtocolV1.TPL_FOCUS_ACCESS_CODE.equals(templateType)) return "536878933";
        return "";
    }

    private static boolean isFoodDelivery(String scene, String business) {
        return "foodDelivery".equalsIgnoreCase(scene)
                || "food_delivery".equalsIgnoreCase(business)
                || "takeout".equalsIgnoreCase(business);
    }

    private static boolean isCarHailing(String scene, String business) {
        return "carHailing".equalsIgnoreCase(scene)
                || "taxi".equalsIgnoreCase(business)
                || "ride_hailing".equalsIgnoreCase(business);
    }

    private static String resolveLifecycleState(String allText, String templateType) {
        if (allText.contains("已取消") || allText.contains("订单关闭") || allText.contains("已退款")
                || allText.contains("取消叫车") || allText.contains("行程已结束")) {
            return FeedProtocolV1.STATE_TERMINAL;
        }
        if (FeedProtocolV1.TPL_FOCUS_PROGRESS.equals(templateType)
                && (allText.contains("已送达") || allText.contains("订单已完成"))) {
            return FeedProtocolV1.STATE_DELIVERED;
        }
        return FeedProtocolV1.STATE_ACTIVE;
    }

    private static String inferCodeCategory(String pkg, String allText) {
        if ("com.taobao.movie.android".equals(pkg) || "cn.damai".equals(pkg)
                || allText.contains("电影票") || allText.contains("演出票") || allText.contains("取票码")) {
            return "ticket";
        }
        if (allText.contains("取餐码") || allText.contains("饮品") || allText.contains("奶茶") || allText.contains("咖啡")) {
            return "food";
        }
        return "express";
    }

    private static String extractPickupCode(String allText, String highlightTitle, String islandRight) {
        Matcher m = PICKUP_CODE_PATTERN.matcher(allText);
        if (m.find()) {
            return m.group(1).trim();
        }
        if (looksLikeCode(islandRight)) {
            return islandRight.trim();
        }
        if (looksLikeCode(highlightTitle)) {
            return highlightTitle.trim();
        }
        return "";
    }

    private static boolean looksLikeCode(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim();
        return t.length() >= 2 && t.length() <= 12 && t.matches("[A-Za-z0-9\\-]+") && t.matches(".*\\d.*");
    }

    private static int parseDistanceMeters(String distanceText, String distanceUnit) {
        if (distanceText == null || distanceText.trim().isEmpty()) {
            return -1;
        }
        String d = distanceText.trim();
        String u = distanceUnit == null ? "" : distanceUnit.trim().toLowerCase(Locale.US);
        // Reject prose guidance like "请先行驶到出口" when no leading numeric value exists.
        if (!d.matches("^[0-9]+(?:\\.[0-9]+)?\\s*(?:m|米|km|公里|千米)?$")) {
            return -1;
        }
        Matcher m = NUMBER_PATTERN.matcher(d);
        if (!m.find()) {
            return -1;
        }
        try {
            double val = Double.parseDouble(m.group(1));
            String lower = d.toLowerCase(Locale.US);
            if (lower.contains("km") || lower.contains("公里") || lower.contains("千米")
                    || u.contains("km") || u.contains("公里") || u.contains("千米")) {
                return (int) Math.round(val * 1000.0);
            }
            return (int) Math.round(val);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static long resolveCh6TtlMs(int timeoutMin, String state, String templateType) {
        if (FeedProtocolV1.STATE_TERMINAL.equals(state)) {
            return FeedProtocolV1.DEFAULT_TTL_TERMINAL_MS;
        }
        if (timeoutMin > 0) {
            return clampTtl((long) timeoutMin * 60_000L);
        }
        if (FeedProtocolV1.STATE_DELIVERED.equals(state)) {
            return FeedProtocolV1.DEFAULT_TTL_DELIVERED_MS;
        }
        if (FeedProtocolV1.TPL_FOCUS_ACCESS_CODE.equals(templateType)
                || FeedProtocolV1.TPL_FOCUS_TRAVEL.equals(templateType)) {
            return FeedProtocolV1.DEFAULT_TTL_LONG_FOCUS_MS;
        }
        if (FeedProtocolV1.TPL_NAVI_TURN.equals(templateType)
                || FeedProtocolV1.TPL_NAVI_TRANSIT.equals(templateType)) {
            return FeedProtocolV1.DEFAULT_TTL_TRANSIT_MS;
        }
        return FeedProtocolV1.DEFAULT_TTL_FOCUS_MS;
    }

    private static long clampTtl(long ttlMs) {
        if (ttlMs < FeedProtocolV1.MIN_TTL_MS) {
            return FeedProtocolV1.MIN_TTL_MS;
        }
        if (ttlMs > FeedProtocolV1.MAX_TTL_MS) {
            return FeedProtocolV1.MAX_TTL_MS;
        }
        return ttlMs;
    }

    private static int clampPercent(int p) {
        if (p < 0) {
            return -1;
        }
        return Math.min(100, p);
    }

    private static int parseColorSafe(String s) {
        if (s == null) {
            return 0;
        }
        String t = s.trim();
        if (t.isEmpty() || t.charAt(0) != '#') {
            return 0;
        }
        try {
            if (t.length() == 7) {
                return 0xFF000000 | (int) Long.parseLong(t.substring(1), 16);
            }
            if (t.length() == 9) {
                return (int) Long.parseLong(t.substring(1), 16);
            }
        } catch (NumberFormatException ignored) {
        }
        return 0;
    }

    private static JSONObject makeReasonPayload(String reason) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("reason", reason);
        } catch (JSONException ignored) {
        }
        return obj;
    }

    private static void putIfNotEmpty(JSONObject obj, String key, String value) throws JSONException {
        if (value != null && !value.isEmpty()) {
            obj.put(key, value);
        }
    }

    private static void putRawIfPresent(JSONObject out, JSONObject src, String key) throws JSONException {
        if (src != null && src.has(key) && !src.isNull(key)) {
            out.put(key, src.opt(key));
        }
    }

    private static String shopName(JSONObject obj) {
        if (obj == null) {
            return "";
        }
        return firstNonEmpty(optStr(obj, "shopName"), optStr(obj, "storeName"),
                optStr(obj, "merchantName"), optStr(obj, "brandName"));
    }

    private static JSONObject firstObj(List<JSONObject> scopes, String key) {
        for (JSONObject sc : scopes) {
            JSONObject obj = sc.optJSONObject(key);
            if (obj != null) {
                return obj;
            }
        }
        return null;
    }

    private static String findFirstString(List<JSONObject> scopes, String key) {
        for (JSONObject sc : scopes) {
            String v = optStr(sc, key);
            if (!v.isEmpty()) {
                return v;
            }
        }
        return "";
    }

    private static String findFirstScalar(List<JSONObject> scopes, String key) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                String v = String.valueOf(sc.opt(key)).trim();
                if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                    return v;
                }
            }
        }
        return "";
    }

    private static boolean findFirstBoolean(List<JSONObject> scopes, String key, boolean fallback) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                return sc.optBoolean(key, fallback);
            }
        }
        return fallback;
    }

    private static int findFirstInt(List<JSONObject> scopes, String key, int fallback) {
        for (JSONObject sc : scopes) {
            if (sc.has(key) && !sc.isNull(key)) {
                return sc.optInt(key, fallback);
            }
        }
        return fallback;
    }

    private static String optStr(JSONObject obj, String key) {
        return FeedEnvelope.optStr(obj, key, "").trim();
    }

    private static String nonBlank(String s) {
        return s == null ? "" : s.trim();
    }

    private static String nonEmpty(String s, String fallback) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? fallback : t;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String joinNonEmpty(String sep, String a, String b) {
        String sa = a == null ? "" : a.trim();
        String sb = b == null ? "" : b.trim();
        if (sa.isEmpty()) return sb;
        if (sb.isEmpty() || sb.equals(sa)) return sa;
        return sa + sep + sb;
    }

    private static String joinAll(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isEmpty()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(p);
            }
        }
        return sb.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s == null ? "" : s;
        }
        return s.substring(0, max) + "...";
    }

    private static final String[] PLAN_COLOR_KEYS = {"color", "bgColor", "borderColor", "lineColor"};

    static String normalizeChromaticHexColor(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty() || s.startsWith("@")) {
            return "";
        }
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        if (s.length() == 8) {
            if (s.substring(0, 2).equalsIgnoreCase("00")) {
                return "";
            }
            s = s.substring(2);
        }
        if (s.length() != 6) {
            return "";
        }
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return "";
            }
        }
        String upper = s.toUpperCase(Locale.US);
        int r = Integer.parseInt(upper.substring(0, 2), 16);
        int g = Integer.parseInt(upper.substring(2, 4), 16);
        int b = Integer.parseInt(upper.substring(4, 6), 16);
        if (r >= 0xF0 && g >= 0xF0 && b >= 0xF0) {
            return "";
        }
        if (r <= 0x10 && g <= 0x10 && b <= 0x10) {
            return "";
        }
        return "#" + upper;
    }

    static String extractPlanStageColor(JSONObject stage) {
        if (stage == null) {
            return "";
        }
        for (String key : PLAN_COLOR_KEYS) {
            Object value = stage.opt(key);
            if (value instanceof String) {
                String normalized = normalizeChromaticHexColor((String) value);
                if (!normalized.isEmpty()) {
                    return normalized;
                }
            }
        }
        return "";
    }
}
