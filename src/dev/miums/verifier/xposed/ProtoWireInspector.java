package dev.miums.verifier.xposed;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java (zero Android dependency) Protobuf wire inspector for OPush MCS downlink frames.
 * Reads raw byte copies BEFORE OPush zeroes special payloads (field 22/23) or throws on
 * routing (field 15/39), always masks registrationId fields (17/41), and classifies
 * SceneService cloud Fluid Cloud JSON protocols.
 */
public final class ProtoWireInspector {

    public static final String SCENESERVICE_PKG = "com.coloros.sceneservice";
    public static final String UMS_PKG = "com.oplus.pantanal.ums";

    private static final int MAX_BYTES = 131072;
    private static final int MAX_FIELDS = 256;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ProtoWireInspector() {
    }

    public static final class EnvelopeInspection {
        public final int messageCount;
        public final boolean hasSkippedVariants;
        public final boolean hasUnsupportedTypes;
        public final String summary;
        public final String json;

        EnvelopeInspection(int messageCount, boolean hasSkippedVariants,
                           boolean hasUnsupportedTypes, String summary, String json) {
            this.messageCount = messageCount;
            this.hasSkippedVariants = hasSkippedVariants;
            this.hasUnsupportedTypes = hasUnsupportedTypes;
            this.summary = summary;
            this.json = json;
        }
    }

    public static final class DataInspection {
        public final String targetPackage;
        public final String maskedRegId;
        public final int messageType;
        public final boolean hasSpecialPayload;
        public final boolean hasRouting;
        public final boolean isFluidCloudHit;
        public final String fluidCloudProtocol;
        public final String summary;
        public final String json;

        DataInspection(String targetPackage, String maskedRegId, int messageType,
                       boolean hasSpecialPayload, boolean hasRouting,
                       boolean isFluidCloudHit, String fluidCloudProtocol,
                       String summary, String json) {
            this.targetPackage = targetPackage;
            this.maskedRegId = maskedRegId;
            this.messageType = messageType;
            this.hasSpecialPayload = hasSpecialPayload;
            this.hasRouting = hasRouting;
            this.isFluidCloudHit = isFluidCloudHit;
            this.fluidCloudProtocol = fluidCloudProtocol;
            this.summary = summary;
            this.json = json;
        }
    }

    public static final class NotificationInspection {
        public final String targetPackage;
        public final String channelId;
        public final String firstClassify;
        public final String maskedRegId;
        public final boolean hasRouting;
        public final boolean isFluidCloudHit;
        public final String fluidCloudProtocol;
        public final String summary;
        public final String json;

        NotificationInspection(String targetPackage, String channelId, String firstClassify,
                               String maskedRegId, boolean hasRouting,
                               boolean isFluidCloudHit, String fluidCloudProtocol,
                               String summary, String json) {
            this.targetPackage = targetPackage;
            this.channelId = channelId;
            this.firstClassify = firstClassify;
            this.maskedRegId = maskedRegId;
            this.hasRouting = hasRouting;
            this.isFluidCloudHit = isFluidCloudHit;
            this.fluidCloudProtocol = fluidCloudProtocol;
            this.summary = summary;
            this.json = json;
        }
    }

