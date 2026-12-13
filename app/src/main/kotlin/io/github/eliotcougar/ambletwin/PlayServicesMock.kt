package io.github.eliotcougar.ambletwin

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices

/** Publishes the foreground service's fixes through the Google Play services location API. */
class PlayServicesMock(private val app: android.app.Application) {
    private enum class Operation {
        ENABLE,
        FIX,
        DISABLE,
    }

    private val client: FusedLocationProviderClient?
    private var latest: Location? = null
    private var running = false
    private var attemptedEnable = false
    private var mockMode = false
    private var inFlight = false
    private var retryAt = 0L

    init {
        var available: FusedLocationProviderClient? = null
        try {
            if (isAvailable(app)) {
                available = LocationServices.getFusedLocationProviderClient(app)
            }
        } catch (error: RuntimeException) {
            AppLog.d(error, "Google Play services location is unavailable")
        }
        client = available
    }

    fun publish(fix: Location) {
        if (client == null) {
            return
        }
        if (!hasPermission(app)) {
            if (running) {
                stop()
            }
            return
        }
        if (!running) {
            retryAt = 0
        }
        running = true
        latest = Location(fix).apply { provider = "fused" }
        advance()
    }

    fun stop() {
        running = false
        latest = null
        advance()
    }

    private fun advance() {
        if (client == null || inFlight) {
            return
        }
        if (!running) {
            if (attemptedEnable) {
                dispatch(Operation.DISABLE, null)
            }
            return
        }
        if (latest == null || SystemClock.elapsedRealtime() < retryAt) {
            return
        }
        if (!mockMode) {
            attemptedEnable = true
            dispatch(Operation.ENABLE, null)
        } else {
            val fix = latest
            latest = null
            dispatch(Operation.FIX, fix)
        }
    }

    private fun dispatch(operation: Operation, fix: Location?) {
        val client = this.client ?: return
        // Serialize mode transitions and keep only the latest fix while the binder is busy.
        inFlight = true
        try {
            val task =
                when (operation) {
                    Operation.ENABLE -> client.setMockMode(true)
                    Operation.FIX -> client.setMockLocation(requireNotNull(fix))
                    Operation.DISABLE -> client.setMockMode(false)
                }
            task.addOnCompleteListener({ result ->
                finish(operation, result.isSuccessful(), result.getException())
            })
        } catch (error: SecurityException) {
            // Permission can be revoked between the grant check and the binder call.
            finish(operation, false, error)
        } catch (error: RuntimeException) {
            finish(operation, false, error)
        }
    }

    private fun finish(operation: Operation, success: Boolean, error: Exception?) {
        inFlight = false
        if (operation == Operation.DISABLE) {
            attemptedEnable = false
            mockMode = false
        } else {
            mockMode = success
        }
        if (!success) {
            retryAt = SystemClock.elapsedRealtime() + RETRY_DELAY_MS
            AppLog.w(error, "Google fused mock location operation failed: %s", operation)
        } else if (operation != Operation.FIX) {
            AppLog.d("Google fused mock mode %s", if (mockMode) "enabled" else "disabled")
        }
        advance()
    }

    companion object {
        private const val RETRY_DELAY_MS: Long = 5000L

        fun isAvailable(context: Context): Boolean =
            GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) ==
                ConnectionResult.SUCCESS

        fun hasPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }
}
