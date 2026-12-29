package dev.miums.verifier.feed;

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
        String effectiveTitle = !mainTitle.isEmpty()
                ? mainTitle
                : firstNonEmpty(joinNonEmpty(" ", distCombined, operation), subTitle);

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
        String serviceId = optStr(dataObj, "serviceId");
        String instanceId = optStr(dataObj, "serviceInstanceId");
        int eventType = dataObj.optInt("eventType", 1);
        JSONObject body = dataObj.optJSONObject("eventBody");

        boolean isTaxi = target.toLowerCase(Locale.US).contains("taxi")
                || key.toLowerCase(Locale.US).contains("taxi")
                || "202".equals(serviceId)
                || (body != null && (body.has("plateNo") || body.has("orderStatus") || body.has("driverName")));
        String navMode = "drive";
        String combinedHint = (target + " " + key).toLowerCase(Locale.US);
        if (combinedHint.contains("walk") || "101".equals(serviceId)) {
            navMode = "walk";
        } else if (combinedHint.contains("ride") || combinedHint.contains("bike") || combinedHint.contains("cycle")
                || "102".equals(serviceId)) {
            navMode = "ride";
        }

        String scope = isTaxi ? "taxi" : navMode;
        String idPart = !instanceId.isEmpty() ? instanceId : "default";
        String idStrategy = !instanceId.isEmpty() ? FeedProtocolV1.ID_ENTITY : FeedProtocolV1.ID_SINGLETON;
        String sessionKey = "ch4:" + effPkg + ":" + scope + ":" + idPart;
        String templateType = isTaxi ? FeedProtocolV1.TPL_FOCUS_PROGRESS : FeedProtocolV1.TPL_NAVI_TURN;
        String serviceIdHint = !serviceId.isEmpty() ? serviceId
                : (AMAP_PKG.equals(effPkg) ? (isTaxi ? "536879321" : "536879184") : "");

        boolean isEnd = (eventType == 2);
        long ttlMs = FeedProtocolV1.DEFAULT_TTL_NAVI_MS;
        if (expired > nowMs && expired < Long.MAX_VALUE / 2) {
            ttlMs = clampTtl(expired - nowMs);
        } else if (isTaxi) {
            ttlMs = FeedProtocolV1.DEFAULT_TTL_FOCUS_MS;
        }

        FeedEnvelope.DedupHint dedup = new FeedEnvelope.DedupHint(0, "", "", instanceId, key, effPkg, false);
        FeedEnvelope.Lifecycle lifecycle = new FeedEnvelope.Lifecycle(
                isEnd ? FeedProtocolV1.STATE_CANCELLED : FeedProtocolV1.STATE_ACTIVE,
                String.valueOf(eventType),
                nowMs, nowMs, isEnd ? 0L : ttlMs);

        if (isEnd) {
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
                    makeReasonPayload("eventType_2"),
                    Collections.<String, FeedEnvelope.AssetRef>emptyMap(),
                    "end " + scope + " " + effPkg
            );
        }

        JSONObject payload = new JSONObject();
        try {
            putIfNotEmpty(payload, "target", target);
            putIfNotEmpty(payload, "key", key);
            putIfNotEmpty(payload, "serviceId", serviceId);
            payload.put("eventType", eventType);
            if (isTaxi) {
                putIfNotEmpty(payload, "scene", "carHailing");
                putIfNotEmpty(payload, "business", "taxi");
                if (body != null) {
                    putIfNotEmpty(payload, "title", firstNonEmpty(optStr(body, "first_desc"), optStr(body, "plateNo")));
                    putIfNotEmpty(payload, "content", optStr(body, "second_desc"));
                    putIfNotEmpty(payload, "plateNumber", optStr(body, "plateNo"));
                    putIfNotEmpty(payload, "driverName", optStr(body, "driverName"));
                    putIfNotEmpty(payload, "stage", optStr(body, "orderStatus"));
                    payload.put("progress", body.has("progress") && !body.isNull("progress")
                            ? clampPercent(body.optInt("progress", -1)) : -1);
                }
            } else {
                putIfNotEmpty(payload, "navMode", navMode);
                if (body != null) {
                    putIfNotEmpty(payload, "title", optStr(body, "first_desc"));
                    putIfNotEmpty(payload, "mainTitle", optStr(body, "first_desc"));
                    putIfNotEmpty(payload, "subTitle", optStr(body, "second_desc"));
                    putIfNotEmpty(payload, "roadName", optStr(body, "second_desc"));
                    payload.put("remainMeters", body.optInt("route_remain_dist", -1));
                    payload.put("remainSeconds", body.optInt("route_remain_time", -1));
                    payload.put("progress", body.has("progress") && !body.isNull("progress")
                            ? clampPercent(body.optInt("progress", -1)) : -1);
                }
            }
        } catch (JSONException ignored) {
        }

        String sum = templateType + " " + effPkg + " scope=" + scope
                + (body != null && !optStr(body, "first_desc").isEmpty()
                ? (" | " + truncate(optStr(body, "first_desc"), 30)) : "");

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
}