    public static String maskRegId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int len = raw.length();
        if (len <= 12) {
            return "<masked len=" + len + ">";
        }
        return raw.substring(0, 6) + "..." + raw.substring(len - 4) + "(len=" + len + ")";
    }

    public static String previewBytes(byte[] data, int maxUtf8, int maxHex) {
        if (data == null || data.length == 0) {
            return "";
        }
        if (looksLikeUtf8Text(data)) {
            String text = new String(data, StandardCharsets.UTF_8);
            if (text.length() <= maxUtf8) {
                return text;
            }
            return text.substring(0, maxUtf8) + "...(len=" + data.length + "B)";
        }
        return formatHexPreview(data, maxHex);
    }

    public static String formatHexPreview(byte[] data, int maxBytes) {
        if (data == null || data.length == 0) {
            return "hex[len=0]:";
        }
        int n = Math.min(data.length, Math.max(0, maxBytes));
        char[] out = new char[n * 2];
        for (int i = 0; i < n; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        String suffix = data.length > n ? "..." : "";
        return "hex[len=" + data.length + "]:" + new String(out) + suffix;
    }

    private static boolean looksLikeUtf8Text(byte[] data) {
        int sampleLen = Math.min(data.length, 4096);
        String decoded = new String(data, 0, sampleLen, StandardCharsets.UTF_8);
        if (decoded.isEmpty()) {
            return false;
        }
        int printable = 0;
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (c == '\uFFFD') {
                return false;
            }
            if (c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c < 0x7F) || c >= 0xA0) {
                printable++;
            } else {
                return false;
            }
        }
        return printable == decoded.length();
    }

    private static String utf8Safe(byte[] data, int maxChars) {
        if (data == null || data.length == 0) {
            return "";
        }
        String s = new String(data, StandardCharsets.UTF_8);
        if (s.length() <= maxChars) {
            return s;
        }
        return s.substring(0, maxChars) + "...(truncated " + s.length() + ")";
    }

    public static String classifyFluidCloud(String targetPackage, String content) {
        boolean isTargetFluid = SCENESERVICE_PKG.equals(targetPackage)
                || UMS_PKG.equals(targetPackage);
        if (content != null && !content.isEmpty()) {
            boolean hasMethod = hasJsonKey(content, "method");
            boolean hasEventBody = hasJsonKey(content, "eventBody");
            boolean hasProvider = hasJsonKey(content, "provider");
            if (hasMethod
                    && (content.contains("\"shareIntent\"")
                    || content.contains("\"deleteIntent\"")
                    || content.contains("\"deleteEntity\""))
                    && (hasEventBody || hasProvider)) {
                return "standard_intent";
            }
            if (hasJsonKey(content, "appPkg")) {
                return "takeout_push";
            }
            if (hasEventBody && (hasJsonKey(content, "serviceProvider") || hasJsonKey(content, "serviceType"))) {
                return "legacy_intent";
            }
            if (content.contains("express_bind") || content.contains("express_event")) {
                return "express";
            }
            if (content.contains("acc_dev_change")) {
                return "trip";
            }
        }
        return isTargetFluid ? "sceneservice_raw" : "";
    }

    private static boolean hasJsonKey(String json, String key) {
        return json.contains("\"" + key + "\"");
    }

    public static EnvelopeInspection inspectEnvelope(byte[] raw) {
        int rawLen = raw == null ? 0 : raw.length;
        if (raw == null || raw.length == 0) {
            return new EnvelopeInspection(0, false, false,
                    "empty envelope", "{\"rawLen\":0,\"items\":[]}");
        }
        WireReader r = new WireReader(raw, 0, Math.min(raw.length, MAX_BYTES));
        List<String> itemJsons = new ArrayList<>();
        List<String> skippedNames = new ArrayList<>();
        List<String> unknownTop = new ArrayList<>();
        int msgCount = 0;
        boolean hasSkipped = false;
        boolean hasUnsupported = false;

        while (r.nextTag()) {
            int fn = r.fieldNum;
            int wt = r.wireType;
            if (fn == 1 && wt == 2) {
                byte[] item = r.readBytes();
                if (item == null) {
                    break;
                }
                WireReader ir = new WireReader(item, 0, item.length);
                boolean sawOneof = false;
                while (ir.nextTag()) {
                    int ifn = ir.fieldNum;
                    int iwt = ir.wireType;
                    if (ifn == 3 && iwt == 2) {
                        sawOneof = true;
                        byte[] pushBytes = ir.readBytes();
                        if (pushBytes == null) {
                            break;
                        }
                        PushParse p = parsePushItem(pushBytes);
                        msgCount++;
                        if (p.unsupportedType) {
                            hasUnsupported = true;
                        }
                        itemJsons.add(p.json);
                    } else if ((ifn == 1 || ifn == 2 || ifn == 4) && iwt == 2) {
                        sawOneof = true;
                        hasSkipped = true;
                        String variant = ifn == 1 ? "BROADCAST_NOTIFICATION"
                                : (ifn == 2 ? "BROADCAST_PUSH" : "INSTANT_PUSH");
                        skippedNames.add(variant);
                        byte[] vb = ir.readBytes();
                        if (vb == null) {
                            break;
                        }
                        JsonBuf jb = new JsonBuf();
                        jb.put("variant", variant);
                        jb.put("field", ifn);
                        jb.put("len", vb.length);
                        jb.put("preview", previewBytes(vb, 512, 96));
                        itemJsons.add(jb.build());
                    } else {
                        sawOneof = true;
                        hasSkipped = true;
                        String variant = "UNKNOWN_VARIANT_" + ifn;
                        skippedNames.add(variant);
                        if (iwt == 2) {
                            byte[] vb = ir.readBytes();
                            if (vb == null) {
                                break;
                            }
                            JsonBuf jb = new JsonBuf();
                            jb.put("variant", variant);
                            jb.put("field", ifn);
                            jb.put("wireType", iwt);
                            jb.put("len", vb.length);
                            jb.put("preview", previewBytes(vb, 256, 64));
                            itemJsons.add(jb.build());
                        } else {
                            String val = ir.readScalarPreview(iwt);
                            if (ir.error != null) {
                                break;
                            }
                            JsonBuf jb = new JsonBuf();
                            jb.put("variant", variant);
                            jb.put("field", ifn);
                            jb.put("wireType", iwt);
                            jb.put("value", val);
                            itemJsons.add(jb.build());
                        }
                    }
                }
                if (!sawOneof) {
                    JsonBuf jb = new JsonBuf();
                    jb.put("variant", "EMPTY");
                    jb.put("len", item.length);
                    itemJsons.add(jb.build());
                }
            } else {
                unknownTop.add(fn + ":w" + wt);
                r.skip(wt);
            }
        }

        JsonBuf out = new JsonBuf();
        out.put("rawLen", rawLen);
        out.put("messageCount", msgCount);
        out.put("hasSkippedVariants", hasSkipped);
        out.put("hasUnsupportedTypes", hasUnsupported);
        if (!skippedNames.isEmpty()) {
            out.putStringArray("skippedVariants", skippedNames);
        }
        if (!unknownTop.isEmpty()) {
            out.putStringArray("unknownTopFields", unknownTop);
        }
        if (r.truncated || rawLen > MAX_BYTES) {
            out.put("truncated", true);
        }
        if (r.error != null) {
            out.put("wireError", r.error);
        }
        out.putRawArray("items", itemJsons);

        StringBuilder sum = new StringBuilder();
        sum.append("len=").append(rawLen).append(" msgs=").append(msgCount);
        if (hasSkipped) {
            sum.append(" skipped=").append(join(skippedNames, ","));
        }
        if (hasUnsupported) {
            sum.append(" [UNSUPPORTED_TYPE]");
        }
        if (r.error != null) {
            sum.append(" err=").append(r.error);
        }
        return new EnvelopeInspection(msgCount, hasSkipped, hasUnsupported, sum.toString(), out.build());
    }

    private static final class PushParse {
        final boolean unsupportedType;
        final String json;

        PushParse(boolean unsupportedType, String json) {
            this.unsupportedType = unsupportedType;
            this.json = json;
        }
    }

    private static PushParse parsePushItem(byte[] raw) {
        WireReader r = new WireReader(raw, 0, raw.length);
        long sequence = 0L;
        boolean hasSeq = false;
        String messageId = "";
        String taskId = "";
        String type = "";
        int contentLen = 0;
        byte[] contentBytes = null;
        long supportMcsVersion = 0L;
        boolean hasSupportVer = false;
        List<String> unknownFields = new ArrayList<>();

        while (r.nextTag()) {
            int fn = r.fieldNum;
            int wt = r.wireType;
            if (fn == 1 && wt == 0) {
                sequence = r.readVarint();
                hasSeq = true;
            } else if (fn == 2 && wt == 2) {
                byte[] b = r.readBytes();
                if (b == null) break;
                messageId = utf8Safe(b, 256);
            } else if (fn == 3 && wt == 2) {
                byte[] b = r.readBytes();
                if (b == null) break;
                taskId = utf8Safe(b, 256);
            } else if (fn == 4 && wt == 2) {
                byte[] b = r.readBytes();
                if (b == null) break;
                type = utf8Safe(b, 64);
            } else if (fn == 5 && wt == 2) {
                byte[] b = r.readBytes();
                if (b == null) break;
                contentBytes = b;
                contentLen = b.length;
            } else if (fn == 9 && wt == 0) {
                supportMcsVersion = r.readVarint();
                hasSupportVer = true;
            } else {
                unknownFields.add(fn + ":w" + wt);
                r.skip(wt);
            }
        }

        boolean supported = "1".equals(type) || "4".equals(type) || "6".equals(type) || "21".equals(type);
        boolean unsupported = !type.isEmpty() && !supported;

        JsonBuf jb = new JsonBuf();
        jb.put("variant", "PUSH_MESSAGE");
        if (hasSeq) jb.put("sequence", sequence);
        if (!messageId.isEmpty()) jb.put("messageId", messageId);
        if (!taskId.isEmpty()) jb.put("taskId", taskId);
        jb.put("type", type);
        jb.put("unsupportedType", unsupported);
        jb.put("contentLen", contentLen);
        if (hasSupportVer) jb.put("supportMcsVersion", supportMcsVersion);
        if (unsupported && contentBytes != null && contentBytes.length > 0) {
            jb.put("contentPreview", previewBytes(contentBytes, 1024, 128));
        }
        if (!unknownFields.isEmpty()) {
            jb.putStringArray("unknownFields", unknownFields);
        }
        if (r.error != null) {
            jb.put("wireError", r.error);
        }
        return new PushParse(unsupported, jb.build());
    }

    public static DataInspection inspectDataMessage(byte[] raw) {
        int rawLen = raw == null ? 0 : raw.length;
        if (raw == null || raw.length == 0) {
            return new DataInspection("", "", 4, false, false, false, "",
                    "empty data message", "{\"rawLen\":0}");
        }
        WireReader r = new WireReader(raw, 0, Math.min(raw.length, MAX_BYTES));
        String appPackage = "";
        String appId = "";
        String content = "";
        int contentLen = 0;
        String description = "";
        boolean distinctByContent = false;
        String hostPackage = "";
        boolean hasRouting = false;
        int routingLen = 0;
        String routingPreview = "";
        boolean verifyRegId = false;
        String maskedRegId = "";
        int notifyId = 0;
        int messageType = 4;
        String notifCondition = "";
        NotificationInspection nestedNotif = null;
        int nestedNotifLen = 0;
        boolean hasSpecial22 = false;
        int special22Len = 0;
        String special22Preview = "";
        boolean hasSpecial23 = false;
        int special23Len = 0;
        String special23Preview = "";
        long keepAliveTtl = 0L;
        boolean hasKeepAlive = false;
        List<String> unknownFields = new ArrayList<>();

        while (r.nextTag()) {
            int fn = r.fieldNum;
            int wt = r.wireType;
            switch (fn) {
                case 1:
                    if (wt == 2) appPackage = utf8Safe(r.readBytes(), 256);
                    else r.skip(wt);
                    break;
                case 2:
                    if (wt == 2) appId = utf8Safe(r.readBytes(), 256);
                    else r.skip(wt);
                    break;
                case 3:
                    if (wt == 2) {
                        byte[] b = r.readBytes();
                        if (b != null) {
                            contentLen = b.length;
                            content = utf8Safe(b, 16384);
                        }
                    } else r.skip(wt);
                    break;
                case 4:
                    if (wt == 2) description = utf8Safe(r.readBytes(), 512);
                    else r.skip(wt);
                    break;
                case 8:
                    if (wt == 0) distinctByContent = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 13:
                    if (wt == 2) hostPackage = utf8Safe(r.readBytes(), 256);
                    else r.skip(wt);
                    break;
                case 15:
                    if (wt == 2) {
                        byte[] b = r.readBytes();
                        if (b != null && b.length > 0) {
                            hasRouting = true;
                            routingLen = b.length;
                            routingPreview = previewBytes(b, 512, 96);
                        }
                    } else r.skip(wt);
                    break;
                case 16:
                    if (wt == 0) verifyRegId = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 17:
                    if (wt == 2) {
                        maskedRegId = maskRegId(utf8Safe(r.readBytes(), 8192));
                    } else r.skip(wt);
                    break;
                case 18:
                    if (wt == 0) notifyId = (int) r.readVarint();
                    else r.skip(wt);
                    break;
                case 19:
                    if (wt == 0) messageType = (int) r.readVarint();
                    else r.skip(wt);
                    break;
                case 20:
                    if (wt == 2) notifCondition = utf8Safe(r.readBytes(), 1024);
                    else r.skip(wt);
                    break;
                case 21:
                    if (wt == 2) {
                        byte[] nb = r.readBytes();
                        if (nb != null) {
                            nestedNotifLen = nb.length;
                            nestedNotif = inspectNotificationMessage(nb);
                        }
                    } else r.skip(wt);
                    break;
                case 22:
                    if (wt == 2) {
                        byte[] b = r.readBytes();
                        if (b != null) {
                            hasSpecial22 = true;
                            special22Len = b.length;
                            special22Preview = previewBytes(b, 1024, 128);
                        }
                    } else {
                        unknownFields.add(fn + ":w" + wt);
                        r.skip(wt);
                    }
                    break;
                case 23:
                    if (wt == 2) {
                        byte[] b = r.readBytes();
                        if (b != null) {
                            hasSpecial23 = true;
                            special23Len = b.length;
                            special23Preview = previewBytes(b, 1024, 128);
                        }
                    } else {
                        unknownFields.add(fn + ":w" + wt);
                        r.skip(wt);
                    }
                    break;
                case 24:
                    if (wt == 0) {
                        keepAliveTtl = r.readVarint();
                        hasKeepAlive = true;
                    } else r.skip(wt);
                    break;
                default:
                    unknownFields.add(fn + ":w" + wt);
                    r.skip(wt);
                    break;
            }
        }

        String targetPkg = !hostPackage.isEmpty() ? hostPackage : appPackage;
        String proto = classifyFluidCloud(targetPkg, content);
        boolean isFluidHit = !proto.isEmpty()
                || SCENESERVICE_PKG.equals(targetPkg)
                || UMS_PKG.equals(targetPkg)
                || (nestedNotif != null && nestedNotif.isFluidCloudHit);
        if (proto.isEmpty() && nestedNotif != null && !nestedNotif.fluidCloudProtocol.isEmpty()) {
            proto = nestedNotif.fluidCloudProtocol;
        }
        boolean hasSpecial = hasSpecial22 || hasSpecial23;

        JsonBuf jb = new JsonBuf();
        jb.put("rawLen", rawLen);
        jb.put("targetPackage", targetPkg);
        jb.put("appPackage", appPackage);
        if (!hostPackage.isEmpty()) jb.put("hostPackage", hostPackage);
        if (!appId.isEmpty()) jb.put("appId", appId);
        if (!description.isEmpty()) jb.put("description", description);
        jb.put("messageType", messageType);
        jb.put("notifyId", notifyId);
        jb.put("distinctByContent", distinctByContent);
        jb.put("verifyRegistrationId", verifyRegId);
        if (!maskedRegId.isEmpty()) jb.put("registrationIdMasked", maskedRegId);
        jb.put("contentLen", contentLen);
        if (!content.isEmpty()) jb.put("content", content);
        if (!notifCondition.isEmpty()) jb.put("notificationCondition", notifCondition);
        if (hasRouting) {
            jb.put("hasRouting", true);
            jb.put("routingLen", routingLen);
            jb.put("routingPreview", routingPreview);
        }
        if (hasSpecial22) {
            jb.put("specialPayload22Len", special22Len);
            jb.put("specialPayload22Preview", special22Preview);
        }
        if (hasSpecial23) {
            jb.put("specialPayload23Len", special23Len);
            jb.put("specialPayload23Preview", special23Preview);
        }
        if (hasKeepAlive) jb.put("keepAliveTtl", keepAliveTtl);
        if (nestedNotif != null) {
            jb.put("nestedNotificationLen", nestedNotifLen);
            jb.putRaw("nestedNotification", nestedNotif.json);
        }
        jb.put("isFluidCloudHit", isFluidHit);
        if (!proto.isEmpty()) jb.put("fluidCloudProtocol", proto);
        if (!unknownFields.isEmpty()) jb.putStringArray("unknownFields", unknownFields);
        if (r.truncated || rawLen > MAX_BYTES) jb.put("truncated", true);
        if (r.error != null) jb.put("wireError", r.error);

        StringBuilder sum = new StringBuilder();
        sum.append("target=").append(targetPkg.isEmpty() ? "?" : targetPkg)
                .append(" msgType=").append(messageType)
                .append(" contentLen=").append(contentLen);
        if (!proto.isEmpty()) sum.append(" [FLUID:").append(proto).append(']');
        if (hasSpecial22) sum.append(" [f22:").append(special22Len).append("B]");
        if (hasSpecial23) sum.append(" [f23:").append(special23Len).append("B]");
        if (hasRouting) sum.append(" [f15_routing:").append(routingLen).append("B]");
        if (!maskedRegId.isEmpty()) sum.append(" regId=").append(maskedRegId);

        return new DataInspection(targetPkg, maskedRegId, messageType, hasSpecial, hasRouting,
                isFluidHit, proto, sum.toString(), jb.build());
    }

    public static NotificationInspection inspectNotificationMessage(byte[] raw) {
        int rawLen = raw == null ? 0 : raw.length;
        if (raw == null || raw.length == 0) {
            return new NotificationInspection("", "", "", "", false, false, "",
                    "empty notification", "{\"rawLen\":0}");
        }
        WireReader r = new WireReader(raw, 0, Math.min(raw.length, MAX_BYTES));
        String appPackage = "";
        String appId = "";
        String title = "";
        String content = "";
        int clickActionType = 0;
        String clickActionActivity = "";
        String clickActionUrl = "";
        String actionParameters = "";
        String logoUrl = "";
        boolean distinctByContent = false;
        String hostPackage = "";
        String channelId = "";
        boolean hasRouting = false;
        int routingLen = 0;
        String routingPreview = "";
        boolean verifyRegId = false;
        String maskedRegId = "";
        int notifyId = 0;
        boolean appNotifVerify = false;
        String firstClassify = "";
        String secondClassify = "";
        int optionLen = 0;
        String optionIconUrl = "";
        String optionImageTypes = "";
        boolean isCommercial = false;
        String classifyChannelId = "";
        boolean filterMessagesContent = false;
        String serviceChannelId = "";
        List<String> unknownFields = new ArrayList<>();

        while (r.nextTag()) {
            int fn = r.fieldNum;
            int wt = r.wireType;
            switch (fn) {
                case 1:
                    if (wt == 2) appPackage = utf8Safe(r.readBytes(), 256);
                    else r.skip(wt);
                    break;
                case 2:
                    if (wt == 2) appId = utf8Safe(r.readBytes(), 256);
                    else r.skip(wt);
                    break;
                case 3:
                    if (wt == 2) title = utf8Safe(r.readBytes(), 512);
                    else r.skip(wt);
                    break;
                case 4:
                    if (wt == 2) content = utf8Safe(r.readBytes(), 4096);
                    else r.skip(wt);
                    break;
                case 6:
                    if (wt == 0) clickActionType = (int) r.readVarint();
                    else r.skip(wt);
                    break;
                case 7:
                    if (wt == 2) clickActionActivity = utf8Safe(r.readBytes(), 512);
                    else r.skip(wt);
                    break;
                case 8:
                    if (wt == 2) clickActionUrl = utf8Safe(r.readBytes(), 1024);
                    else r.skip(wt);
                    break;
                case 9:
                    if (wt == 2) actionParameters = utf8Safe(r.readBytes(), 4096);
                    else r.skip(wt);
                    break;
                case 14:
                    if (wt == 2) logoUrl = utf8Safe(r.readBytes(), 512);
                    else r.skip(wt);
                    break;
                case 19:
                    if (wt == 0) distinctByContent = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 24:
                    if (wt == 2) hostPackage = utf8Safe(r.readBytes(), 256);
                    else r.skip(wt);
                    break;
                case 30:
                    if (wt == 2) channelId = utf8Safe(r.readBytes(), 128);
                    else r.skip(wt);
                    break;
                case 39:
                    if (wt == 2) {
                        byte[] b = r.readBytes();
                        if (b != null && b.length > 0) {
                            hasRouting = true;
                            routingLen = b.length;
                            routingPreview = previewBytes(b, 512, 96);
                        }
                    } else r.skip(wt);
                    break;
                case 40:
                    if (wt == 0) verifyRegId = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 41:
                    if (wt == 2) maskedRegId = maskRegId(utf8Safe(r.readBytes(), 8192));
                    else r.skip(wt);
                    break;
                case 42:
                    if (wt == 0) notifyId = (int) r.readVarint();
                    else r.skip(wt);
                    break;
                case 49:
                    if (wt == 0) appNotifVerify = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 63:
                    if (wt == 2) firstClassify = utf8Safe(r.readBytes(), 128);
                    else r.skip(wt);
                    break;
                case 64:
                    if (wt == 2) secondClassify = utf8Safe(r.readBytes(), 128);
                    else r.skip(wt);
                    break;
                case 65:
                    if (wt == 2) {
                        byte[] ob = r.readBytes();
                        if (ob != null) {
                            optionLen = ob.length;
                            WireReader or = new WireReader(ob, 0, ob.length);
                            while (or.nextTag()) {
                                if (or.fieldNum == 1 && or.wireType == 2) {
                                    optionIconUrl = utf8Safe(or.readBytes(), 512);
                                } else if (or.fieldNum == 18 && or.wireType == 2) {
                                    optionImageTypes = utf8Safe(or.readBytes(), 256);
                                } else {
                                    or.skip(or.wireType);
                                }
                            }
                        }
                    } else r.skip(wt);
                    break;
                case 67:
                    if (wt == 0) isCommercial = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 72:
                    if (wt == 2) classifyChannelId = utf8Safe(r.readBytes(), 128);
                    else r.skip(wt);
                    break;
                case 74:
                    if (wt == 0) filterMessagesContent = r.readVarint() != 0L;
                    else r.skip(wt);
                    break;
                case 79:
                    if (wt == 2) serviceChannelId = utf8Safe(r.readBytes(), 128);
                    else r.skip(wt);
                    break;
                default:
                    unknownFields.add(fn + ":w" + wt);
                    r.skip(wt);
                    break;
            }
        }

        String targetPkg = !hostPackage.isEmpty() ? hostPackage : appPackage;
        String proto = classifyFluidCloud(targetPkg, actionParameters);
        if (proto.isEmpty()) {
            proto = classifyFluidCloud(targetPkg, content);
        }
        boolean isFluidHit = !proto.isEmpty()
                || SCENESERVICE_PKG.equals(targetPkg)
                || UMS_PKG.equals(targetPkg);

        JsonBuf jb = new JsonBuf();
        jb.put("rawLen", rawLen);
        jb.put("targetPackage", targetPkg);
        jb.put("appPackage", appPackage);
        if (!hostPackage.isEmpty()) jb.put("hostPackage", hostPackage);
        if (!appId.isEmpty()) jb.put("appId", appId);
        if (!title.isEmpty()) jb.put("title", title);
        if (!content.isEmpty()) jb.put("content", content);
        jb.put("clickActionType", clickActionType);
        if (!clickActionActivity.isEmpty()) jb.put("clickActionActivity", clickActionActivity);
        if (!clickActionUrl.isEmpty()) jb.put("clickActionUrl", clickActionUrl);
        if (!actionParameters.isEmpty()) jb.put("actionParameters", actionParameters);
        if (!logoUrl.isEmpty()) jb.put("logoUrl", logoUrl);
        jb.put("distinctByContent", distinctByContent);
        if (!channelId.isEmpty()) jb.put("channelId", channelId);
        if (!classifyChannelId.isEmpty()) jb.put("classifyChannelId", classifyChannelId);
        if (!serviceChannelId.isEmpty()) jb.put("serviceChannelId", serviceChannelId);
        if (!firstClassify.isEmpty()) jb.put("firstClassify", firstClassify);
        if (!secondClassify.isEmpty()) jb.put("secondClassify", secondClassify);
        jb.put("notifyId", notifyId);
        jb.put("verifyRegistrationId", verifyRegId);
        if (!maskedRegId.isEmpty()) jb.put("registrationIdMasked", maskedRegId);
        jb.put("appNotificationVerify", appNotifVerify);
        jb.put("isCommercial", isCommercial);
        jb.put("filterMessagesContent", filterMessagesContent);
        if (optionLen > 0) {
            jb.put("optionLen", optionLen);
            if (!optionIconUrl.isEmpty()) jb.put("optionIconUrl", optionIconUrl);
            if (!optionImageTypes.isEmpty()) jb.put("optionImageTypes", optionImageTypes);
        }
        if (hasRouting) {
            jb.put("hasRouting", true);
            jb.put("routingLen", routingLen);
            jb.put("routingPreview", routingPreview);
        }
        jb.put("isFluidCloudHit", isFluidHit);
        if (!proto.isEmpty()) jb.put("fluidCloudProtocol", proto);
        if (!unknownFields.isEmpty()) jb.putStringArray("unknownFields", unknownFields);
        if (r.truncated || rawLen > MAX_BYTES) jb.put("truncated", true);
        if (r.error != null) jb.put("wireError", r.error);

        StringBuilder sum = new StringBuilder();
        sum.append("target=").append(targetPkg.isEmpty() ? "?" : targetPkg);
        if (!channelId.isEmpty()) sum.append(" ch=").append(channelId);
        if (!firstClassify.isEmpty()) sum.append(" cls=").append(firstClassify);
        if (!title.isEmpty()) sum.append(" title=").append(title.length() > 24 ? title.substring(0, 24) + "…" : title);
        if (!proto.isEmpty()) sum.append(" [FLUID:").append(proto).append(']');
        if (hasRouting) sum.append(" [f39_routing:").append(routingLen).append("B]");
        if (!maskedRegId.isEmpty()) sum.append(" regId=").append(maskedRegId);

        return new NotificationInspection(targetPkg, channelId, firstClassify, maskedRegId,
                hasRouting, isFluidHit, proto, sum.toString(), jb.build());
    }

    private static final class WireReader {
        private final byte[] buf;
        private int pos;
        private final int end;
        private int fields;
        int fieldNum;
        int wireType;
        boolean truncated;
        String error;

        WireReader(byte[] buf, int start, int end) {
            this.buf = buf;
            this.pos = start;
            this.end = end;
        }

        boolean nextTag() {
            if (error != null || pos >= end) {
                return false;
            }
            if (fields >= MAX_FIELDS) {
                truncated = true;
                return false;
            }
            long tag = readVarint();
            if (error != null) {
                return false;
            }
            if (tag <= 0L) {
                error = "INVALID_TAG";
                return false;
            }
            fieldNum = (int) (tag >>> 3);
            wireType = (int) (tag & 7L);
            if (fieldNum <= 0) {
                error = "INVALID_FIELD_NUM";
                return false;
            }
            fields++;
            return true;
        }

        long readVarint() {
            long result = 0L;
            int shift = 0;
            while (shift < 64) {
                if (pos >= end) {
                    error = "TRUNCATED_VARINT";
                    return 0L;
                }
                int b = buf[pos++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            error = "VARINT_OVERFLOW";
            return 0L;
        }

        byte[] readBytes() {
            long lenLong = readVarint();
            if (error != null) {
                return null;
            }
            if (lenLong < 0L || lenLong > (long) (end - pos)) {
                error = "TRUNCATED_BYTES";
                return null;
            }
            int len = (int) lenLong;
            byte[] out = new byte[len];
            System.arraycopy(buf, pos, out, 0, len);
            pos += len;
            return out;
        }

        String readScalarPreview(int wt) {
            if (wt == 0) {
                return String.valueOf(readVarint());
            }
            if (wt == 1) {
                if (end - pos < 8) {
                    error = "TRUNCATED_FIXED64";
                    return "";
                }
                long v = 0L;
                for (int i = 0; i < 8; i++) {
                    v |= ((long) (buf[pos + i] & 0xFF)) << (i * 8);
                }
                pos += 8;
                return "0x" + Long.toHexString(v);
            }
            if (wt == 5) {
                if (end - pos < 4) {
                    error = "TRUNCATED_FIXED32";
                    return "";
                }
                int v = 0;
                for (int i = 0; i < 4; i++) {
                    v |= (buf[pos + i] & 0xFF) << (i * 8);
                }
                pos += 4;
                return "0x" + Integer.toHexString(v);
            }
            error = "UNSUPPORTED_WIRE_" + wt;
            return "";
        }

        void skip(int wt) {
            if (error != null) {
                return;
            }
            if (wt == 0) {
                readVarint();
            } else if (wt == 1) {
                if (end - pos < 8) {
                    error = "TRUNCATED_FIXED64";
                } else {
                    pos += 8;
                }
            } else if (wt == 2) {
                long lenLong = readVarint();
                if (error != null) {
                    return;
                }
                if (lenLong < 0L || lenLong > (long) (end - pos)) {
                    error = "TRUNCATED_SKIP";
                    return;
                }
                pos += (int) lenLong;
            } else if (wt == 5) {
                if (end - pos < 4) {
                    error = "TRUNCATED_FIXED32";
                } else {
                    pos += 4;
                }
            } else {
                error = "UNSUPPORTED_WIRE_" + wt;
            }
        }
    }

    private static final class JsonBuf {
        private final StringBuilder sb = new StringBuilder("{");
        private boolean first = true;

        private void sep(String key) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            appendQuoted(sb, key);
            sb.append(':');
        }

        void put(String key, String value) {
            sep(key);
            if (value == null) {
                sb.append("null");
            } else {
                appendQuoted(sb, value);
            }
        }

        void put(String key, long value) {
            sep(key);
            sb.append(value);
        }

        void put(String key, int value) {
            sep(key);
            sb.append(value);
        }

        void put(String key, boolean value) {
            sep(key);
            sb.append(value ? "true" : "false");
        }

        void putRaw(String key, String rawJson) {
            sep(key);
            sb.append(rawJson == null || rawJson.isEmpty() ? "null" : rawJson);
        }

        void putStringArray(String key, List<String> items) {
            sep(key);
            sb.append('[');
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(',');
                appendQuoted(sb, items.get(i));
            }
            sb.append(']');
        }

        void putRawArray(String key, List<String> rawItems) {
            sep(key);
            sb.append('[');
            for (int i = 0; i < rawItems.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(rawItems.get(i));
            }
            sb.append(']');
        }

        String build() {
            return sb.append('}').toString();
        }
    }

    private static void appendQuoted(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append("\\u00");
                        sb.append(HEX[(c >>> 4) & 0x0F]);
                        sb.append(HEX[c & 0x0F]);
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
