package dev.miums.verifier;

import android.app.Application;

import dev.miums.verifier.model.RegistryStore;

/**
 * Application entry point for standalone MiUmsVerifier.
 */
public final class VerifierApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        RegistryStore.get(this);
    }
}
