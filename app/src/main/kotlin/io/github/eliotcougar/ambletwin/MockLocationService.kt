package io.github.eliotcougar.ambletwin

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import java.lang.ref.WeakReference
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class MockLocationService : Service() {
    enum class State {
        OFF,
        STARTING,
        ACTIVE,
        STOPPING,
    }

    data class PublishedFix(
        val target: MockTarget,
        val point: Place,
        val scheduled: SchedulePlan.Match?,
        val radiusPath: GeoCircle.Arc?,
    )

    private val providers = mutableListOf<String>()
    private val variation: GpsVariation = GpsVariation()
    private val handler: Handler = Handler(Looper.getMainLooper())
    private val nextFix: Runnable = Runnable(this::publishFix)
    private val scheduleWake: AlarmManager.OnAlarmListener =
        AlarmManager.OnAlarmListener(this::publishScheduledFix)
    private val clockAndScreen: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.getAction()
                if ((Intent.ACTION_TIME_CHANGED == action)) {
                    checkedScheduleAt = null
                } else {
                    interactive = (Intent.ACTION_SCREEN_ON == action)
                }
                refreshNow()
            }
        }
    private lateinit var locationManager: LocationManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var alarms: AlarmManager
    private var interactive = false
    private var foregroundStarted = false
    private lateinit var elevation: TerrainElevation
    private var manualTarget: MockTarget? = null
    private var schedule: SchedulePlan? = null
    private var checkedScheduleAt: Instant? = null
    private var nextBoundary: Instant? = null
    private var wakeAt: Instant? = null
    private var cachedMatch: SchedulePlan.Match? = null
    private var target: MockTarget? = null
    private var occurrenceId: String? = null
    private var radiusWalk: RadiusWalk? = null
    private var routeStart = 0L
    private var bootCount = 0

    private fun rememberResumeRequest(enabled: Boolean) {
        if (enabled && resumeRequested(this)) {
            return
        }
        val editor = Place.preferences(this).edit().putBoolean(RESUME_SESSION, enabled)
        if (!enabled) {
            RadiusWalk.clear(editor)
            RouteRun.clear(editor)
        }
        editor.commitOrElse { AppLog.w("Could not save the mock location session state") }
    }

    override fun onCreate() {
        super.onCreate()
        session = WeakReference(this)
        locationManager = getSystemService(LocationManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        alarms = getSystemService(AlarmManager::class.java)
        interactive = getSystemService(PowerManager::class.java).isInteractive()
        val changes = IntentFilter(Intent.ACTION_SCREEN_ON)
        changes.addAction(Intent.ACTION_SCREEN_OFF)
        changes.addAction(Intent.ACTION_TIME_CHANGED)
        registerReceiver(clockAndScreen, changes)
        elevation = TerrainElevation(this)
        if (playServices == null) {
            playServices = PlayServicesMock(application)
        }
        bootCount = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1)
        val channel =
            NotificationChannel(
                CHANNEL,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        notificationManager.createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            return stopSession(0)
        }
        if (intent == null && !resumeRequested(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            if (!foregroundStarted) {
                startAsForeground()
                foregroundStarted = true
            }
            manualTarget = MockTarget.load(this)
            schedule = (if (ScheduleStore.enabled(this)) ScheduleStore.loadPlan(this) else null)
            if (schedule?.let { it.flexible() != null || it.drivePending } == true) {
                FlexibleRoads.prepare(this, false)
            }
            checkedScheduleAt = null
            nextBoundary = null
            cachedMatch = null
            if (schedule == null && manualTarget == null) {
                return stopSession(R.string.service_failed)
            }
            handler.removeCallbacks(nextFix)
            publishFix()
            return if (foregroundStarted) START_STICKY else START_NOT_STICKY
        } catch (e: RuntimeException) {
            AppLog.w(e, "Mock location service could not initialize")
            return stopSession(
                (if (isSelected(this)) R.string.service_failed else R.string.permission_revoked)
            )
        }
    }

    private fun updateTarget(selected: MockTarget, match: SchedulePlan.Match?) {
        val nextOccurrence = match?.occurrenceId()
        val areaChanged = !selected.sameArea(target)
        if (areaChanged || (selected.route != null && occurrenceId != nextOccurrence)) {
            if (target == null && selected.isRadius()) {
                radiusWalk =
                    RadiusWalk.restore(
                        this,
                        selected,
                        bootCount,
                        SystemClock.elapsedRealtime(),
                        radiusInterval(),
                    )
            } else if (areaChanged) {
                radiusWalk = null
            }
            Place.preferences(this).edit {
                if (radiusWalk == null) RadiusWalk.clear(this)
                if (target != null || selected.route == null) RouteRun.clear(this)
            }
            if (selected.route != null && (match == null || !match.slot.scheduledDrive)) {
                routeStart =
                    RouteRun.begin(
                        this,
                        selected.route,
                        nextOccurrence,
                        bootCount,
                        SystemClock.elapsedRealtime(),
                    )
            }
        }
        target = selected
        occurrenceId = nextOccurrence
    }

    private fun startAsForeground() {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification(State.STARTING),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification(State.STARTING))
        }
    }

    @Suppress(
        "DEPRECATION"
    ) // The provider overload shared by Android 8 and later takes Criteria values.
    private fun prepareProviders() {
        val available = locationManager.getAllProviders()
        val network = available.contains(LocationManager.NETWORK_PROVIDER)
        val fused = available.contains("fused")
        val registering = hashSetOf<String>()
        registering.add(LocationManager.GPS_PROVIDER)
        if (network) {
            registering.add(LocationManager.NETWORK_PROVIDER)
        }
        if (fused) {
            registering.add("fused")
        }
        // Package replacement can kill the process without calling onDestroy.
        Place.preferences(this).edit().putStringSet(MOCK_PROVIDERS, registering).commitOrElse {
            error("Could not save mock provider registrations")
        }
        registerProvider(
            LocationManager.GPS_PROVIDER,
            false,
            android.location.Criteria.ACCURACY_FINE,
        )
        if (network) {
            registerProvider(
                LocationManager.NETWORK_PROVIDER,
                true,
                android.location.Criteria.ACCURACY_COARSE,
            )
        }
        if (fused) {
            registerProvider("fused", false, android.location.Criteria.ACCURACY_FINE)
        }
    }

    // Android 8 uses Criteria for the same numeric power constants.
    @Suppress("DEPRECATION")
    @SuppressLint("WrongConstant")
    private fun registerProvider(provider: String, requiresNetwork: Boolean, accuracy: Int) {
        locationManager.addTestProvider(
            provider,
            requiresNetwork,
            (LocationManager.GPS_PROVIDER == provider),
            false,
            false,
            true,
            true,
            false,
            android.location.Criteria.POWER_LOW,
            accuracy,
        )
        providers.add(provider)
        locationManager.setTestProviderEnabled(provider, true)
    }

    private fun refreshNow() {
        if (foregroundStarted) {
            handler.removeCallbacks(nextFix)
            handler.post(nextFix)
        }
    }

    private fun publishScheduledFix() {
        wakeAt = null
        if (foregroundStarted) {
            handler.removeCallbacks(nextFix)
            publishFix()
        }
    }

    private fun scheduledTarget(now: Instant): SchedulePlan.Match? {
        val schedule = this.schedule ?: return null
        if (
            checkedScheduleAt == null ||
                now.isBefore(checkedScheduleAt) ||
                nextBoundary == null ||
                !now.isBefore(nextBoundary)
        ) {
            val cachedMatch = schedule.targetAt(now)
            this.cachedMatch = cachedMatch
            if (cachedMatch != null && cachedMatch.picks.isNotEmpty()) {
                schedule.groupPicks().remember(this, cachedMatch.picks, now)
            }
            val flexible = schedule.flexible()
            if (flexible != null) {
                flexible.queue(now)
                if (flexible.needsRoads(now) && !FlexibleRoads.preparing()) {
                    FlexibleRoads.prepare(this, false)
                }
            }
            nextBoundary = schedule.nextBoundaryAfter(now, cachedMatch)
            checkedScheduleAt = now
        }
        return cachedMatch
    }

    private fun updateScheduleWake(boundary: Instant?) {
        if ((wakeAt == boundary)) {
            return
        }
        if (wakeAt != null) {
            alarms.cancel(scheduleWake)
        }
        wakeAt = boundary
        if (boundary != null) {
            try {
                alarms.setExact(
                    AlarmManager.RTC_WAKEUP,
                    boundary.toEpochMilli(),
                    AppLog.TAG + ":schedule",
                    scheduleWake,
                    handler,
                )
            } catch (unavailable: SecurityException) {
                alarms.set(
                    AlarmManager.RTC_WAKEUP,
                    boundary.toEpochMilli(),
                    AppLog.TAG + ":schedule",
                    scheduleWake,
                    handler,
                )
            }
        }
    }

    private fun publishFix() {
        if (!isSelected(this)) {
            stopSession(R.string.permission_revoked)
            return
        }
        if (!locationEnabled(this)) {
            stopSession(R.string.location_disabled)
            return
        }
        try {
            val match = scheduledTarget(Instant.now())
            if (schedule != null && match == null) {
                stopSession(R.string.schedule_add_to_start)
                return
            }
            updateTarget(match?.slot?.resolvedTarget ?: requireNotNull(manualTarget), match)
            val moving = publishPoint(match)
            val nextBoundary = this.nextBoundary
            val radiusWalk = this.radiusWalk
            var delay: Long =
                (if (interactive && updates.subscriptionCount.value > 0) VISIBLE_FIX_INTERVAL_MS
                else (if (moving) MOVING_BACKGROUND_INTERVAL_MS else STILL_BACKGROUND_INTERVAL_MS))
            if (nextBoundary != null) {
                delay =
                    minOf(delay, maxOf(0, nextBoundary.toEpochMilli() - System.currentTimeMillis()))
            }
            if (radiusWalk != null) {
                val nextLeg = radiusWalk.startedAt + radiusWalk.intervalMillis
                delay = minOf(delay, maxOf(0, nextLeg - SystemClock.elapsedRealtime()))
            }
            updateScheduleWake((if (interactive) null else nextBoundary))
            handler.postDelayed(nextFix, delay)
        } catch (e: RuntimeException) {
            AppLog.w(e, "Mock location service could not publish a fix")
            stopSession(
                (if (isSelected(this)) R.string.service_failed else R.string.permission_revoked)
            )
        }
    }

    private fun publishPoint(match: SchedulePlan.Match?): Boolean {
        val target = requireNotNull(this.target)
        if (providers.isEmpty()) {
            prepareProviders()
        }
        val time = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        val now = elapsed / 1_000_000
        val route = target.route
        val routeElapsed =
            (if (match != null && (match.slot.scheduledDrive || match.slot.isGroup()))
                maxOf(0, time - match.start.toEpochMilli())
            else now - routeStart)
        var point: Place
        var speed: Float
        var walkPath: GeoCircle.Arc? = null
        if (route != null) {
            point = route.positionAt(routeElapsed)
            speed = route.speedAt(routeElapsed)
        } else if (target.isRadius()) {
            if (match != null && match.isFlexible()) {
                val walk =
                    RadiusWalk.timed(
                        target,
                        match.occurrenceId().hashCode().toLong(),
                        radiusInterval(),
                        time - match.start.toEpochMilli(),
                        match.end.toEpochMilli() - match.start.toEpochMilli(),
                    )
                radiusWalk = null
                point = walk.point
                speed = walk.speed
                walkPath = walk.path
            } else {
                advanceRadiusWalk(now)
                val radiusWalk = requireNotNull(this.radiusWalk)
                point = radiusWalk.pointAt(now)
                speed = radiusWalk.speedAt(now)
                walkPath = radiusWalk.path
            }
        } else {
            point = target.center
            speed = variation.nextPointSpeed()
        }
        val altitude = elevation.sample(point)
        val moving = speed > 0 && (route != null || walkPath != null)
        if (altitude != null && moving) {
            if (route != null) {
                elevation.prefetch(route.positionAt(routeElapsed + 12_000))
            } else if (radiusWalk != null) {
                radiusWalk?.let { elevation.prefetch(it.pointAt(now + 12_000)) }
            }
        }
        val location =
            fix(point, speed, variation.nextHorizontalAccuracy(), altitude, time, elapsed)
        for (provider in providers) {
            val providerFix = Location(location)
            providerFix.setProvider(provider)
            locationManager.setTestProviderLocation(provider, providerFix)
        }
        playServices?.publish(location)
        val next = PublishedFix(target, point, match, walkPath)
        if (state != State.ACTIVE || next != publishedFix) {
            val last = publishedFix
            val updateNotification =
                last?.target != target ||
                    (route == null && (!target.isRadius() || next.radiusPath != last.radiusPath))
            publishedFix = next
            refreshSession(updateNotification)
        }
        return moving
    }

    private fun refreshSession(updateNotification: Boolean) {
        if (state != State.ACTIVE) {
            rememberResumeRequest(true)
        }
        if (updateNotification) {
            notificationManager.notify(NOTIFICATION_ID, notification(State.ACTIVE))
        }
        updateState(State.ACTIVE, 0)
    }

    private fun advanceRadiusWalk(now: Long) {
        val target = requireNotNull(target)
        val interval = radiusInterval()
        val walk = radiusWalk
        if (walk == null || walk.needsNewLeg(now, interval)) {
            val start =
                walk?.pointAt(now) ?: GeoCircle.randomPoint(target.center, target.radiusMeters)
            radiusWalk =
                RadiusWalk.begin(target, start, now, interval).also {
                    it.save(this, target, bootCount)
                }
        }
    }

    private fun radiusInterval(): Long = LocationLibrary.radiusIntervalMinutes(this) * 60_000L

    private fun fix(
        point: Place,
        speed: Float,
        accuracy: Float,
        altitude: TerrainElevation.Sample?,
        time: Long,
        elapsed: Long,
    ): Location {
        val location = Location(LocationManager.GPS_PROVIDER)
        location.setLatitude(point.latitude)
        location.setLongitude(point.longitude)
        location.setAccuracy(accuracy)
        location.setSpeed(speed)
        if (altitude != null) {
            val verticalAccuracy = 3 + 1.7f * accuracy
            location.setAltitude(altitude.ellipsoid)
            location.setVerticalAccuracyMeters(verticalAccuracy)
            if (Build.VERSION.SDK_INT >= 34) {
                location.setMslAltitudeMeters(altitude.meanSeaLevel)
                location.setMslAltitudeAccuracyMeters(verticalAccuracy)
            }
        }
        location.setTime(time)
        location.setElapsedRealtimeNanos(elapsed)
        return location
    }

    private fun notification(next: State): Notification {
        val publishedFix = Companion.publishedFix
        val details =
            (if (publishedFix == null) null
            else
                (if (publishedFix.target.route == null) publishedFix.point.coordinates()
                else publishedFix.target.center.title(this)))
        val flags = (PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java)
                    .addFlags((Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)),
                flags,
            )
        val stop =
            PendingIntent.getService(
                this,
                1,
                Intent(this, MockLocationService::class.java).setAction(ACTION_STOP),
                flags,
            )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                getString(
                    (if (next == State.ACTIVE) R.string.notification_title
                    else R.string.notification_starting)
                )
            )
            .setContentText(details)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    private fun stopSession(error: Int): Int {
        rememberResumeRequest(false)
        releaseResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        updateState(State.OFF, error)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun releaseResources() {
        foregroundStarted = false
        handler.removeCallbacks(nextFix)
        updateScheduleWake(null)
        playServices?.stop()
        removeProviders()
        clearTarget()
    }

    private fun removeProviders() {
        val prefs = Place.preferences(this)
        val registered: MutableSet<String> =
            prefs.getStringSet(MOCK_PROVIDERS, emptySet()).orEmpty().toMutableSet()
        registered.addAll(providers)
        for (provider in registered) {
            try {
                locationManager.removeTestProvider(provider)
            } catch (e: Exception) {
                if (e !is IllegalArgumentException && e !is SecurityException) throw e

                AppLog.d("Android already removed the mock provider: %s", provider)
            }
        }
        providers.clear()
        if (registered.isNotEmpty()) {
            prefs.edit { remove(MOCK_PROVIDERS) }
        }
    }

    private fun clearTarget() {
        target = null
        occurrenceId = null
        radiusWalk = null
        publishedFix = null
    }

    override fun onDestroy() {
        releaseResources()
        unregisterReceiver(clockAndScreen)
        if (session?.get() === this) {
            session = null
        }
        elevation.close()
        if (state != State.OFF) {
            updateState(State.OFF, 0)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    companion object {
        private const val ACTION_APPLY: String = "io.github.eliotcougar.ambletwin.APPLY"
        private const val ACTION_STOP: String = "io.github.eliotcougar.ambletwin.STOP"
        private const val CHANNEL: String = "mock-location"
        const val RESUME_SESSION: String = "resume_session"
        private const val MOCK_PROVIDERS: String = "registered_mock_providers"
        private const val NOTIFICATION_ID: Int = 1
        private const val VISIBLE_FIX_INTERVAL_MS: Long = 1000L
        private const val MOVING_BACKGROUND_INTERVAL_MS: Long = 2000L
        private const val STILL_BACKGROUND_INTERVAL_MS: Long = 5000L
        // Only a started Compose host collects this flow. No activity references are kept by the
        // service.
        private val updates = MutableStateFlow(Playback(State.OFF, 0, null))
        val playback = updates.asStateFlow()
        val state: State
            get() = updates.value.state

        private var session: WeakReference<MockLocationService>? = null
        private var playServices: PlayServicesMock? = null
        private var publishedFix: PublishedFix? = null

        fun refreshVisibleSession() {
            session?.get()?.refreshNow()
        }

        fun isRunning(): Boolean = state == State.ACTIVE

        private fun updateState(next: State, error: Int) {
            updates.value = Playback(next, error, publishedFix)
        }

        @Suppress("DEPRECATION")
        fun isSelected(context: Context): Boolean {
            val appOps = context.getSystemService(AppOpsManager::class.java)
            val op = AppOpsManager.OPSTR_MOCK_LOCATION
            val packageName = context.getPackageName()
            val mode =
                (if (Build.VERSION.SDK_INT in 29..35)
                    appOps.unsafeCheckOpNoThrow(op, Process.myUid(), packageName)
                else appOps.checkOpNoThrow(op, Process.myUid(), packageName))
            return mode == AppOpsManager.MODE_ALLOWED
        }

        @Suppress("DEPRECATION") // LOCATION_MODE is needed on Android 8.
        fun locationEnabled(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 28) {
                return context.getSystemService(LocationManager::class.java).isLocationEnabled()
            }
            return Settings.Secure.getInt(
                context.getContentResolver(),
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF,
            ) != Settings.Secure.LOCATION_MODE_OFF
        }

        fun resumeAfterUpdate(context: Context) {
            if (state == State.OFF && resumeRequested(context)) {
                apply(context)
            }
        }

        private fun resumeRequested(context: Context): Boolean =
            Place.preferences(context).getBoolean(RESUME_SESSION, false)

        fun apply(context: Context) {
            val intent = Intent(context, MockLocationService::class.java).setAction(ACTION_APPLY)
            val previous = state
            try {
                if (isRunning()) {
                    context.startService(intent)
                } else {
                    updateState(State.STARTING, 0)
                    context.startForegroundService(intent)
                }
            } catch (e: Exception) {
                if (e !is IllegalStateException && e !is SecurityException) throw e

                AppLog.w(e, "Could not start the mock location service")
                updateState(previous, R.string.service_failed)
            }
        }

        fun stop(context: Context) {
            val previous = state
            updateState(State.STOPPING, 0)
            try {
                context.startService(
                    Intent(context, MockLocationService::class.java).setAction(ACTION_STOP)
                )
            } catch (e: Exception) {
                if (e !is IllegalStateException && e !is SecurityException) throw e

                AppLog.w(e, "Could not stop the mock location service")
                updateState(previous, R.string.service_failed)
            }
        }
    }
}
