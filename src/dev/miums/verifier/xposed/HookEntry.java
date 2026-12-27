package dev.miums.verifier.xposed;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;

import java.util.concurrent.atomic.AtomicBoolean;

import dev.miums.verifier.model.RegistryStore;
import dev.miums.verifier.model.VerifierConfig;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * libxposed API 101/102 module entry point.
 * Targets ONLY main processes of com.autonavi.minimap, com.tencent.map, and com.coloros.mcs.
 * When an app's toggles are all OFF (default Zero-Hook mode), stays completely passive
 * without loading libdexkit.so or hooking any business classes for that app.
 */
public final class HookEntry extends XposedModule {

    private static final AtomicBoolean AMAP_ATTACH_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean AMAP_HANDLED = new AtomicBoolean(false);
    private static final AtomicBoolean TMAP_CREATE_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean TMAP_HANDLED = new AtomicBoolean(false);
    private static final AtomicBoolean OPUSH_CREATE_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean OPUSH_HANDLED = new AtomicBoolean(false);
    private static final AtomicBoolean MIPUSH_CREATE_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean MIPUSH_HANDLED = new AtomicBoolean(false);
    private static final AtomicBoolean FOCUS_CAP_CREATE_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean FOCUS_CAP_HANDLED = new AtomicBoolean(false);
    private static volatile String sProcessName = "";

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        Xp.init(this, null);
        sProcessName = param.getProcessName() == null ? "" : param.getProcessName();
        Xp.log("onModuleLoaded proc=" + sProcessName
                + " fw=" + getFrameworkName() + " api=" + getApiVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        handlePackage(param.getPackageName(), param.getClassLoader(), param.getApplicationInfo());
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        handlePackage(param.getPackageName(), param.getDefaultClassLoader(), param.getApplicationInfo());
    }

