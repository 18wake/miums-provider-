package dev.miums.verifier.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import dev.miums.verifier.feed.FeedEnvelope;
import dev.miums.verifier.feed.FeedManager;
import dev.miums.verifier.feed.FeedProtocolV1;
import dev.miums.verifier.feed.FeedSessionRegistry;
import dev.miums.verifier.model.RegistryStore;
import dev.miums.verifier.model.VerifierConfig;
import dev.miums.verifier.provider.ControlProvider;
import dev.miums.verifier.provider.ExportProvider;
import dev.miums.verifier.provider.IntelligentIntentProvider;
import dev.miums.verifier.provider.SharedDataCentreProvider;

/**
 * Pure Android SDK manager UI for standalone MiUmsVerifier.
 * Zero AndroidX dependencies, clean Material-like card layout.
 */
public final class MainActivity extends Activity implements RegistryStore.Listener, FeedManager.Listener {

    private static final int COLOR_BG = Color.parseColor("#F3F5F9");
    private static final int COLOR_CARD = Color.WHITE;
    private static final int COLOR_PRIMARY = Color.parseColor("#1565C0");
    private static final int COLOR_PRIMARY_DARK = Color.parseColor("#0D47A1");
    private static final int COLOR_TEXT = Color.parseColor("#1F2937");
    private static final int COLOR_SUB = Color.parseColor("#6B7280");
    private static final int COLOR_OK = Color.parseColor("#0F766E");
    private static final int COLOR_OK_BG = Color.parseColor("#CCFBF1");
    private static final int COLOR_WARN = Color.parseColor("#B45309");
    private static final int COLOR_WARN_BG = Color.parseColor("#FEF3C7");
    private static final int COLOR_ERR = Color.parseColor("#B91C1C");
    private static final int COLOR_ERR_BG = Color.parseColor("#FEE2E2");
    private static final int COLOR_INFO = Color.parseColor("#1D4ED8");
    private static final int COLOR_INFO_BG = Color.parseColor("#DBEAFE");
    private static final int COLOR_CH5 = Color.parseColor("#4338CA");
    private static final int COLOR_CH5_BG = Color.parseColor("#E0E7FF");
    private static final int COLOR_CH6 = Color.parseColor("#0284C7");
    private static final int COLOR_CH6_BG = Color.parseColor("#E0F2FE");
    private static final int COLOR_CH6_FOCUS = Color.parseColor("#047857");
    private static final int COLOR_CH6_FOCUS_BG = Color.parseColor("#D1FAE5");
    private static final int COLOR_FLUID = Color.parseColor("#7E22CE");
    private static final int COLOR_FLUID_BG = Color.parseColor("#F3E8FF");
    private static final int COLOR_SKIP = Color.parseColor("#C2410C");
    private static final int COLOR_SKIP_BG = Color.parseColor("#FFEDD5");
    private static final int COLOR_DIVIDER = Color.parseColor("#E5E7EB");

    private static final String FILTER_ALL = "ALL";
    private static final String FILTER_CH2 = RegistryStore.CH2_INTENT;
    private static final String FILTER_CH4 = RegistryStore.CH4_SHARED;
    private static final String FILTER_CH5 = RegistryStore.CH5_OPUSH;
    private static final String FILTER_CH6 = RegistryStore.CH6_MIPUSH;
    private static final String FILTER_HOOK = RegistryStore.CH_HOOK;

    private final SimpleDateFormat mTimeFmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private RegistryStore mStore;
    private FeedManager mFeed;
    private String mFilter = FILTER_ALL;

