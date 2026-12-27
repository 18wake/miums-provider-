package dev.miums.verifier.model;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

/**
 * Dual-mode hook configuration persisted in SharedPreferences.
 * All LSPosed hook toggles default to false (Zero-Hook mode).
 */
public final class VerifierConfig {

    public static final String KEY_HOOK_OBSERVE = "hook_observe";
    public static final String KEY_UNLOCK_DRIVE_TRAFFIC = "hook_unlock_drive_traffic";
    public static final String KEY_UNLOCK_FOOT_RIDE_TAXI = "hook_unlock_foot_ride_taxi";
    public static final String KEY_UNLOCK_AJX_BRAND = "hook_unlock_ajx_brand";

    public static final String KEY_TMAP_OBSERVE = "tmap_hook_observe";
    public static final String KEY_TMAP_FORCE_OPPO = "tmap_force_oppo_strategy";
    public static final String KEY_TMAP_UNLOCK_APOLLO = "tmap_unlock_apollo";

    public static final String KEY_OPUSH_OBSERVE = "opush_hook_observe";
    public static final String KEY_OPUSH_DECRYPT_NON_CH1 = "opush_decrypt_non_ch1";

    public static final String KEY_MIPUSH_OBSERVE = "mipush_hook_observe";
    public static final String KEY_MIPUSH_PRESERVE_FOCUS = "mipush_preserve_focus_extras";
    public static final String KEY_MIPUSH_SPOOF_FOCUS_CAP = "mipush_spoof_focus_cap";

    public static final String KEY_CONFIG_VERSION = "config_version";

    private static final String PREF_NAME = "verifier_config";

    public final boolean hookObserve;
    public final boolean unlockDriveTraffic;
    public final boolean unlockFootRideTaxi;
    public final boolean unlockAjxBrand;
    public final boolean tmapObserve;
    public final boolean tmapForceOppo;
    public final boolean tmapUnlockApollo;
    public final boolean opushObserve;
    public final boolean opushDecryptNonCh1;
    public final boolean mipushObserve;
    public final boolean mipushPreserveFocus;
    public final boolean mipushSpoofFocusCap;
    public final long configVersion;

    public VerifierConfig(boolean hookObserve,
                          boolean unlockDriveTraffic,
                          boolean unlockFootRideTaxi,
                          boolean unlockAjxBrand,
                          boolean tmapObserve,
                          boolean tmapForceOppo,
                          boolean tmapUnlockApollo,
                          boolean opushObserve,
                          boolean opushDecryptNonCh1,
                          boolean mipushObserve,
                          boolean mipushPreserveFocus,
                          boolean mipushSpoofFocusCap,
                          long configVersion) {
        this.hookObserve = hookObserve;
        this.unlockDriveTraffic = unlockDriveTraffic;
        this.unlockFootRideTaxi = unlockFootRideTaxi;
        this.unlockAjxBrand = unlockAjxBrand;
        this.tmapObserve = tmapObserve;
        this.tmapForceOppo = tmapForceOppo;
        this.tmapUnlockApollo = tmapUnlockApollo;
        this.opushObserve = opushObserve;
        this.opushDecryptNonCh1 = opushDecryptNonCh1;
        this.mipushObserve = mipushObserve;
        this.mipushPreserveFocus = mipushPreserveFocus;
        this.mipushSpoofFocusCap = mipushSpoofFocusCap;
        this.configVersion = configVersion;
    }

    public boolean anyAmapHookEnabled() {
        return hookObserve || unlockDriveTraffic || unlockFootRideTaxi || unlockAjxBrand;
    }

    public boolean anyTmapHookEnabled() {
        return tmapObserve || tmapForceOppo || tmapUnlockApollo;
    }

    public boolean anyOpushHookEnabled() {
        return opushObserve || opushDecryptNonCh1;
    }

    public boolean anyMipushHookEnabled() {
        return mipushObserve || mipushPreserveFocus;
    }

    public boolean anyFocusCapHookEnabled() {
        return mipushSpoofFocusCap;
    }

    public boolean anyHookEnabled() {
        return anyAmapHookEnabled()
                || anyTmapHookEnabled()
                || anyOpushHookEnabled()
                || anyMipushHookEnabled()
                || anyFocusCapHookEnabled();
    }

