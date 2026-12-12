package io.github.eliotcougar.ambletwin;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.os.SystemClock;
import android.util.Log;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailabilityLight;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.tasks.Task;

/** Publishes the foreground service's fixes through the Google Play services location API. */
final class PlayServicesMock {
    private static final String TAG = "Ambletwin";
    private static final long RETRY_DELAY_MS = 5000;

    private enum Operation { ENABLE, FIX, DISABLE }

    private final Context app;
    private final FusedLocationProviderClient client;
    private Location latest;
    private boolean running;
    private boolean attemptedEnable;
    private boolean mockMode;
    private boolean inFlight;
    private long retryAt;

    PlayServicesMock(Context context) {
        app = context.getApplicationContext();
        FusedLocationProviderClient available = null;
        try {
            if (isAvailable(app)) {
                available = LocationServices.getFusedLocationProviderClient(app);
            }
        } catch (RuntimeException error) {
            Log.d(TAG, "Google Play services location is unavailable", error);
        }
        client = available;
    }

    static boolean isAvailable(Context context) {
        return GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context)
                == ConnectionResult.SUCCESS;
    }

    static boolean hasPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    void publish(Location fix) {
        if (client == null) {
            return;
        }
        if (!hasPermission(app)) {
            if (running) {
                stop();
            }
            return;
        }
        if (!running) {
            retryAt = 0;
        }
        running = true;
        latest = new Location(fix);
        latest.setProvider("fused");
        advance();
    }

    void stop() {
        running = false;
        latest = null;
        advance();
    }

    private void advance() {
        if (client == null || inFlight) {
            return;
        }
        if (!running) {
            if (attemptedEnable) {
                dispatch(Operation.DISABLE, null);
            }
            return;
        }
        if (latest == null || SystemClock.elapsedRealtime() < retryAt) {
            return;
        }
        if (!mockMode) {
            attemptedEnable = true;
            dispatch(Operation.ENABLE, null);
        } else {
            Location fix = latest;
            latest = null;
            dispatch(Operation.FIX, fix);
        }
    }

    @SuppressLint("MissingPermission") // publish() checks the grant; disabling is also attempted if it was revoked.
    private void dispatch(Operation operation, Location fix) {
        // Serialize mode transitions and keep only the latest fix while the binder is busy.
        inFlight = true;
        try {
            Task<Void> task = switch (operation) {
                case ENABLE -> client.setMockMode(true);
                case FIX -> client.setMockLocation(fix);
                case DISABLE -> client.setMockMode(false);
            };
            task.addOnCompleteListener(result -> finish(operation, result.isSuccessful(), result.getException()));
        } catch (RuntimeException error) {
            finish(operation, false, error);
        }
    }

    private void finish(Operation operation, boolean success, Exception error) {
        inFlight = false;
        if (operation == Operation.DISABLE) {
            attemptedEnable = false;
            mockMode = false;
        } else {
            mockMode = success;
        }
        if (!success) {
            retryAt = SystemClock.elapsedRealtime() + RETRY_DELAY_MS;
            Log.w(TAG, "Google fused mock location operation failed: " + operation, error);
        } else if (operation != Operation.FIX) {
            Log.d(TAG, "Google fused mock mode " + (mockMode ? "enabled" : "disabled"));
        }
        advance();
    }
}