    private TextView mEnvAmapText;
    private TextView mEnvTmapText;
    private TextView mEnvOpushText;
    private TextView mEnvMipushText;
    private TextView mEnvFocusProtoText;
    private TextView mEnvCh2Text;
    private TextView mEnvCh4Text;
    private TextView mEnvFeedText;
    private TextView mEnvAmapHookText;
    private TextView mEnvTmapHookText;
    private TextView mEnvOpushHookText;
    private TextView mEnvMipushHookText;
    private LinearLayout mAppsContainer;
    private LinearLayout mFeedSessionsContainer;
    private TextView mFeedCountText;
    private LinearLayout mEventsContainer;
    private TextView mModeHintText;
    private TextView mEventsCountText;
    private final List<TextView> mFilterTabs = new ArrayList<>();
    private final List<String> mFilterKeys = new ArrayList<>();
    private String mLastAmapTargetsJson = "{}";
    private String mLastAmapDexKitStatus = "NOT_RUN";
    private String mLastTmapTargetsJson = "{}";
    private String mLastTmapDexKitStatus = "NOT_RUN";
    private String mLastOpushTargetsJson = "{}";
    private String mLastOpushDexKitStatus = "NOT_RUN";
    private String mLastMipushTargetsJson = "{}";
    private String mLastMipushDexKitStatus = "NOT_RUN";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mStore = RegistryStore.get(this);
        mFeed = FeedManager.get(this);
        getWindow().setStatusBarColor(COLOR_PRIMARY_DARK);
        setContentView(buildContentView());
        renderAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mStore.addListener(this);
        mFeed.addListener(this);
        renderAll();
    }

    @Override
    protected void onPause() {
        mStore.removeListener(this);
        mFeed.removeListener(this);
        super.onPause();
    }

    @Override
    public void onRegistryChanged() {
        renderAll();
    }

    @Override
    public void onFeedChanged() {
        renderAll();
    }

    private View buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        // Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(COLOR_PRIMARY);
        header.setPadding(dp(16), dp(16), dp(16), dp(14));

        TextView title = new TextView(this);
        title.setText("MiUMS 注册与回调验证器");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);

        TextView sub = new TextView(this);
        sub.setText("v0.3.1 · 独立提供方 · 地图(CH2/CH4) · OPush(CH5) · MiPush(CH6) · Feed协议v1");
        sub.setTextColor(Color.parseColor("#DBEAFE"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setPadding(0, dp(3), 0, 0);
        header.addView(sub);

        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(12), dp(12), dp(24));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 1. Environment & Authority Ownership Card
        content.addView(buildEnvCard());

        // 2. Standardized Feed v1 Queue Card
        content.addView(buildFeedSessionsCard());

        // 3. App Registration Detector Card
        content.addView(buildAppsCard());

        // 4. Dual-Mode LSPosed Control Card
        content.addView(buildHooksCard());

        // 5. Action Bar
        content.addView(buildActionsCard());

        // 6. Live Callback Stream
        content.addView(buildEventsCard());

        return root;
    }

    private View buildEnvCard() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("环境与通道归属"));

        mEnvAmapText = makeInfoRow();
        mEnvTmapText = makeInfoRow();
        mEnvOpushText = makeInfoRow();
        mEnvMipushText = makeInfoRow();
        mEnvFocusProtoText = makeInfoRow();
        mEnvCh2Text = makeInfoRow();
        mEnvCh4Text = makeInfoRow();
        mEnvFeedText = makeInfoRow();
        mEnvAmapHookText = makeInfoRow();
        mEnvAmapHookText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDexKitDialog("高德 DexKit 目标匹配详情", mLastAmapDexKitStatus, mLastAmapTargetsJson);
            }
        });
        mEnvTmapHookText = makeInfoRow();
        mEnvTmapHookText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDexKitDialog("腾讯地图 DexKit 目标匹配详情", mLastTmapDexKitStatus, mLastTmapTargetsJson);
            }
        });
        mEnvOpushHookText = makeInfoRow();
        mEnvOpushHookText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDexKitDialog("OPush DexKit 目标匹配详情", mLastOpushDexKitStatus, mLastOpushTargetsJson);
            }
        });
        mEnvMipushHookText = makeInfoRow();
        mEnvMipushHookText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDexKitDialog("MiPush DexKit 目标匹配详情", mLastMipushDexKitStatus, mLastMipushTargetsJson);
            }
        });

        card.addView(mEnvAmapText);
        card.addView(mEnvTmapText);
        card.addView(mEnvOpushText);
        card.addView(mEnvMipushText);
        card.addView(mEnvFocusProtoText);
        card.addView(mEnvCh2Text);
        card.addView(mEnvCh4Text);
        card.addView(mEnvFeedText);
        card.addView(mEnvAmapHookText);
        card.addView(mEnvTmapHookText);
        card.addView(mEnvOpushHookText);
        card.addView(mEnvMipushHookText);
        return card;
    }

    private View buildFeedSessionsCard() {
        LinearLayout card = makeCard();
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = makeCardTitle("标准化卡片队列 (Feed v1)");
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mFeedCountText = new TextView(this);
        mFeedCountText.setTextColor(COLOR_SUB);
        mFeedCountText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        head.addView(mFeedCountText);
        card.addView(head);

        TextView hint = new TextView(this);
        hint.setText("导出端口: " + FeedProtocolV1.URI_BASE + "（点击条目查看标准 JSON）");
        hint.setTextColor(COLOR_SUB);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setPadding(0, 0, 0, dp(6));
        card.addView(hint);

        mFeedSessionsContainer = new LinearLayout(this);
        mFeedSessionsContainer.setOrientation(LinearLayout.VERTICAL);
        card.addView(mFeedSessionsContainer);
        return card;
    }

    private View buildAppsCard() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("应用注册状态检测"));
        mAppsContainer = new LinearLayout(this);
        mAppsContainer.setOrientation(LinearLayout.VERTICAL);
        card.addView(mAppsContainer);
        return card;
    }

    private View buildHooksCard() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("双模 LSPosed 控制（默认零 Hook）"));

        mModeHintText = new TextView(this);
        mModeHintText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mModeHintText.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.addView(mModeHintText, lp);

        VerifierConfig cfg = VerifierConfig.load(this);
        card.addView(makeSectionLabel("高德地图 (" + RegistryStore.AMAP_PKG + ")"));
        card.addView(makeSwitchRow("观测高德内部调度（Observe-Only）",
                "记录 NativesModuleWearable 与 OPPO *isSupport 调用轨迹",
                VerifierConfig.KEY_HOOK_OBSERVE, cfg.hookObserve));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("放行驾车 (111) & 红绿灯 (112) 门控",
                "绕过品牌限制与 DriveLiveView / external_traffic_light 云控",
                VerifierConfig.KEY_UNLOCK_DRIVE_TRAFFIC, cfg.unlockDriveTraffic));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("放行步骑行 (101/102) & 打车 (202) 云控",
                "强制 foot_ride_config.oppo_foot_ride=1 与 oppo_taxi_process.switch=1",
                VerifierConfig.KEY_UNLOCK_FOOT_RIDE_TAXI, cfg.unlockFootRideTaxi));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("实验性: AJX os.brand = \"OPPO\"",
                "仅在测试通用模板 (10200) 时按需开启，避免影响其他界面",
                VerifierConfig.KEY_UNLOCK_AJX_BRAND, cfg.unlockAjxBrand));

        card.addView(makeDivider());
        card.addView(makeSectionLabel("腾讯地图 (" + RegistryStore.TMAP_PKG + ")"));
        card.addView(makeSwitchRow("观测腾讯地图流体云调度（Observe-Only）",
                "记录策略工厂、Apollo 白名单、前后台/PiP 状态与 deleteEntity",
                VerifierConfig.KEY_TMAP_OBSERVE, cfg.tmapObserve));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("强制切换 OppoStrategy（CH2 本地通道）",
                "通过 DexKit 在策略工厂直接返回 OppoStrategy，不伪造全局品牌",
                VerifierConfig.KEY_TMAP_FORCE_OPPO, cfg.tmapForceOppo));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("放行腾讯 Apollo 品牌白名单门控",
                "仅当 Apollo 未放行当前设备品牌时开启（驾车 & 巡航均返回 true）",
                VerifierConfig.KEY_TMAP_UNLOCK_APOLLO, cfg.tmapUnlockApollo));

        card.addView(makeDivider());
        card.addView(makeSectionLabel("OPush (" + RegistryStore.OPUSH_PKG + ")"));
        card.addView(makeSwitchRow("观测 OPush 全链路（CH5 只读，不改行为）",
                "记录三方注册回调、全通道 PUBLISH 帧、信封/透传/通知解码、field 22/23 与跳过/拒绝原因",
                VerifierConfig.KEY_OPUSH_OBSERVE, cfg.opushObserve));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("实验性: 试解非 1 通道 PUBLISH 帧（仅内存密钥）",
                "仅在内存中使用会话密钥只读探测 channelId≠1 帧，严禁输出或落盘密钥",
                VerifierConfig.KEY_OPUSH_DECRYPT_NON_CH1, cfg.opushDecryptNonCh1));

        card.addView(makeDivider());
        card.addView(makeSectionLabel("MiPush 超级岛桥接 (CH6 · " + RegistryStore.MIPUSH_PKG + " & 三方应用)"));
        card.addView(makeSwitchRow("观测 MiPush 超级岛与注册（CH6 只读）",
                "抓取开源 MiPushFramework 的 miui.focus.param/pics、订单 ID 映射、取消与注册结果（regId 脱敏）",
                VerifierConfig.KEY_MIPUSH_OBSERVE, cfg.mipushObserve));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("在非 MIUI 保留原始 miui.focus.* extras",
                "通过 DexKit 仅将 Plan.attachMiuiFocusExtras 改为 true（Fail-Closed 校验），保留原始超级岛 JSON 与图片供 OHealthBridge 使用",
                VerifierConfig.KEY_MIPUSH_PRESERVE_FOCUS, cfg.mipushPreserveFocus));
        card.addView(makeDivider());
        card.addView(makeSwitchRow("虚拟 HyperOS 超级岛能力探测（三方应用）",
                "仅在原生缺失/为 0 时返回 notification_focus_protocol=3 与 canShowFocus=true，并只读观测本地焦点通知（需在 LSPosed 勾选目标应用）",
                VerifierConfig.KEY_MIPUSH_SPOOF_FOCUS_CAP, cfg.mipushSpoofFocusCap));

        return card;
    }

    private View makeSwitchRow(String title, String desc, final String key, boolean initial) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(COLOR_TEXT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        texts.addView(tvTitle);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(desc);
        tvDesc.setTextColor(COLOR_SUB);
        tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvDesc.setPadding(0, dp(2), dp(8), 0);
        texts.addView(tvDesc);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                VerifierConfig.setFlag(MainActivity.this, key, isChecked);
                updateModeBanner();
                Toast.makeText(MainActivity.this,
                        isChecked ? "已开启，若此前为零 Hook 待机请强停并重启对应目标应用" : "已关闭（运行中约 2 秒内生效）",
                        Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(sw);
        return row;
    }

    private View buildActionsCard() {
        LinearLayout card = makeCard();
        card.addView(makeCardTitle("快捷操作"));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(makeActionBtn("通道自检", COLOR_PRIMARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSelfTest();
            }
        }), btnLp(true));
        row1.addView(makeActionBtn("强停高德", Color.parseColor("#D97706"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                forceStopApp(RegistryStore.AMAP_PKG, "高德地图");
            }
        }), btnLp(true));
        row1.addView(makeActionBtn("启动高德", COLOR_OK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchApp(RegistryStore.AMAP_PKG, "高德地图");
            }
        }), btnLp(false));
        card.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(8);
        row2.addView(makeActionBtn("强停腾讯", Color.parseColor("#D97706"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                forceStopApp(RegistryStore.TMAP_PKG, "腾讯地图");
            }
        }), btnLp(true));
        row2.addView(makeActionBtn("启动腾讯", COLOR_OK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchApp(RegistryStore.TMAP_PKG, "腾讯地图");
            }
        }), btnLp(false));
        card.addView(row2, r2lp);

        LinearLayout rowOpush = new LinearLayout(this);
        rowOpush.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rOpushLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rOpushLp.topMargin = dp(8);
        rowOpush.addView(makeActionBtn("强停 OPush", Color.parseColor("#D97706"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                forceStopApp(RegistryStore.OPUSH_PKG, "OPush");
            }
        }), btnLp(true));
        rowOpush.addView(makeActionBtn("启动 OPush", COLOR_CH5, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchApp(RegistryStore.OPUSH_PKG, "OPush");
            }
        }), btnLp(false));
        card.addView(rowOpush, rOpushLp);

        LinearLayout rowMipush = new LinearLayout(this);
        rowMipush.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rMipushLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rMipushLp.topMargin = dp(8);
        rowMipush.addView(makeActionBtn("强停 MiPush", Color.parseColor("#D97706"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                forceStopApp(RegistryStore.MIPUSH_PKG, "MiPush");
            }
        }), btnLp(true));
        rowMipush.addView(makeActionBtn("启动 MiPush", COLOR_CH6, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchApp(RegistryStore.MIPUSH_PKG, "MiPush");
            }
        }), btnLp(false));
        card.addView(rowMipush, rMipushLp);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r3lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3lp.topMargin = dp(8);
        row3.addView(makeActionBtn("导出 MD", Color.parseColor("#4B5563"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportMarkdownReport();
            }
        }), btnLp(true));
        row3.addView(makeActionBtn("清空记录", COLOR_ERR, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("清空记录")
                        .setMessage("「仅清事件流」会保留已注册应用状态与 Feed 队列；「全部重置」会同时清空应用列表、Feed 队列与资产缓存。")
                        .setPositiveButton("仅清事件流", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                mStore.clearEventsOnly();
                                Toast.makeText(MainActivity.this, "已清空事件流（已保留应用注册与 Feed 队列）", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNeutralButton("全部重置", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                mStore.clearAll();
                                mFeed.clearAll();
                                Toast.makeText(MainActivity.this, "已清空记录、应用列表与 Feed 队列", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        }), btnLp(false));
        card.addView(row3, r3lp);

        return card;
    }

    private View buildEventsCard() {
        LinearLayout card = makeCard();

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = makeCardTitle("实时回调与轨迹流");
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mEventsCountText = new TextView(this);
        mEventsCountText.setTextColor(COLOR_SUB);
        mEventsCountText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        head.addView(mEventsCountText);
        card.addView(head);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.bottomMargin = dp(8);
        addFilterTab(tabs, "全部", FILTER_ALL, true);
        addFilterTab(tabs, "CH2", FILTER_CH2, true);
        addFilterTab(tabs, "CH4", FILTER_CH4, true);
        addFilterTab(tabs, "CH5", FILTER_CH5, true);
        addFilterTab(tabs, "CH6", FILTER_CH6, true);
        addFilterTab(tabs, "Hook", FILTER_HOOK, false);
        card.addView(tabs, tabLp);

        mEventsContainer = new LinearLayout(this);
        mEventsContainer.setOrientation(LinearLayout.VERTICAL);
        card.addView(mEventsContainer);
        return card;
    }

    private void addFilterTab(LinearLayout parent, String label, final String key, boolean marginRight) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (marginRight) {
            lp.rightMargin = dp(4);
        }
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mFilter = key;
                updateFilterTabs();
                renderAll();
            }
        });
        mFilterTabs.add(tv);
        mFilterKeys.add(key);
        parent.addView(tv, lp);
    }

    private void renderAll() {
        RegistryStore.Snapshot snap = mStore.snapshot();
        renderEnv(snap);
        renderFeedSessions();
        updateModeBanner();
        updateFilterTabs();
        renderApps(snap.apps);
        renderEvents(snap.events);
    }

    private void renderEnv(RegistryStore.Snapshot snap) {
        String amapInfo = queryAppVersion(RegistryStore.AMAP_PKG);
        mEnvAmapText.setText("高德地图: " + amapInfo);
        mEnvAmapText.setTextColor(amapInfo.equals("未安装") ? COLOR_ERR : COLOR_TEXT);

        String tmapInfo = queryAppVersion(RegistryStore.TMAP_PKG);
        mEnvTmapText.setText("腾讯地图: " + tmapInfo);
        mEnvTmapText.setTextColor(tmapInfo.equals("未安装") ? COLOR_ERR : COLOR_TEXT);

        String opushInfo = queryAppVersion(RegistryStore.OPUSH_PKG);
        mEnvOpushText.setText("OPush (" + RegistryStore.OPUSH_PKG + "): " + opushInfo);
        mEnvOpushText.setTextColor(opushInfo.equals("未安装") ? COLOR_ERR : COLOR_TEXT);

        String mipushInfo = queryAppVersion(RegistryStore.MIPUSH_PKG);
        mEnvMipushText.setText("MiPush (" + RegistryStore.MIPUSH_PKG + "): " + mipushInfo);
        mEnvMipushText.setTextColor(mipushInfo.equals("未安装") ? COLOR_ERR : COLOR_TEXT);

        int focusProto = RegistryStore.getNativeFocusProtocol(this);
        ProviderInfo focusPi = getPackageManager().resolveContentProvider("miui.statusbar.notification.public", 0);
        String focusOwner = focusPi == null ? "无原生 Provider（非小米/类原生）" : focusPi.packageName;
        mEnvFocusProtoText.setText("原生超级岛协议: " + focusProto + " · focusProvider=" + focusOwner);
        mEnvFocusProtoText.setTextColor(focusProto >= 2 ? COLOR_OK : COLOR_SUB);

        // Provider ownership checks
        renderAuthorityRow(mEnvCh2Text, "通道 2 (" + IntelligentIntentProvider.AUTHORITY + ")",
                IntelligentIntentProvider.AUTHORITY);
        renderAuthorityRow(mEnvCh4Text, "通道 4 (sharedDataCentre)",
                SharedDataCentreProvider.AUTHORITY);
        ProviderInfo feedPi = getPackageManager().resolveContentProvider(FeedProtocolV1.AUTHORITY, 0);
        if (feedPi != null && getPackageName().equals(feedPi.packageName)) {
            mEnvFeedText.setText("✓ Feed v1 (" + FeedProtocolV1.AUTHORITY + "): 活跃会话 "
                    + mFeed.activeCount() + " · 资产 " + mFeed.assets().assetCount()
                    + " · seq=" + mFeed.currentSeq());
            mEnvFeedText.setTextColor(COLOR_OK);
        } else {
            mEnvFeedText.setText("✗ Feed v1 (" + FeedProtocolV1.AUTHORITY + "): "
                    + (feedPi == null ? "未注册" : ("被 " + feedPi.packageName + " 占用")));
            mEnvFeedText.setTextColor(COLOR_ERR);
        }

        RegistryStore.HookStatus amapHs = snap.getHookStatus(RegistryStore.AMAP_PKG);
        mLastAmapTargetsJson = amapHs.targetsJson;
        mLastAmapDexKitStatus = amapHs.dexKitStatus;
        renderHeartbeatRow(mEnvAmapHookText, "高德", amapHs);

        RegistryStore.HookStatus tmapHs = snap.getHookStatus(RegistryStore.TMAP_PKG);
        mLastTmapTargetsJson = tmapHs.targetsJson;
        mLastTmapDexKitStatus = tmapHs.dexKitStatus;
        renderHeartbeatRow(mEnvTmapHookText, "腾讯", tmapHs);

        RegistryStore.HookStatus opushHs = snap.getHookStatus(RegistryStore.OPUSH_PKG);
        mLastOpushTargetsJson = opushHs.targetsJson;
        mLastOpushDexKitStatus = opushHs.dexKitStatus;
        renderHeartbeatRow(mEnvOpushHookText, "OPush", opushHs);

        RegistryStore.HookStatus mipushHs = snap.getHookStatus(RegistryStore.MIPUSH_PKG);
        mLastMipushTargetsJson = mipushHs.targetsJson;
        mLastMipushDexKitStatus = mipushHs.dexKitStatus;
        renderHeartbeatRow(mEnvMipushHookText, "MiPush", mipushHs);
    }

    private void renderFeedSessions() {
        mFeedSessionsContainer.removeAllViews();
        FeedSessionRegistry.SnapshotResult snap = mFeed.listActiveSessions("", "");
        mFeedCountText.setText(snap.sessions.size() + " 条 · seq=" + snap.latestSeq);
        if (snap.sessions.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无活跃标准化会话。可点击「通道自检」验证多单并发与资产流。");
            empty.setTextColor(COLOR_SUB);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setPadding(dp(4), dp(8), dp(4), dp(8));
            mFeedSessionsContainer.addView(empty);
            return;
        }
        int limit = Math.min(20, snap.sessions.size());
        for (int i = 0; i < limit; i++) {
            mFeedSessionsContainer.addView(buildFeedSessionRow(snap.sessions.get(i)));
            if (i < limit - 1) {
                mFeedSessionsContainer.addView(makeDivider());
            }
        }
    }

    private View buildFeedSessionRow(final FeedEnvelope env) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(4), dp(8), dp(4), dp(8));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showFeedSessionDialog(env);
            }
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView pill = new TextView(this);
        pill.setText(env.templateType);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        pill.setPadding(dp(6), dp(2), dp(6), dp(2));
        if (FeedProtocolV1.TPL_FOCUS_PROGRESS.equals(env.templateType)
                || FeedProtocolV1.TPL_FOCUS_ACCESS_CODE.equals(env.templateType)) {
            pill.setTextColor(COLOR_CH6_FOCUS);
            pill.setBackground(roundRect(COLOR_CH6_FOCUS_BG, 6));
        } else if (FeedProtocolV1.TPL_NAVI_TURN.equals(env.templateType)
                || FeedProtocolV1.TPL_NAVI_TRANSIT.equals(env.templateType)) {
            pill.setTextColor(COLOR_INFO);
            pill.setBackground(roundRect(COLOR_INFO_BG, 6));
        } else if (FeedProtocolV1.TPL_FOCUS_TRAVEL.equals(env.templateType)) {
            pill.setTextColor(COLOR_FLUID);
            pill.setBackground(roundRect(COLOR_FLUID_BG, 6));
        } else {
            pill.setTextColor(COLOR_CH5);
            pill.setBackground(roundRect(COLOR_CH5_BG, 6));
        }
        top.addView(pill);

        TextView pkgTv = new TextView(this);
        pkgTv.setText("  " + env.effectivePkg + " · " + env.lifecycle.state
                + (env.assets.isEmpty() ? "" : (" · 资产 " + env.assets.size())));
        pkgTv.setTextColor(COLOR_TEXT);
        pkgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pkgTv.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(pkgTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(top);

        TextView keyTv = new TextView(this);
        keyTv.setText(env.sessionKey);
        keyTv.setTextColor(COLOR_SUB);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        keyTv.setTypeface(Typeface.MONOSPACE);
        keyTv.setPadding(0, dp(2), 0, 0);
        row.addView(keyTv);

        if (!env.summary.isEmpty()) {
            TextView sumTv = new TextView(this);
            sumTv.setText(env.summary);
            sumTv.setTextColor(COLOR_TEXT);
            sumTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            sumTv.setPadding(0, dp(2), 0, 0);
            row.addView(sumTv);
        }
        return row;
    }

    private void showFeedSessionDialog(FeedEnvelope env) {
        final String fullText = prettyJson(env.toJson().toString());
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(fullText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("Feed v1 会话详情")
                .setView(sv)
                .setPositiveButton("复制 JSON", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        copyText("MiUMS Feed Envelope", fullText);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private String queryAppVersion(String pkg) {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, 0);
            long code = android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (code " + code + ")";
        } catch (PackageManager.NameNotFoundException ignored) {
            return "未安装";
        }
    }

    private void renderHeartbeatRow(TextView tv, String label, RegistryStore.HookStatus hs) {
        if (hs.lastHeartbeatMs <= 0L) {
            tv.setText(label + " LSPosed 心跳: 尚未收到（未勾选作用域或未启动" + label + "）");
            tv.setTextColor(COLOR_SUB);
        } else {
            String time = mTimeFmt.format(new Date(hs.lastHeartbeatMs));
            int resolved = countResolved(hs.targetsJson);
            String extra = "SKIPPED_ZERO_HOOK".equals(hs.dexKitStatus)
                    ? "零 Hook 待机" : ("DexKit " + hs.dexKitStatus + " · 命中 " + resolved);
            long selfUpdatedMs = RegistryStore.getSelfLastUpdateTime(this);
            boolean stale = selfUpdatedMs > 0L && hs.lastHeartbeatMs < selfUpdatedMs;
            String warn = stale ? " · ⚠ 旧版进程待重启（请强停+启动）" : "";
            tv.setText(label + " LSPosed 心跳: " + hs.mode + " · " + extra + " · " + time + warn + "（点击看详情）");
            tv.setTextColor(stale ? COLOR_WARN : COLOR_INFO);
        }
    }

    private void renderAuthorityRow(TextView tv, String label, String authority) {
        ProviderInfo pi = getPackageManager().resolveContentProvider(authority, 0);
        if (pi == null) {
            tv.setText("✗ " + label + ": 系统未解析到 Provider");
            tv.setTextColor(COLOR_ERR);
        } else if (getPackageName().equals(pi.packageName)) {
            tv.setText("✓ " + label + ": 由本验证器接管");
            tv.setTextColor(COLOR_OK);
        } else {
            tv.setText("⚠ " + label + ": 被 " + pi.packageName + " 抢占！");
            tv.setTextColor(COLOR_ERR);
        }
    }

    private void updateModeBanner() {
        VerifierConfig cfg = VerifierConfig.load(this);
        boolean amapOn = cfg.anyAmapHookEnabled();
        boolean tmapOn = cfg.anyTmapHookEnabled();
        boolean opushOn = cfg.anyOpushHookEnabled();
        boolean mipushOn = cfg.anyMipushHookEnabled();
        boolean capOn = cfg.anyFocusCapHookEnabled();
        String status = "高德: " + (amapOn ? "增强" : "待机")
                + " | 腾讯: " + (tmapOn ? "增强" : "待机")
                + " | OPush: " + (opushOn ? "CH5" : "待机")
                + " | MiPush: " + (mipushOn ? (cfg.mipushPreserveFocus ? "CH6桥接" : "CH6只读") : "待机")
                + " | 探测: " + (capOn ? "虚拟OS3" : "关");
        if (!amapOn && !tmapOn && !opushOn && !mipushOn && !capOn) {
            mModeHintText.setText(status + "（均不会加载 DexKit 或修改宿主行为）");
            mModeHintText.setTextColor(COLOR_OK);
            mModeHintText.setBackground(roundRect(COLOR_OK_BG, 8));
        } else {
            mModeHintText.setText(status + "（若此前为零 Hook 待机，请强停并重启对应目标应用）");
            mModeHintText.setTextColor(COLOR_WARN);
            mModeHintText.setBackground(roundRect(COLOR_WARN_BG, 8));
        }
    }

    private void updateFilterTabs() {
        for (int i = 0; i < mFilterTabs.size(); i++) {
            boolean active = mFilterKeys.get(i).equals(mFilter);
            TextView tv = mFilterTabs.get(i);
            tv.setTextColor(active ? Color.WHITE : COLOR_TEXT);
            tv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tv.setBackground(roundRect(active ? COLOR_PRIMARY : Color.parseColor("#E5E7EB"), 16));
        }
    }

    private void renderApps(List<RegistryStore.AppRecord> apps) {
        mAppsContainer.removeAllViews();

        // Always show Amap, Tencent Map, OPush, and MiPush cards first; pin sceneservice next if seen.
        RegistryStore.AppRecord amapRec = null;
        RegistryStore.AppRecord tmapRec = null;
        RegistryStore.AppRecord opushRec = null;
        RegistryStore.AppRecord mipushRec = null;
        RegistryStore.AppRecord sceneRec = null;
        List<RegistryStore.AppRecord> others = new ArrayList<>();
        for (RegistryStore.AppRecord r : apps) {
            if (RegistryStore.AMAP_PKG.equals(r.pkg)) {
                amapRec = r;
            } else if (RegistryStore.TMAP_PKG.equals(r.pkg)) {
                tmapRec = r;
            } else if (RegistryStore.OPUSH_PKG.equals(r.pkg)) {
                opushRec = r;
            } else if (RegistryStore.MIPUSH_PKG.equals(r.pkg)) {
                mipushRec = r;
            } else if (RegistryStore.SCENESERVICE_PKG.equals(r.pkg)) {
                sceneRec = r;
            } else {
                others.add(r);
            }
        }
        if (amapRec == null) {
            amapRec = new RegistryStore.AppRecord(RegistryStore.AMAP_PKG);
        }
        if (tmapRec == null) {
            tmapRec = new RegistryStore.AppRecord(RegistryStore.TMAP_PKG);
        }
        if (opushRec == null) {
            opushRec = new RegistryStore.AppRecord(RegistryStore.OPUSH_PKG);
        }
        if (mipushRec == null) {
            mipushRec = new RegistryStore.AppRecord(RegistryStore.MIPUSH_PKG);
        }
        mAppsContainer.addView(buildAppRecordView(amapRec));
        mAppsContainer.addView(buildAppRecordView(tmapRec));
        mAppsContainer.addView(buildAppRecordView(opushRec));
        mAppsContainer.addView(buildAppRecordView(mipushRec));
        if (sceneRec != null) {
            mAppsContainer.addView(buildAppRecordView(sceneRec));
        }
        for (RegistryStore.AppRecord r : others) {
            mAppsContainer.addView(buildAppRecordView(r));
        }
    }

    private View buildAppRecordView(RegistryStore.AppRecord r) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(10), dp(10), dp(10));
        box.setBackground(roundRect(Color.parseColor("#F9FAFB"), 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        box.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView pkgTv = new TextView(this);
        pkgTv.setText(r.pkg);
        pkgTv.setTextColor(COLOR_TEXT);
        pkgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pkgTv.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(pkgTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(this);
        badge.setText(r.statusLabel());
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        badge.setPadding(dp(8), dp(2), dp(8), dp(2));
        String key = r.statusKey();
        if ((r.mipushPreservedCount > 0 || r.opushFluidCloudCount > 0)
                && r.ch2ShareCount == 0 && r.ch4PushCount == 0) {
            badge.setTextColor(COLOR_FLUID);
            badge.setBackground(roundRect(COLOR_FLUID_BG, 10));
        } else if (r.mipushFocusCount > 0 && r.ch2ShareCount == 0 && r.ch4PushCount == 0) {
            badge.setTextColor(COLOR_CH6_FOCUS);
            badge.setBackground(roundRect(COLOR_CH6_FOCUS_BG, 10));
        } else if ("ACTIVE".equals(key)) {
            badge.setTextColor(COLOR_OK);
            badge.setBackground(roundRect(COLOR_OK_BG, 10));
        } else if ("PROBED".equals(key)) {
            badge.setTextColor(COLOR_WARN);
            badge.setBackground(roundRect(COLOR_WARN_BG, 10));
        } else if ("HOOK_ONLY".equals(key)) {
            badge.setTextColor(COLOR_INFO);
            badge.setBackground(roundRect(COLOR_INFO_BG, 10));
        } else {
            badge.setTextColor(COLOR_SUB);
            badge.setBackground(roundRect(Color.parseColor("#E5E7EB"), 10));
        }
        top.addView(badge);
        box.addView(top);

        StringBuilder statsSb = new StringBuilder();
        statsSb.append("通道2: 探测 ").append(r.ch2ProbeCount)
                .append(" · 推送 ").append(r.ch2ShareCount)
                .append(" · 删除 ").append(r.ch2DeleteCount)
                .append("\n通道4: 推送 ").append(r.ch4PushCount)
                .append(" · 结束 ").append(r.ch4EndCount)
                .append(" · Hook轨迹 ").append(r.hookTraceCount);
        if (r.lastCh5Ms > 0L
                || RegistryStore.OPUSH_PKG.equals(r.pkg)
                || RegistryStore.SCENESERVICE_PKG.equals(r.pkg)) {
            statsSb.append("\nOPush(CH5): 注册 ").append(r.opushRegCount)
                    .append(" · 下行 ").append(r.opushDownlinkCount)
                    .append(" · 流体云命中 ").append(r.opushFluidCloudCount)
                    .append(" · 跳过/拒 ").append(r.opushSkipRejectCount);
        }
        if (r.lastCh6Ms > 0L || RegistryStore.MIPUSH_PKG.equals(r.pkg)) {
            statsSb.append("\nMiPush(CH6): 注册 ").append(r.mipushRegCount)
                    .append(" · 下行 ").append(r.mipushDownlinkCount)
                    .append(" · 超级岛 ").append(r.mipushFocusCount)
                    .append(" · 保留 ").append(r.mipushPreservedCount)
                    .append(" · 探测 ").append(r.mipushProbeCount);
        }
        TextView stats = new TextView(this);
        stats.setTextColor(COLOR_TEXT);
        stats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        stats.setPadding(0, dp(4), 0, 0);
        stats.setText(statsSb.toString());
        box.addView(stats);

        if (!r.intentNames.isEmpty() || !r.serviceIds.isEmpty() || !r.ch4Targets.isEmpty()
                || !r.activeEntities.isEmpty() || !r.lastOpushRegIdMasked.isEmpty()
                || !r.opushEventTypes.isEmpty() || !r.lastMipushRegIdMasked.isEmpty()
                || !r.mipushEventTypes.isEmpty()) {
            StringBuilder detail = new StringBuilder();
            if (!r.intentNames.isEmpty()) {
                detail.append("intents: ").append(TextUtils.join(", ", r.intentNames)).append('\n');
            }
            if (!r.serviceIds.isEmpty()) {
                detail.append("serviceIds: ").append(TextUtils.join(", ", r.serviceIds)).append('\n');
            }
            if (!r.ch4Targets.isEmpty()) {
                detail.append("targets: ").append(TextUtils.join(", ", r.ch4Targets)).append('\n');
            }
            if (!r.activeEntities.isEmpty()) {
                detail.append("activeIds: ").append(TextUtils.join(", ", r.activeEntities)).append('\n');
            }
            if (!r.lastOpushRegIdMasked.isEmpty()) {
                detail.append("opushRegId(脱敏): ").append(r.lastOpushRegIdMasked).append('\n');
            }
            if (!r.opushEventTypes.isEmpty()) {
                detail.append("opushEvents: ").append(TextUtils.join(", ", r.opushEventTypes)).append('\n');
            }
            if (!r.lastMipushRegIdMasked.isEmpty()) {
                detail.append("mipushRegId(脱敏): ").append(r.lastMipushRegIdMasked).append('\n');
            }
            if (!r.mipushEventTypes.isEmpty()) {
                detail.append("mipushEvents: ").append(TextUtils.join(", ", r.mipushEventTypes));
            }
            TextView detTv = new TextView(this);
            detTv.setText(detail.toString().trim());
            detTv.setTextColor(COLOR_SUB);
            detTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            detTv.setPadding(0, dp(4), 0, 0);
            box.addView(detTv);
        }

        if (r.lastSeenMs > 0L) {
            TextView timeTv = new TextView(this);
            timeTv.setText("最近活动: " + mTimeFmt.format(new Date(r.lastSeenMs)));
            timeTv.setTextColor(COLOR_SUB);
            timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            timeTv.setPadding(0, dp(2), 0, 0);
            box.addView(timeTv);
        }
        return box;
    }

    private void renderEvents(List<RegistryStore.EventRecord> allEvents) {
        mEventsContainer.removeAllViews();
        List<RegistryStore.EventRecord> shown = new ArrayList<>();
        for (RegistryStore.EventRecord e : allEvents) {
            if (FILTER_ALL.equals(mFilter) || mFilter.equals(e.channel)) {
                shown.add(e);
            }
        }
        mEventsCountText.setText(shown.size() + " 条");
        if (shown.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无记录。可先点「通道自检」确认 Provider 响应正常，再启动高德/腾讯地图、OPush 或 MiPush。");
            empty.setTextColor(COLOR_SUB);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setPadding(dp(4), dp(12), dp(4), dp(12));
            mEventsContainer.addView(empty);
            return;
        }
        int limit = Math.min(80, shown.size());
        for (int i = 0; i < limit; i++) {
            final RegistryStore.EventRecord e = shown.get(i);
            mEventsContainer.addView(buildEventRow(e));
            if (i < limit - 1) {
                mEventsContainer.addView(makeDivider());
            }
        }
    }

    private View buildEventRow(final RegistryStore.EventRecord e) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(4), dp(8), dp(4), dp(8));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showEventDetailDialog(e);
            }
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView pill = new TextView(this);
        if (RegistryStore.CH2_INTENT.equals(e.channel)) {
            pill.setText("CH2·" + e.kind);
            pill.setTextColor(COLOR_INFO);
            pill.setBackground(roundRect(COLOR_INFO_BG, 6));
        } else if (RegistryStore.CH4_SHARED.equals(e.channel)) {
            pill.setText("CH4·" + e.kind);
            pill.setTextColor(COLOR_OK);
            pill.setBackground(roundRect(COLOR_OK_BG, 6));
        } else if (RegistryStore.CH5_OPUSH.equals(e.channel)) {
            pill.setText("CH5·" + e.kind);
            if (e.kind.startsWith("FLUID")) {
                pill.setTextColor(COLOR_FLUID);
                pill.setBackground(roundRect(COLOR_FLUID_BG, 6));
            } else if ("REJECT".equals(e.kind) || "SKIP".equals(e.kind)
                    || "TARGET_MISSING".equals(e.kind) || e.kind.startsWith("ENV_")) {
                pill.setTextColor(COLOR_SKIP);
                pill.setBackground(roundRect(COLOR_SKIP_BG, 6));
            } else {
                pill.setTextColor(COLOR_CH5);
                pill.setBackground(roundRect(COLOR_CH5_BG, 6));
            }
        } else if (RegistryStore.CH6_MIPUSH.equals(e.channel)) {
            pill.setText("CH6·" + e.kind);
            if ("FOCUS_PRESERVED".equals(e.kind)) {
                pill.setTextColor(COLOR_FLUID);
                pill.setBackground(roundRect(COLOR_FLUID_BG, 6));
            } else if (e.kind.startsWith("FOCUS_") || e.kind.startsWith("LOCAL_FOCUS_")) {
                pill.setTextColor(COLOR_CH6_FOCUS);
                pill.setBackground(roundRect(COLOR_CH6_FOCUS_BG, 6));
            } else {
                pill.setTextColor(COLOR_CH6);
                pill.setBackground(roundRect(COLOR_CH6_BG, 6));
            }
        } else {
            pill.setText("HOOK");
            pill.setTextColor(COLOR_WARN);
            pill.setBackground(roundRect(COLOR_WARN_BG, 6));
        }
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        pill.setPadding(dp(6), dp(2), dp(6), dp(2));
        top.addView(pill);

        TextView methodTv = new TextView(this);
        methodTv.setText("  " + e.method + (e.tag.isEmpty() ? "" : " [" + e.tag + "]"));
        methodTv.setTextColor(COLOR_TEXT);
        methodTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        methodTv.setTypeface(Typeface.DEFAULT_BOLD);
        methodTv.setSingleLine(true);
        methodTv.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(methodTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView timeTv = new TextView(this);
        timeTv.setText(mTimeFmt.format(new Date(e.timestampMs)));
        timeTv.setTextColor(COLOR_SUB);
        timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        top.addView(timeTv);
        row.addView(top);

        TextView sumTv = new TextView(this);
        sumTv.setText(e.callingPkg + " → " + e.summary);
        sumTv.setTextColor(COLOR_SUB);
        sumTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sumTv.setPadding(0, dp(3), 0, 0);
        row.addView(sumTv);

        return row;
    }

    private void showEventDetailDialog(final RegistryStore.EventRecord e) {
        final String fullText = "时间: " + mTimeFmt.format(new Date(e.timestampMs))
                + "\n通道: " + e.channel + " / " + e.kind
                + "\n来源: " + e.callingPkg
                + "\n方法: " + e.method
                + "\n标签: " + e.tag
                + "\n摘要: " + e.summary
                + "\n\n--- Payload ---\n" + prettyJson(e.rawPayload)
                + (e.response.isEmpty() ? "" : "\n\n--- Response ---\n" + prettyJson(e.response));

        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(fullText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("事件 #" + e.id + " 详情")
                .setView(sv)
                .setPositiveButton("复制 JSON", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        copyText("MiUmsVerifier Event", fullText);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showDexKitDialog(String title, String status, String targetsJson) {
        String text = "DexKit 状态: " + status + "\n\n" + prettyJson(targetsJson);
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("复制", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        copyText("DexKit Targets", text);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void runSelfTest() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final StringBuilder sb = new StringBuilder();
                boolean allOk = true;
                ContentResolver cr = getContentResolver();

                // 1. CH2 queryFeature
                try {
                    Bundle args = new Bundle();
                    args.putString("intentName", "Navigation.NotifyDrivingNavigationStatus");
                    Bundle r = cr.call(Uri.parse("content://" + IntelligentIntentProvider.AUTHORITY),
                            "queryFeature", "querySupportIntent", args);
                    String resStr = r != null ? r.getString("result") : null;
                    JSONObject outer = new JSONObject(resStr);
                    String dataStr = outer.optString("data");
                    boolean ok = outer.optInt("code", -1) == 0
                            && new JSONObject(dataStr).optBoolean("querySupportIntent", false);
                    sb.append(ok ? "✓" : "✗").append(" CH2 queryFeature: ").append(ok ? "通过" : resStr).append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH2 queryFeature 异常: ").append(t.getMessage()).append('\n');
                }

                // 2. CH2 shareIntent
                try {
                    JSONObject payload = new JSONObject();
                    payload.put("intentName", "Navigation.NotifyDrivingNavigationStatus");
                    payload.put("identifier", "self_test_drive_1");
                    payload.put("serviceId", "536878696");
                    payload.put("title", "通道自检测试卡片");
                    Bundle args = new Bundle();
                    args.putString("intentData", payload.toString());
                    Bundle r = cr.call(Uri.parse("content://" + IntelligentIntentProvider.AUTHORITY),
                            "shareIntent", null, args);
                    String resStr = r != null ? r.getString("result") : null;
                    boolean ok = resStr != null && new JSONObject(resStr).optInt("code", -1) == 0;
                    sb.append(ok ? "✓" : "✗").append(" CH2 shareIntent: ").append(ok ? "通过" : resStr).append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH2 shareIntent 异常: ").append(t.getMessage()).append('\n');
                }

                // 3. CH2 deleteIntent
                try {
                    Bundle args = new Bundle();
                    args.putString("intentName", "Navigation.NotifyDrivingNavigationStatus");
                    ArrayList<String> ids = new ArrayList<>();
                    ids.add("self_test_drive_1");
                    args.putStringArrayList("entityIds", ids);
                    Bundle r = cr.call(Uri.parse("content://" + IntelligentIntentProvider.AUTHORITY),
                            "deleteIntent", null, args);
                    String resStr = r != null ? r.getString("result") : null;
                    boolean ok = resStr != null && new JSONObject(resStr).optInt("code", -1) == 0;
                    sb.append(ok ? "✓" : "✗").append(" CH2 deleteIntent: ").append(ok ? "通过" : resStr).append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH2 deleteIntent 异常: ").append(t.getMessage()).append('\n');
                }

                // 3b. Tencent Map nested serviceId CH2 contract (shareIntent + deleteEntity)
                try {
                    JSONObject mapSid = new JSONObject();
                    mapSid.put("default", "536879303");
                    JSONObject nestedSid = new JSONObject();
                    nestedSid.put("map", mapSid);
                    JSONObject payload = new JSONObject();
                    payload.put("intentName", "Navigation.NotifyDrivingNavigationStatus");
                    payload.put("identifier", "self_test_tmap_1");
                    payload.put("serviceId", nestedSid);
                    payload.put("intentEntity", new JSONObject().put("brandName", "腾讯地图"));
                    Bundle shareArgs = new Bundle();
                    shareArgs.putString("intentData", payload.toString());
                    Bundle rShare = cr.call(Uri.parse("content://" + IntelligentIntentProvider.AUTHORITY),
                            "shareIntent", null, shareArgs);
                    String shareRes = rShare != null ? rShare.getString("result") : null;
                    boolean shareOk = shareRes != null && new JSONObject(shareRes).optInt("code", -1) == 0;

                    boolean sidExtracted = false;
                    for (RegistryStore.EventRecord er : mStore.snapshot().events) {
                        if ("shareIntent".equals(er.method)
                                && er.rawPayload.contains("self_test_tmap_1")
                                && "536879303".equals(er.tag)) {
                            sidExtracted = true;
                            break;
                        }
                    }

                    Bundle delArgs = new Bundle();
                    delArgs.putString("intentName", "Navigation.NotifyDrivingNavigationStatus");
                    ArrayList<String> ids = new ArrayList<>();
                    ids.add("self_test_tmap_1");
                    delArgs.putStringArrayList("entityIds", ids);
                    Bundle rDel = cr.call(Uri.parse("content://" + IntelligentIntentProvider.AUTHORITY),
                            "deleteEntity", null, delArgs);
                    String delRes = rDel != null ? rDel.getString("result") : null;
                    boolean delOk = delRes != null && new JSONObject(delRes).optInt("code", -1) == 0;

                    boolean ok = shareOk && sidExtracted && delOk;
                    sb.append(ok ? "✓" : "✗").append(" CH2 腾讯嵌套 serviceId / deleteEntity: ")
                            .append(ok ? "通过 (536879303)" : ("share=" + shareOk + " sid=" + sidExtracted + " del=" + delOk))
                            .append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH2 腾讯契约自检异常: ").append(t.getMessage()).append('\n');
                }

                // 4. CH4 setOrUpdateSharedData
                try {
                    JSONObject body = new JSONObject();
                    body.put("first_desc", "前方100米右转");
                    body.put("route_remain_dist", 100);
                    JSONObject data = new JSONObject();
                    data.put("serviceProvider", getPackageName());
                    data.put("serviceId", "536878018");
                    data.put("serviceInstanceId", "self_test_foot_1");
                    data.put("eventType", 2);
                    data.put("eventBody", body);
                    Bundle args = new Bundle();
                    args.putString("__target", "com.autonavi.minimap.quick.navigation");
                    args.putString("__key", "navigation");
                    args.putString("__data", data.toString());
                    args.putLong("__expired", Long.MAX_VALUE);
                    Bundle r = cr.call(Uri.parse("content://" + SharedDataCentreProvider.AUTHORITY),
                            "setOrUpdateSharedData", null, args);
                    int code = r != null ? r.getInt("result", -1) : -1;
                    boolean ok = code == SharedDataCentreProvider.CODE_WRITE_SHARED_SUCCESS;
                    sb.append(ok ? "✓" : "✗").append(" CH4 setOrUpdateSharedData: code=").append(code).append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH4 setOrUpdateSharedData 异常: ").append(t.getMessage()).append('\n');
                }

                // 5. CH5 reportOpushEvent (mock com.coloros.sceneservice standard_intent)
                try {
                    String mockMasked = "CN_SEL...TEST(len=32)";
                    JSONObject mockContent = new JSONObject();
                    mockContent.put("method", "shareIntent");
                    mockContent.put("eventBody", new JSONObject().put("title", "CH5自检流体云"));
                    JSONObject mockPayload = new JSONObject();
                    mockPayload.put("targetPackage", RegistryStore.SCENESERVICE_PKG);
                    mockPayload.put("fluidCloudProtocol", "standard_intent");
                    mockPayload.put("registrationIdMasked", mockMasked);
                    mockPayload.put("content", mockContent.toString());

                    Bundle args = new Bundle();
                    args.putString("targetPkg", RegistryStore.SCENESERVICE_PKG);
                    args.putString("kind", "FLUID_DATA");
                    args.putString("method", "selfTest.reportOpushEvent");
                    args.putString("tag", "standard_intent");
                    args.putString("summary", "target=" + RegistryStore.SCENESERVICE_PKG + " [FLUID:standard_intent] 自检模拟");
                    args.putString("rawPayload", mockPayload.toString());
                    args.putString("maskedRegId", mockMasked);
                    args.putBoolean("isRegEvent", false);
                    args.putBoolean("isDownlinkEvent", true);
                    args.putBoolean("isFluidCloudHit", true);
                    args.putBoolean("isSkipOrReject", false);

                    Bundle r = cr.call(ControlProvider.URI, ControlProvider.METHOD_REPORT_OPUSH_EVENT, null, args);
                    boolean rpcOk = r != null && r.getBoolean("ok", false);
                    RegistryStore.Snapshot snap = mStore.snapshot();
                    boolean eventFound = false;
                    for (RegistryStore.EventRecord er : snap.events) {
                        if (RegistryStore.CH5_OPUSH.equals(er.channel)
                                && "FLUID_DATA".equals(er.kind)
                                && RegistryStore.SCENESERVICE_PKG.equals(er.callingPkg)
                                && "selfTest.reportOpushEvent".equals(er.method)) {
                            eventFound = true;
                            break;
                        }
                    }
                    boolean appUpdated = false;
                    for (RegistryStore.AppRecord ar : snap.apps) {
                        if (RegistryStore.SCENESERVICE_PKG.equals(ar.pkg)
                                && ar.opushFluidCloudCount > 0
                                && mockMasked.equals(ar.lastOpushRegIdMasked)) {
                            appUpdated = true;
                            break;
                        }
                    }
                    boolean ok = rpcOk && eventFound && appUpdated;
                    sb.append(ok ? "✓" : "✗").append(" CH5 reportOpushEvent (SceneService 流体云): ")
                            .append(ok ? "通过 (已脱敏落库)" : ("rpc=" + rpcOk + " event=" + eventFound + " app=" + appUpdated))
                            .append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH5 reportOpushEvent 异常: ").append(t.getMessage()).append('\n');
                }

                // 6. CH6 reportMipushEvent (mock param_v2 Super Island FOCUS_PRESERVED)
                try {
                    String mockMasked = "MI_SEL...TEST(len=32)";
                    String mockPkg = "com.example.mipush.selftest";
                    JSONObject paramV2 = new JSONObject();
                    paramV2.put("orderId", "self_test_order_1");
                    paramV2.put("scene", "foodDelivery");
                    paramV2.put("sequence", 1);
                    paramV2.put("param_island", new JSONObject().put("islandProperty", 1));
                    paramV2.put("baseInfo", new JSONObject().put("title", "CH6自检超级岛"));
                    JSONObject focusObj = new JSONObject().put("param_v2", paramV2);
                    JSONObject mockPayload = new JSONObject();
                    mockPayload.put("packageName", mockPkg);
                    mockPayload.put("registrationIdMasked", mockMasked);
                    mockPayload.put("miui.focus.param", focusObj);
                    mockPayload.put("miui.focus.pic_logo", "https://example.com/logo.png");

                    Bundle args = new Bundle();
                    args.putString("targetPkg", mockPkg);
                    args.putString("kind", "FOCUS_PRESERVED");
                    args.putString("method", "selfTest.reportMipushEvent");
                    args.putString("tag", "foodDelivery");
                    args.putString("summary", "preserved miui.focus.* pkg=" + mockPkg + " shape=param_v2 自检模拟");
                    args.putString("rawPayload", mockPayload.toString());
                    args.putString("maskedRegId", mockMasked);
                    args.putBoolean("isRegEvent", false);
                    args.putBoolean("isDownlinkEvent", true);
                    args.putBoolean("isFocusHit", true);
                    args.putBoolean("isPreserved", true);
                    args.putBoolean("isProbe", false);

                    Bundle r = cr.call(ControlProvider.URI, ControlProvider.METHOD_REPORT_MIPUSH_EVENT, null, args);
                    boolean rpcOk = r != null && r.getBoolean("ok", false);
                    RegistryStore.Snapshot snap = mStore.snapshot();
                    boolean eventFound = false;
                    for (RegistryStore.EventRecord er : snap.events) {
                        if (RegistryStore.CH6_MIPUSH.equals(er.channel)
                                && "FOCUS_PRESERVED".equals(er.kind)
                                && mockPkg.equals(er.callingPkg)
                                && "selfTest.reportMipushEvent".equals(er.method)) {
                            eventFound = true;
                            break;
                        }
                    }
                    boolean appUpdated = false;
                    for (RegistryStore.AppRecord ar : snap.apps) {
                        if (mockPkg.equals(ar.pkg)
                                && ar.mipushFocusCount > 0
                                && ar.mipushPreservedCount > 0
                                && mockMasked.equals(ar.lastMipushRegIdMasked)) {
                            appUpdated = true;
                            break;
                        }
                    }
                    boolean ok = rpcOk && eventFound && appUpdated;
                    sb.append(ok ? "✓" : "✗").append(" CH6 reportMipushEvent (超级岛桥接): ")
                            .append(ok ? "通过 (已脱敏落库)" : ("rpc=" + rpcOk + " event=" + eventFound + " app=" + appUpdated))
                            .append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ CH6 reportMipushEvent 异常: ").append(t.getMessage()).append('\n');
                }

                // 7. Feed v1 export provider + concurrent multi-order + asset streaming
                try {
                    Uri feedUri = Uri.parse(FeedProtocolV1.URI_BASE);
                    Bundle caps = cr.call(feedUri, FeedProtocolV1.METHOD_GET_CAPABILITIES, null, null);
                    boolean capsOk = caps != null && caps.getBoolean("ok", false)
                            && caps.getInt("protocolVersion", 0) == FeedProtocolV1.PROTOCOL_VERSION;
                    long seqBefore = caps != null ? caps.getLong("currentSeq", 0L) : 0L;

                    String mockPkg = "com.example.feed.selftest";
                    byte[] png1x1 = new byte[]{
                            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
                            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4,
                            (byte) 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
                            0x54, 0x78, (byte) 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00,
                            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, (byte) 0xB4, 0x00,
                            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, (byte) 0xAE,
                            0x42, 0x60, (byte) 0x82
                    };

                    Bundle binsA = new Bundle();
                    binsA.putByteArray("miui.focus.pic_app_icon", png1x1);
                    String paramA = new JSONObject().put("param_v2", new JSONObject()
                            .put("scene", "foodDelivery").put("orderId", "feed_st_A")
                            .put("baseInfo", new JSONObject().put("title", "自检订单A"))).toString();
                    String paramB = new JSONObject().put("param_v2", new JSONObject()
                            .put("scene", "foodDelivery").put("orderId", "feed_st_B")
                            .put("baseInfo", new JSONObject().put("title", "自检订单B"))).toString();

                    Bundle evA = new Bundle();
                    evA.putString("rawFocusParam", paramA);
                    evA.putInt("notificationId", 9001);
                    evA.putBundle("picBinaries", binsA);
                    mFeed.ingestCh6FromControl(mockPkg, "FOCUS_PUBLISH", "selfTest", evA);

                    Bundle evB = new Bundle();
                    evB.putString("rawFocusParam", paramB);
                    evB.putInt("notificationId", 9002);
                    mFeed.ingestCh6FromControl(mockPkg, "FOCUS_PUBLISH", "selfTest", evB);

                    Bundle listArgs = new Bundle();
                    listArgs.putString("pkg", mockPkg);
                    Bundle listRes = cr.call(feedUri, FeedProtocolV1.METHOD_LIST_ACTIVE_SESSIONS, null, listArgs);
                    JSONArray sessions = new JSONArray(listRes != null ? listRes.getString("sessionsJson", "[]") : "[]");
                    boolean bothActive = sessions.length() == 2;
                    String assetUri = "";
                    for (int i = 0; i < sessions.length(); i++) {
                        JSONObject s = sessions.getJSONObject(i);
                        if (s.optString("sessionKey", "").contains("feed_st_A")) {
                            JSONObject mainIcon = s.optJSONObject("assets") != null
                                    ? s.optJSONObject("assets").optJSONObject(FeedProtocolV1.ASSET_MAIN_ICON) : null;
                            if (mainIcon != null) {
                                assetUri = mainIcon.optString("uri", "");
                            }
                        }
                    }

                    Bundle deltaArgs = new Bundle();
                    deltaArgs.putLong("sinceSeq", seqBefore);
                    Bundle deltaRes = cr.call(feedUri, FeedProtocolV1.METHOD_GET_EVENTS_SINCE, null, deltaArgs);
                    JSONArray deltaArr = new JSONArray(deltaRes != null ? deltaRes.getString("eventsJson", "[]") : "[]");
                    boolean deltaOk = deltaArr.length() >= 2 && deltaRes != null && !deltaRes.getBoolean("resetRequired", true);

                    boolean assetOk = false;
                    if (!assetUri.isEmpty()) {
                        try (android.os.ParcelFileDescriptor pfd = cr.openFileDescriptor(Uri.parse(assetUri), "r");
                             java.io.FileInputStream fis = new java.io.FileInputStream(pfd.getFileDescriptor())) {
                            byte[] buf = new byte[png1x1.length];
                            int read = fis.read(buf);
                            assetOk = (read == png1x1.length && Arrays.equals(buf, png1x1));
                        }
                    }

                    // Cancel only order A and ensure order B remains active.
                    Bundle cancelA = new Bundle();
                    cancelA.putInt("notificationId", 9001);
                    mFeed.ingestCh6FromControl(mockPkg, "FOCUS_CANCEL", "selfTest", cancelA);
                    Bundle afterCancelA = cr.call(feedUri, FeedProtocolV1.METHOD_LIST_ACTIVE_SESSIONS, null, listArgs);
                    JSONArray leftArr = new JSONArray(afterCancelA != null ? afterCancelA.getString("sessionsJson", "[]") : "[]");
                    boolean cancelIsolated = leftArr.length() == 1
                            && leftArr.getJSONObject(0).optString("sessionKey", "").contains("feed_st_B");

                    // Clean up order B so no test sessions linger.
                    Bundle cancelB = new Bundle();
                    cancelB.putInt("notificationId", 9002);
                    mFeed.ingestCh6FromControl(mockPkg, "FOCUS_CANCEL", "selfTest", cancelB);

                    boolean ok = capsOk && bothActive && deltaOk && assetOk && cancelIsolated;
                    sb.append(ok ? "✓" : "✗").append(" Feed v1 导出端口 (并发/增量/资产流): ")
                            .append(ok ? "通过" : ("caps=" + capsOk + " both=" + bothActive
                                    + " delta=" + deltaOk + " asset=" + assetOk + " iso=" + cancelIsolated))
                            .append('\n');
                    allOk &= ok;
                } catch (Throwable t) {
                    allOk = false;
                    sb.append("✗ Feed v1 导出端口异常: ").append(t.getMessage()).append('\n');
                }

                final boolean finalOk = allOk;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(finalOk ? "通道自检通过" : "通道自检存在异常")
                                .setMessage(sb.toString().trim()
                                        + "\n\n注：自检调用来源为本验证器自身，测试完可点「清空记录」保持列表干净。")
                                .setPositiveButton("确定", null)
                                .show();
                    }
                });
            }
        }).start();
    }

    private void forceStopApp(final String pkg, final String label) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "am force-stop " + pkg});
                    ok = (p.waitFor() == 0);
                } catch (Throwable ignored) {
                }
                final boolean rootOk = ok;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (rootOk) {
                            Toast.makeText(MainActivity.this, "已通过 Root 强停" + label, Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(MainActivity.this, "无 Root 权限，正在打开" + label + "应用详情页", Toast.LENGTH_SHORT).show();
                            try {
                                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:" + pkg));
                                startActivity(i);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
            }
        }).start();
    }

    private void launchApp(String pkg, String label) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                startActivity(i);
            } else {
                Toast.makeText(this, "未找到" + label + "启动入口", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "启动失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    private void exportMarkdownReport() {
        Toast.makeText(this, "正在生成 Markdown 报告…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String markdown = mStore.buildMarkdownReport(MainActivity.this);
                final int eventCount = mStore.snapshot().events.size();
                final byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
                final String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                final String filename = "miums_report_" + stamp + ".md";

                Uri shareUriTemp = null;
                String internalErr = null;
                try {
                    File exportDir = new File(getFilesDir(), ExportProvider.EXPORT_DIR);
                    if (!exportDir.exists() && !exportDir.mkdirs()) {
                        throw new IllegalStateException("无法创建 exports 目录");
                    }
                    cleanupOldExports(exportDir, 20);
                    File outFile = new File(exportDir, filename);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(bytes);
                        fos.getFD().sync();
                    }
                    shareUriTemp = Uri.parse("content://" + ExportProvider.AUTHORITY + "/" + filename);
                } catch (Throwable t) {
                    internalErr = t.getMessage();
                }

                final String savedPath = saveToDownloads(filename, bytes);
                final Uri finalShareUri = shareUriTemp;
                final String finalInternalErr = internalErr;
                final String sizeKb = String.format(Locale.US, "%.1f KB", bytes.length / 1024.0);

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        StringBuilder msg = new StringBuilder();
                        msg.append("文件名：").append(filename).append('\n');
                        msg.append("大小：").append(sizeKb).append("（共 ").append(eventCount).append(" 条事件）\n");
                        msg.append("保存位置：").append(savedPath).append('\n');
                        if (finalInternalErr != null) {
                            msg.append("提示：分享缓存写入失败（").append(finalInternalErr).append("）\n");
                        }
                        msg.append("\n说明：历史事件已自动折叠 Base64 大图，业务字段完整不截断；第 4 节完整保留最后一条日志未折叠原文。");

                        AlertDialog.Builder builder = new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Markdown 报告已导出")
                                .setMessage(msg.toString())
                                .setNegativeButton("关闭", null)
                                .setNeutralButton("复制全文", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        copyText(filename, markdown);
                                    }
                                });
                        if (finalShareUri != null) {
                            builder.setPositiveButton("分享 MD 文件", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    shareMarkdownFile(finalShareUri, filename);
                                }
                            });
                        }
                        builder.show();
                    }
                });
            }
        }).start();
    }

    private String saveToDownloads(String filename, byte[] bytes) {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = getContentResolver();
            Uri inserted = null;
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                values.put(MediaStore.MediaColumns.MIME_TYPE, ExportProvider.MIME_MARKDOWN);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/MiUmsVerifier");
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                inserted = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (inserted != null) {
                    try (OutputStream os = cr.openOutputStream(inserted)) {
                        if (os == null) {
                            throw new IllegalStateException("openOutputStream returned null");
                        }
                        os.write(bytes);
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(inserted, done, null, null);
                    return "Download/MiUmsVerifier/" + filename;
                }
            } catch (Throwable t) {
                if (inserted != null) {
                    try {
                        cr.delete(inserted, null, null);
                    } catch (Throwable ignored) {
                    }
                }
                return "公共下载目录写入失败（" + t.getMessage() + "），可使用分享按钮导出";
            }
            return "公共下载目录不可用，可使用分享按钮导出";
        }
        try {
            File extDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (extDir != null && (extDir.exists() || extDir.mkdirs())) {
                File out = new File(extDir, filename);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(bytes);
                }
                return out.getAbsolutePath();
            }
        } catch (Throwable t) {
            return "写入失败（" + t.getMessage() + "），可使用分享按钮导出";
        }
        return "仅保存于应用私有目录，请使用分享按钮导出";
    }

    private static void cleanupOldExports(File dir, int maxKeep) {
        File[] files = dir.listFiles();
        if (files == null || files.length < maxKeep) {
            return;
        }
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        int removeCount = files.length - maxKeep + 1;
        for (int i = 0; i < removeCount && i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private void shareMarkdownFile(Uri shareUri, String filename) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(ExportProvider.MIME_MARKDOWN);
            send.putExtra(Intent.EXTRA_STREAM, shareUri);
            send.putExtra(Intent.EXTRA_TITLE, filename);
            send.setClipData(ClipData.newRawUri(filename, shareUri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "分享诊断报告 " + filename));
        } catch (Throwable t) {
            Toast.makeText(this, "分享失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private static int countResolved(String targetsJson) {
        try {
            JSONObject o = new JSONObject(targetsJson);
            int hit = 0;
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, "MISSED");
                if (!"MISSED".equals(v) && !v.isEmpty()) {
                    hit++;
                }
            }
            return hit;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String prettyJson(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "(空)";
        }
        String trimmed = raw.trim();
        try {
            if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed).toString(2);
            }
            if (trimmed.startsWith("[")) {
                return new JSONArray(trimmed).toString(2);
            }
        } catch (Throwable ignored) {
        }
        return raw;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(COLOR_CARD, 12));
        card.setElevation(dp(2));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeCardTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(6), 0, dp(2));
        return tv;
    }

    private TextView makeInfoRow() {
        TextView tv = new TextView(this);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(0, dp(2), 0, dp(2));
        return tv;
    }

    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(COLOR_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(2);
        v.setLayoutParams(lp);
        return v;
    }

    private Button makeActionBtn(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackground(roundRect(color, 8));
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setMinimumHeight(dp(38));
        b.setMinHeight(dp(38));
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams btnLp(boolean marginRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (marginRight) {
            lp.rightMargin = dp(8);
        }
        return lp;
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
