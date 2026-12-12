package io.github.eliotcougar.ambletwin;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class MockLocationService extends Service {
    private static final String TAG = "Ambletwin";
    private static final String ACTION_APPLY = "io.github.eliotcougar.ambletwin.APPLY";
    private static final String ACTION_STOP = "io.github.eliotcougar.ambletwin.STOP";
    private static final String CHANNEL = "mock-location";
    static final String RESUME_SESSION = "resume_session";
    private static final String MOCK_PROVIDERS = "registered_mock_providers";
    private static final int NOTIFICATION_ID = 1;
    private static final long VISIBLE_FIX_INTERVAL_MS = 1000;
    private static final long MOVING_BACKGROUND_INTERVAL_MS = 2000;
    private static final long STILL_BACKGROUND_INTERVAL_MS = 5000;

    enum State { OFF, STARTING, ACTIVE, STOPPING }

    record PublishedFix(MockTarget target, Place point, SchedulePlan.Match scheduled, GeoCircle.Arc radiusPath) {}

    private static final List<Runnable> observers = new ArrayList<>();
    private static MockLocationService session;
    private static PlayServicesMock playServices;
    private static PublishedFix publishedFix;
    static State state = State.OFF;
    static int errorMessage;

    private final List<String> providers = new ArrayList<>();
    private final GpsVariation variation = new GpsVariation();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable nextFix = this::publishFix;
    private final AlarmManager.OnAlarmListener scheduleWake = this::publishScheduledFix;
    private final BroadcastReceiver clockAndScreen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_TIME_CHANGED.equals(action)) {
                checkedScheduleAt = null;
            } else {
                interactive = Intent.ACTION_SCREEN_ON.equals(action);
            }
            refreshNow();
        }
    };
    private LocationManager locationManager;
    private NotificationManager notificationManager;
    private AlarmManager alarms;
    private boolean interactive;
    private boolean foregroundStarted;
    private TerrainElevation elevation;
    private MockTarget manualTarget;
    private SchedulePlan schedule;
    private Instant checkedScheduleAt;
    private Instant nextBoundary;
    private Instant wakeAt;
    private SchedulePlan.Match cachedMatch;
    private MockTarget target;
    private String occurrenceId;
    private RadiusWalk radiusWalk;
    private long routeStart;
    private int bootCount;

    static void observe(Runnable observer) {
        observers.add(observer);
        observer.run();
        if (session != null) {
            session.refreshNow();
        }
    }

    static void removeObserver(Runnable observer) {
        observers.remove(observer);
    }

    static PublishedFix currentFixFor(MockTarget target) {
        return publishedFix != null && publishedFix.target().sameArea(target) ? publishedFix : null;
    }

    static boolean isRunning() {
        return state == State.ACTIVE;
    }

    static SchedulePlan.Match scheduledMatch() {
        return publishedFix == null ? null : publishedFix.scheduled();
    }

    private static void updateState(State next, int error) {
        state = next;
        errorMessage = error;
        if (!observers.isEmpty()) {
            for (Runnable observer : new ArrayList<>(observers)) {
                observer.run();
            }
        }
    }

    static boolean isSelected(Context context) {
        AppOpsManager appOps = context.getSystemService(AppOpsManager.class);
        String op = AppOpsManager.OPSTR_MOCK_LOCATION;
        String packageName = context.getPackageName();
        int mode = Build.VERSION.SDK_INT >= 29
                ? appOps.unsafeCheckOpNoThrow(op, Process.myUid(), packageName)
                : appOps.checkOpNoThrow(op, Process.myUid(), packageName);
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    static boolean locationEnabled(Context context) {
        if (Build.VERSION.SDK_INT >= 28) {
            return context.getSystemService(LocationManager.class).isLocationEnabled();
        }
        return Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF) != Settings.Secure.LOCATION_MODE_OFF;
    }

    static void resumeAfterUpdate(Context context) {
        if (state == State.OFF && resumeRequested(context)) {
            apply(context);
        }
    }

    private static boolean resumeRequested(Context context) {
        return Place.preferences(context).getBoolean(RESUME_SESSION, false);
    }

    private void rememberResumeRequest(boolean enabled) {
        if (enabled && resumeRequested(this)) {
            return;
        }
        var editor = Place.preferences(this).edit().putBoolean(RESUME_SESSION, enabled);
        if (!enabled) {
            RadiusWalk.clear(editor);
            RouteRun.clear(editor);
        }
        if (!editor.commit()) {
            Log.w(TAG, "Could not save the mock location session state");
        }
    }

    static void apply(Context context) {
        Intent intent = new Intent(context, MockLocationService.class).setAction(ACTION_APPLY);
        State previous = state;
        try {
            if (isRunning()) {
                context.startService(intent);
            } else {
                updateState(State.STARTING, 0);
                context.startForegroundService(intent);
            }
        } catch (IllegalStateException | SecurityException e) {
            Log.w(TAG, "Could not start the mock location service", e);
            updateState(previous, R.string.service_failed);
        }
    }

    static void stop(Context context) {
        State previous = state;
        updateState(State.STOPPING, 0);
        try {
            context.startService(new Intent(context, MockLocationService.class).setAction(ACTION_STOP));
        } catch (IllegalStateException | SecurityException e) {
            Log.w(TAG, "Could not stop the mock location service", e);
            updateState(previous, R.string.service_failed);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        session = this;
        locationManager = getSystemService(LocationManager.class);
        notificationManager = getSystemService(NotificationManager.class);
        alarms = getSystemService(AlarmManager.class);
        interactive = getSystemService(PowerManager.class).isInteractive();
        IntentFilter changes = new IntentFilter(Intent.ACTION_SCREEN_ON);
        changes.addAction(Intent.ACTION_SCREEN_OFF);
        changes.addAction(Intent.ACTION_TIME_CHANGED);
        registerReceiver(clockAndScreen, changes);
        elevation = new TerrainElevation(this);
        if (playServices == null) {
            playServices = new PlayServicesMock(this);
        }
        bootCount = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        NotificationChannel channel = new NotificationChannel(CHANNEL,
                getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW);
        notificationManager.createNotificationChannel(channel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            return stopSession(0);
        }
        if (intent == null && !resumeRequested(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        try {
            if (!foregroundStarted) {
                startAsForeground();
                foregroundStarted = true;
            }
            manualTarget = MockTarget.load(this);
            schedule = ScheduleStore.enabled(this) ? ScheduleStore.loadPlan(this) : null;
            if (schedule != null && (schedule.flexible() != null || schedule.drivePending)) {
                FlexibleRoads.prepare(this, false);
            }
            checkedScheduleAt = null;
            nextBoundary = null;
            cachedMatch = null;
            if (schedule == null && manualTarget == null) {
                return stopSession(R.string.service_failed);
            }
            handler.removeCallbacks(nextFix);
            publishFix();
            return foregroundStarted ? START_STICKY : START_NOT_STICKY;
        } catch (RuntimeException e) {
            Log.w(TAG, "Mock location service could not initialize", e);
            return stopSession(isSelected(this) ? R.string.service_failed
                    : R.string.permission_revoked);
        }
    }

    private void updateTarget(MockTarget selected, SchedulePlan.Match match) {
        String nextOccurrence = match == null ? null : match.occurrenceId();
        boolean areaChanged = !selected.sameArea(target);
        if (areaChanged || (selected.route() != null && !Objects.equals(occurrenceId, nextOccurrence))) {
            var editor = Place.preferences(this).edit();
            if (target == null && selected.isRadius()) {
                radiusWalk = RadiusWalk.restore(this, selected, bootCount, SystemClock.elapsedRealtime(), radiusInterval());
            } else if (areaChanged) {
                radiusWalk = null;
            }
            if (radiusWalk == null) {
                RadiusWalk.clear(editor);
            }
            if (target != null || selected.route() == null) {
                RouteRun.clear(editor);
            }
            editor.apply();
            if (selected.route() != null && (match == null || !match.slot().scheduledDrive())) {
                routeStart = RouteRun.begin(this, selected.route(), nextOccurrence, bootCount,
                        SystemClock.elapsedRealtime());
            }
        }
        target = selected;
        occurrenceId = nextOccurrence;
    }

    private void startAsForeground() {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification(State.STARTING),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification(State.STARTING));
        }
    }

    private void prepareProviders() {
        List<String> available = locationManager.getAllProviders();
        boolean network = available.contains(LocationManager.NETWORK_PROVIDER);
        boolean fused = available.contains("fused");
        Set<String> registering = new HashSet<>();
        registering.add(LocationManager.GPS_PROVIDER);
        if (network) {
            registering.add(LocationManager.NETWORK_PROVIDER);
        }
        if (fused) {
            registering.add("fused");
        }
        // Package replacement can kill the process without calling onDestroy.
        if (!Place.preferences(this).edit().putStringSet(MOCK_PROVIDERS, registering).commit()) {
            throw new IllegalStateException("Could not save mock provider registrations");
        }
        registerProvider(LocationManager.GPS_PROVIDER, false, Criteria.ACCURACY_FINE);
        if (network) {
            registerProvider(LocationManager.NETWORK_PROVIDER, true, Criteria.ACCURACY_COARSE);
        }
        if (fused) {
            registerProvider("fused", false, Criteria.ACCURACY_FINE);
        }
    }

    @SuppressLint("WrongConstant") // The legacy overload also accepts the equivalent Criteria constants.
    private void registerProvider(String provider, boolean requiresNetwork, int accuracy) {
        locationManager.addTestProvider(provider, requiresNetwork,
                LocationManager.GPS_PROVIDER.equals(provider), false, false,
                true, true, false, Criteria.POWER_LOW, accuracy);
        providers.add(provider);
        locationManager.setTestProviderEnabled(provider, true);
    }

    private void refreshNow() {
        if (foregroundStarted) {
            handler.removeCallbacks(nextFix);
            handler.post(nextFix);
        }
    }

    private void publishScheduledFix() {
        wakeAt = null;
        if (foregroundStarted) {
            handler.removeCallbacks(nextFix);
            publishFix();
        }
    }

    private SchedulePlan.Match scheduledTarget(Instant now) {
        if (schedule == null) {
            return null;
        }
        if (checkedScheduleAt == null || now.isBefore(checkedScheduleAt)
                || nextBoundary == null || !now.isBefore(nextBoundary)) {
            cachedMatch = schedule.targetAt(now);
            if (cachedMatch != null && !cachedMatch.picks().isEmpty()) {
                schedule.groupPicks().remember(this, cachedMatch.picks(), now);
            }
            FlexibleSchedule flexible = schedule.flexible();
            if (flexible != null) {
                flexible.queue(now);
                if (flexible.needsRoads(now) && !FlexibleRoads.preparing()) {
                    FlexibleRoads.prepare(this, false);
                }
            }
            nextBoundary = schedule.nextBoundaryAfter(now, cachedMatch);
            checkedScheduleAt = now;
        }
        return cachedMatch;
    }

    @SuppressLint("ScheduleExactAlarm") // Listener alarms are supported while the service is running; older Android may require fallback.
    private void updateScheduleWake(Instant boundary) {
        if (Objects.equals(wakeAt, boundary)) {
            return;
        }
        if (wakeAt != null) {
            alarms.cancel(scheduleWake);
        }
        wakeAt = boundary;
        if (boundary != null) {
            try {
                alarms.setExact(AlarmManager.RTC_WAKEUP, boundary.toEpochMilli(), TAG + ":schedule", scheduleWake, handler);
            } catch (SecurityException unavailable) {
                alarms.set(AlarmManager.RTC_WAKEUP, boundary.toEpochMilli(), TAG + ":schedule", scheduleWake, handler);
            }
        }
    }

    private void publishFix() {
        if (!isSelected(this)) {
            stopSession(R.string.permission_revoked);
            return;
        }
        if (!locationEnabled(this)) {
            stopSession(R.string.location_disabled);
            return;
        }
        try {
            SchedulePlan.Match match = scheduledTarget(Instant.now());
            if (schedule != null && match == null) {
                stopSession(R.string.schedule_add_to_start);
                return;
            }
            updateTarget(match == null ? manualTarget : match.slot().target(), match);
            boolean moving = publishPoint(match);
            long delay = interactive && !observers.isEmpty() ? VISIBLE_FIX_INTERVAL_MS
                    : moving ? MOVING_BACKGROUND_INTERVAL_MS : STILL_BACKGROUND_INTERVAL_MS;
            if (nextBoundary != null) {
                delay = Math.min(delay, Math.max(0, nextBoundary.toEpochMilli() - System.currentTimeMillis()));
            }
            if (radiusWalk != null) {
                long nextLeg = radiusWalk.startedAt() + radiusWalk.intervalMillis();
                delay = Math.min(delay, Math.max(0, nextLeg - SystemClock.elapsedRealtime()));
            }
            updateScheduleWake(interactive ? null : nextBoundary);
            handler.postDelayed(nextFix, delay);
        } catch (RuntimeException e) {
            Log.w(TAG, "Mock location service could not publish a fix", e);
            stopSession(isSelected(this) ? R.string.service_failed : R.string.permission_revoked);
        }
    }

    private boolean publishPoint(SchedulePlan.Match match) {
        if (providers.isEmpty()) {
            prepareProviders();
        }
        long time = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtimeNanos();
        long now = elapsed / 1_000_000;
        RoadRoute route = target.route();
        long routeElapsed = match != null && (match.slot().scheduledDrive() || match.slot().isGroup())
                ? Math.max(0, time - match.start().toEpochMilli()) : now - routeStart;
        Place point;
        float speed;
        GeoCircle.Arc walkPath = null;
        if (route != null) {
            point = route.positionAt(routeElapsed);
            speed = route.speedAt(routeElapsed);
        } else if (target.isRadius()) {
            if (match != null && match.isFlexible()) {
                RadiusWalk.Fix walk = RadiusWalk.timed(target, match.occurrenceId().hashCode(), radiusInterval(),
                        time - match.start().toEpochMilli(), match.end().toEpochMilli() - match.start().toEpochMilli());
                radiusWalk = null;
                point = walk.point();
                speed = walk.speed();
                walkPath = walk.path();
            } else {
                advanceRadiusWalk(now);
                point = radiusWalk.pointAt(now);
                speed = radiusWalk.speedAt(now);
                walkPath = radiusWalk.path();
            }
        } else {
            point = target.center();
            speed = variation.nextPointSpeed();
        }
        TerrainElevation.Sample altitude = elevation.sample(point);
        boolean moving = speed > 0 && (route != null || walkPath != null);
        if (altitude != null && moving) {
            if (route != null) {
                elevation.prefetch(route.positionAt(routeElapsed + 12_000));
            } else if (radiusWalk != null) {
                elevation.prefetch(radiusWalk.pointAt(now + 12_000));
            }
        }
        Location location = fix(point, speed, variation.nextHorizontalAccuracy(), altitude, time, elapsed);
        for (String provider : providers) {
            Location providerFix = new Location(location);
            providerFix.setProvider(provider);
            locationManager.setTestProviderLocation(provider, providerFix);
        }
        playServices.publish(location);
        PublishedFix next = new PublishedFix(target, point, match, walkPath);
        if (state != State.ACTIVE || !next.equals(publishedFix)) {
            boolean updateNotification = publishedFix == null || !target.equals(publishedFix.target())
                    || (route == null && (!target.isRadius() || !Objects.equals(next.radiusPath(), publishedFix.radiusPath())));
            publishedFix = next;
            refreshSession(updateNotification);
        }
        return moving;
    }

    private void refreshSession(boolean updateNotification) {
        if (state != State.ACTIVE) {
            rememberResumeRequest(true);
        }
        if (updateNotification) {
            notificationManager.notify(NOTIFICATION_ID, notification(State.ACTIVE));
        }
        updateState(State.ACTIVE, 0);
    }

    private void advanceRadiusWalk(long now) {
        long interval = radiusInterval();
        if (radiusWalk == null || radiusWalk.needsNewLeg(now, interval)) {
            Place start = radiusWalk == null ? GeoCircle.randomPoint(target.center(), target.radiusMeters())
                    : radiusWalk.pointAt(now);
            radiusWalk = RadiusWalk.begin(target, start, now, interval);
            radiusWalk.save(this, target, bootCount);
        }
    }

    private long radiusInterval() {
        return LocationLibrary.radiusIntervalMinutes(this) * 60_000L;
    }

    private Location fix(Place point, float speed, float accuracy, TerrainElevation.Sample altitude,
                         long time, long elapsed) {
        Location location = new Location(LocationManager.GPS_PROVIDER);
        location.setLatitude(point.latitude());
        location.setLongitude(point.longitude());
        location.setAccuracy(accuracy);
        location.setSpeed(speed);
        if (altitude != null) {
            float verticalAccuracy = 3 + 1.7f * accuracy;
            location.setAltitude(altitude.ellipsoid());
            location.setVerticalAccuracyMeters(verticalAccuracy);
            if (Build.VERSION.SDK_INT >= 34) {
                location.setMslAltitudeMeters(altitude.meanSeaLevel());
                location.setMslAltitudeAccuracyMeters(verticalAccuracy);
            }
        }
        location.setTime(time);
        location.setElapsedRealtimeNanos(elapsed);
        return location;
    }

    private Notification notification(State next) {
        String details = publishedFix == null ? null : publishedFix.target().route() == null
                ? publishedFix.point().coordinates() : publishedFix.target().center().title(this);
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, MockLocationService.class).setAction(ACTION_STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(next == State.ACTIVE
                        ? R.string.notification_title : R.string.notification_starting))
                .setContentText(details)
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stop).build())
                .build();
    }

    private int stopSession(int error) {
        rememberResumeRequest(false);
        releaseResources();
        stopForeground(STOP_FOREGROUND_REMOVE);
        updateState(State.OFF, error);
        stopSelf();
        return START_NOT_STICKY;
    }

    private void releaseResources() {
        foregroundStarted = false;
        handler.removeCallbacks(nextFix);
        updateScheduleWake(null);
        playServices.stop();
        removeProviders();
        clearTarget();
    }

    private void removeProviders() {
        var prefs = Place.preferences(this);
        Set<String> registered = new HashSet<>(prefs.getStringSet(MOCK_PROVIDERS, Collections.emptySet()));
        registered.addAll(providers);
        for (String provider : registered) {
            try {
                locationManager.removeTestProvider(provider);
            } catch (IllegalArgumentException | SecurityException e) {
                Log.d(TAG, "Android already removed the mock provider: " + provider);
            }
        }
        providers.clear();
        if (!registered.isEmpty()) {
            prefs.edit().remove(MOCK_PROVIDERS).apply();
        }
    }

    private void clearTarget() {
        target = null;
        occurrenceId = null;
        radiusWalk = null;
        publishedFix = null;
    }

    @Override
    public void onDestroy() {
        releaseResources();
        unregisterReceiver(clockAndScreen);
        if (session == this) {
            session = null;
        }
        elevation.close();
        if (state != State.OFF) {
            updateState(State.OFF, 0);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
