package dev.miums.verifier;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import java.util.List;

import dev.miums.verifier.feed.FeedEnvelope;
import dev.miums.verifier.feed.FeedManager;
import dev.miums.verifier.model.RegistryStore;

/**
 * Application entry point for standalone MiUmsVerifier.
 */
public final class VerifierApp extends Application {
    private static final String TAG = "MiUmsVerifier";

    @Override
    public void onCreate() {
        super.onCreate();
        RegistryStore.get(this);
        registerPackageStopReceiver();
    }

    private void registerPackageStopReceiver() {
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_RESTARTED);
            filter.addDataScheme("package");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !Intent.ACTION_PACKAGE_RESTARTED.equals(intent.getAction())) {
                        return;
                    }
                    Uri data = intent.getData();
                    String pkg = data == null ? null : data.getSchemeSpecificPart();
                    if (!RegistryStore.AMAP_PKG.equals(pkg)) {
                        return;
                    }
                    List<FeedEnvelope> removed = FeedManager.get(VerifierApp.this)
                            .handlePackageForceStopped(pkg, "package_restarted");
                    Log.i(TAG, "package_restarted pkg=" + pkg + " removed=" + removed.size());
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(receiver, filter);
            }
        } catch (Throwable t) {
            Log.w(TAG, "registerPackageStopReceiver failed", t);
        }
    }
}