    private void handlePackage(String pkg, final ClassLoader cl, ApplicationInfo appInfo) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        if (RegistryStore.AMAP_PKG.equals(pkg)) {
            if (!isMainProcess(RegistryStore.AMAP_PKG)) {
                return;
            }
            handleAmap(cl);
        } else if (RegistryStore.TMAP_PKG.equals(pkg)) {
            if (!isMainProcess(RegistryStore.TMAP_PKG)) {
                return;
            }
            handleTencentMap(cl);
        } else if (RegistryStore.OPUSH_PKG.equals(pkg)) {
            if (!isMainProcess(RegistryStore.OPUSH_PKG)) {
                return;
            }
            handleOpush(cl);
        } else if (RegistryStore.MIPUSH_PKG.equals(pkg)) {
            if (!isMainProcess(RegistryStore.MIPUSH_PKG)) {
                return;
            }
            handleMipush(cl);
        } else if (isFocusCapCandidate(pkg)) {
            if (!isMainProcess(pkg)) {
                return;
            }
            handleThirdPartyFocusCap(pkg, cl);
        }
    }

    private boolean isFocusCapCandidate(String pkg) {
        return !"dev.miums.verifier".equals(pkg)
                && !"android".equals(pkg)
                && !"com.android.systemui".equals(pkg)
                && !RegistryStore.OPUSH_PKG.equals(pkg)
                && !RegistryStore.MIPUSH_PKG.equals(pkg);
    }

    private boolean isMainProcess(String targetPkg) {
        String proc = sProcessName;
        return proc == null || proc.isEmpty() || targetPkg.equals(proc);
    }

    private void handleAmap(final ClassLoader cl) {
        Xp.setAppClassLoader(cl);
        if (!AMAP_ATTACH_HOOKED.compareAndSet(false, true)) {
            return;
        }
        Xp.hookMethod(Application.class, "attachBaseContext", new Class<?>[]{Context.class},
                new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        if (!AMAP_HANDLED.compareAndSet(false, true)) {
                            return result;
                        }
                        try {
                            Context base = (Context) chain.getArg(0);
                            if (base == null) {
                                return result;
                            }
                            Context appCtx = base.getApplicationContext();
                            if (appCtx == null) {
                                appCtx = base;
                            }
                            VerifierConfig cfg = AmapHooks.fetchConfig(appCtx);
                            if (cfg.anyFocusCapHookEnabled()) {
                                FocusCapHooks.install(appCtx, RegistryStore.AMAP_PKG, sProcessName, cfg);
                            }
                            if (!cfg.anyAmapHookEnabled()) {
                                Xp.log("[AMAP] Zero-Hook standby (all toggles OFF or verifier unreachable)");
                                AmapHooks.reportHeartbeatAsync(appCtx, sProcessName,
                                        "STANDBY_ZERO_HOOK", "SKIPPED_ZERO_HOOK", "{}");
                                return result;
                            }
                            AmapHooks.install(appCtx, cl, HookEntry.this, sProcessName, cfg);
                        } catch (Throwable t) {
                            Xp.warn("[AMAP] attachBaseContext after failed", t);
                        }
                        return result;
                    }
                });
    }

    private void handleTencentMap(final ClassLoader cl) {
        Xp.setAppClassLoader(cl);
        if (!TMAP_CREATE_HOOKED.compareAndSet(false, true)) {
            return;
        }
        // MapApplicationReal extends TinkerApplication, which initializes its ClassLoader
        // in onBaseContextAttached() after super.attachBaseContext(); hook Application.onCreate()
        // so we capture the active Tinker ClassLoader cleanly.
        Xp.hookMethod(Application.class, "onCreate", new Class<?>[0],
                new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        if (!(chain.getThisObject() instanceof Application)) {
                            return result;
                        }
                        if (!TMAP_HANDLED.compareAndSet(false, true)) {
                            return result;
                        }
                        try {
                            Application app = (Application) chain.getThisObject();
                            Context appCtx = app.getApplicationContext();
                            if (appCtx == null) {
                                appCtx = app;
                            }
                            ClassLoader activeCl = app.getClassLoader() != null ? app.getClassLoader() : cl;
                            Xp.setAppClassLoader(activeCl);
                            VerifierConfig cfg = TencentMapHooks.fetchConfig(appCtx);
                            if (cfg.anyFocusCapHookEnabled()) {
                                FocusCapHooks.install(appCtx, RegistryStore.TMAP_PKG, sProcessName, cfg);
                            }
                            if (!cfg.anyTmapHookEnabled()) {
                                Xp.log("[TMAP] Zero-Hook standby (all toggles OFF or verifier unreachable)");
                                TencentMapHooks.reportHeartbeatAsync(appCtx, sProcessName,
                                        "STANDBY_ZERO_HOOK", "SKIPPED_ZERO_HOOK", "{}");
                                return result;
                            }
                            TencentMapHooks.install(appCtx, activeCl, HookEntry.this, sProcessName, cfg);
                        } catch (Throwable t) {
                            Xp.warn("[TMAP] onCreate after failed", t);
                        }
                        return result;
                    }
                });
    }

    private void handleOpush(final ClassLoader cl) {
        Xp.setAppClassLoader(cl);
        if (!OPUSH_CREATE_HOOKED.compareAndSet(false, true)) {
            return;
        }
        Xp.hookMethod(Application.class, "onCreate", new Class<?>[0],
                new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        if (!(chain.getThisObject() instanceof Application)) {
                            return result;
                        }
                        if (!OPUSH_HANDLED.compareAndSet(false, true)) {
                            return result;
                        }
                        try {
                            Application app = (Application) chain.getThisObject();
                            Context appCtx = app.getApplicationContext();
                            if (appCtx == null) {
                                appCtx = app;
                            }
                            ClassLoader activeCl = app.getClassLoader() != null ? app.getClassLoader() : cl;
                            Xp.setAppClassLoader(activeCl);
                            VerifierConfig cfg = OPushHooks.fetchConfig(appCtx);
                            if (!cfg.anyOpushHookEnabled()) {
                                Xp.log("[OPUSH] Zero-Hook standby (all toggles OFF or verifier unreachable)");
                                OPushHooks.reportHeartbeatAsync(appCtx, sProcessName,
                                        "STANDBY_ZERO_HOOK", "SKIPPED_ZERO_HOOK", "{}");
                                return result;
                            }
                            OPushHooks.install(appCtx, activeCl, HookEntry.this, sProcessName, cfg);
                        } catch (Throwable t) {
                            Xp.warn("[OPUSH] onCreate after failed", t);
                        }
                        return result;
                    }
                });
    }

    private void handleMipush(final ClassLoader cl) {
        Xp.setAppClassLoader(cl);
        if (!MIPUSH_CREATE_HOOKED.compareAndSet(false, true)) {
            return;
        }
        Xp.hookMethod(Application.class, "onCreate", new Class<?>[0],
                new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        if (!(chain.getThisObject() instanceof Application)) {
                            return result;
                        }
                        if (!MIPUSH_HANDLED.compareAndSet(false, true)) {
                            return result;
                        }
                        try {
                            Application app = (Application) chain.getThisObject();
                            Context appCtx = app.getApplicationContext();
                            if (appCtx == null) {
                                appCtx = app;
                            }
                            ClassLoader activeCl = app.getClassLoader() != null ? app.getClassLoader() : cl;
                            Xp.setAppClassLoader(activeCl);
                            VerifierConfig cfg = MiPushHooks.fetchConfig(appCtx);
                            if (!cfg.anyMipushHookEnabled()) {
                                Xp.log("[MIPUSH] Zero-Hook standby (all toggles OFF or verifier unreachable)");
                                MiPushHooks.reportHeartbeatAsync(appCtx, sProcessName,
                                        "STANDBY_ZERO_HOOK", "SKIPPED_ZERO_HOOK", "{}");
                                return result;
                            }
                            MiPushHooks.install(appCtx, activeCl, HookEntry.this, sProcessName, cfg);
                        } catch (Throwable t) {
                            Xp.warn("[MIPUSH] onCreate after failed", t);
                        }
                        return result;
                    }
                });
    }

    private void handleThirdPartyFocusCap(final String pkg, final ClassLoader cl) {
        Xp.setAppClassLoader(cl);
        if (!FOCUS_CAP_CREATE_HOOKED.compareAndSet(false, true)) {
            return;
        }
        Xp.hookMethod(Application.class, "onCreate", new Class<?>[0],
                new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        if (!(chain.getThisObject() instanceof Application)) {
                            return result;
                        }
                        if (!FOCUS_CAP_HANDLED.compareAndSet(false, true)) {
                            return result;
                        }
                        try {
                            Application app = (Application) chain.getThisObject();
                            Context appCtx = app.getApplicationContext();
                            if (appCtx == null) {
                                appCtx = app;
                            }
                            VerifierConfig cfg = FocusCapHooks.fetchConfig(appCtx);
                            if (!cfg.anyFocusCapHookEnabled()) {
                                // Stay completely silent in Zero-Hook standby for third-party apps.
                                return result;
                            }
                            FocusCapHooks.install(appCtx, pkg, sProcessName, cfg);
                        } catch (Throwable t) {
                            Xp.warn("[FOCUS_CAP] onCreate after failed pkg=" + pkg, t);
                        }
                        return result;
                    }
                });
    }
}