    public Bundle toBundle() {
        Bundle b = new Bundle();
        b.putBoolean(KEY_HOOK_OBSERVE, hookObserve);
        b.putBoolean(KEY_UNLOCK_DRIVE_TRAFFIC, unlockDriveTraffic);
        b.putBoolean(KEY_UNLOCK_FOOT_RIDE_TAXI, unlockFootRideTaxi);
        b.putBoolean(KEY_UNLOCK_AJX_BRAND, unlockAjxBrand);
        b.putBoolean(KEY_TMAP_OBSERVE, tmapObserve);
        b.putBoolean(KEY_TMAP_FORCE_OPPO, tmapForceOppo);
        b.putBoolean(KEY_TMAP_UNLOCK_APOLLO, tmapUnlockApollo);
        b.putBoolean(KEY_OPUSH_OBSERVE, opushObserve);
        b.putBoolean(KEY_OPUSH_DECRYPT_NON_CH1, opushDecryptNonCh1);
        b.putBoolean(KEY_MIPUSH_OBSERVE, mipushObserve);
        b.putBoolean(KEY_MIPUSH_PRESERVE_FOCUS, mipushPreserveFocus);
        b.putBoolean(KEY_MIPUSH_SPOOF_FOCUS_CAP, mipushSpoofFocusCap);
        b.putLong(KEY_CONFIG_VERSION, configVersion);
        return b;
    }

    public static VerifierConfig fromBundle(Bundle b) {
        if (b == null) {
            return disabled();
        }
        return new VerifierConfig(
                b.getBoolean(KEY_HOOK_OBSERVE, false),
                b.getBoolean(KEY_UNLOCK_DRIVE_TRAFFIC, false),
                b.getBoolean(KEY_UNLOCK_FOOT_RIDE_TAXI, false),
                b.getBoolean(KEY_UNLOCK_AJX_BRAND, false),
                b.getBoolean(KEY_TMAP_OBSERVE, false),
                b.getBoolean(KEY_TMAP_FORCE_OPPO, false),
                b.getBoolean(KEY_TMAP_UNLOCK_APOLLO, false),
                b.getBoolean(KEY_OPUSH_OBSERVE, false),
                b.getBoolean(KEY_OPUSH_DECRYPT_NON_CH1, false),
                b.getBoolean(KEY_MIPUSH_OBSERVE, false),
                b.getBoolean(KEY_MIPUSH_PRESERVE_FOCUS, false),
                b.getBoolean(KEY_MIPUSH_SPOOF_FOCUS_CAP, false),
                b.getLong(KEY_CONFIG_VERSION, 0L)
        );
    }

    public static VerifierConfig disabled() {
        return new VerifierConfig(false, false, false, false, false, false, false, false, false, false, false, false, 0L);
    }

    public static VerifierConfig load(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        return new VerifierConfig(
                sp.getBoolean(KEY_HOOK_OBSERVE, false),
                sp.getBoolean(KEY_UNLOCK_DRIVE_TRAFFIC, false),
                sp.getBoolean(KEY_UNLOCK_FOOT_RIDE_TAXI, false),
                sp.getBoolean(KEY_UNLOCK_AJX_BRAND, false),
                sp.getBoolean(KEY_TMAP_OBSERVE, false),
                sp.getBoolean(KEY_TMAP_FORCE_OPPO, false),
                sp.getBoolean(KEY_TMAP_UNLOCK_APOLLO, false),
                sp.getBoolean(KEY_OPUSH_OBSERVE, false),
                sp.getBoolean(KEY_OPUSH_DECRYPT_NON_CH1, false),
                sp.getBoolean(KEY_MIPUSH_OBSERVE, false),
                sp.getBoolean(KEY_MIPUSH_PRESERVE_FOCUS, false),
                sp.getBoolean(KEY_MIPUSH_SPOOF_FOCUS_CAP, false),
                sp.getLong(KEY_CONFIG_VERSION, 1L)
        );
    }

    public static VerifierConfig setFlag(Context ctx, String key, boolean value) {
        SharedPreferences sp = prefs(ctx);
        long nextVer = sp.getLong(KEY_CONFIG_VERSION, 1L) + 1L;
        sp.edit()
                .putBoolean(key, value)
                .putLong(KEY_CONFIG_VERSION, nextVer)
                .apply();
        return load(ctx);
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx.getApplicationContext();
        return (app != null ? app : ctx).getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }
}
