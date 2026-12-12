package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Controls the optional map layer independently of the selected location and playback. */
final class WeekRoutePreview {
    static final String ENABLED = "show_week_routes";
    private static final String FILTER = "week_route_day";

    private final Activity activity;
    private final MapPicker map;
    private final View bar;
    private final TextView filter;
    private final View fit;
    private final DateTimeFormatter dateFormat;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> task;
    private int generation;
    private boolean enabled;
    private boolean editing;
    private boolean started;
    private boolean fitOnLoad = true;
    private LocalDate selected;
    private WeekRoutes week;
    private Set<String> displayed = Set.of();

    WeekRoutePreview(Activity activity, MapPicker map, View bar, TextView filter, View fit, Bundle state) {
        this.activity = activity;
        this.map = map;
        this.bar = bar;
        this.filter = filter;
        this.fit = fit;
        dateFormat = DateTimeFormatter.ofPattern("EEE, MMM d",
                activity.getResources().getConfiguration().getLocales().get(0));
        enabled = Place.preferences(activity).getBoolean(ENABLED, false);
        if (state != null && state.containsKey(FILTER)) selected = LocalDate.ofEpochDay(state.getLong(FILTER));
        filter.setOnClickListener(v -> chooseDate());
        fit.setOnClickListener(v -> map.fitWeek());
        bar.setVisibility(View.GONE);
    }

    boolean enabled() { return enabled; }
    boolean showingPaths() { return !displayed.isEmpty(); }

    void setEnabled(boolean show) {
        enabled = show;
        Place.preferences(activity).edit().putBoolean(ENABLED, show).apply();
        selected = null;
        fitOnLoad = show;
        refresh();
    }

    void setEditing(boolean editing) {
        this.editing = editing;
        if (enabled) refresh();
    }

    void start() { started = true; }

    void stop() {
        started = false;
        cancel();
    }

    void destroy() {
        cancel();
        worker.shutdownNow();
    }

    void save(Bundle state) {
        if (selected != null) state.putLong(FILTER, selected.toEpochDay());
    }

    void tick() {
        if (week != null && !Instant.now().isBefore(week.refreshAt())) refresh();
    }

    private void cancel() {
        generation++;
        if (task != null) task.cancel(true);
        task = null;
    }

    void refresh() {
        if (!enabled || editing) {
            cancel();
            week = null;
            displayed = Set.of();
            if (bar.getVisibility() == View.VISIBLE) {
                bar.setVisibility(View.GONE);
                map.showWeek(null, false);
            }
            return;
        }
        if (!started) return;
        bar.setVisibility(View.VISIBLE);
        if (week == null) {
            filter.setText(R.string.week_routes_loading);
            filter.setEnabled(false);
            fit.setVisibility(View.GONE);
        }
        load(null);
    }

    private void load(WeekRoutes snapshot) {
        cancel();
        int request = generation;
        LocalDate date = selected;
        Set<String> previous = displayed;
        Context context = activity.getApplicationContext();
        task = worker.submit(() -> {
            try {
                // SchedulePlan owns mutable caches. Never share the UI or service plan with this thread.
                var data = snapshot != null ? snapshot
                        : WeekRoutes.collect(ScheduleStore.loadPlan(context), Instant.now());
                if (Thread.currentThread().isInterrupted()) return;
                LocalDate day = data.forDate(date) == null ? null : date;
                var drives = data.forDate(day);
                Set<String> ids = new HashSet<>();
                for (RoadRoute route : drives.paths()) ids.add(route.id());
                boolean changed = !previous.equals(ids);
                var paths = changed ? MapPicker.WeekPaths.build(drives.paths()) : null;
                activity.runOnUiThread(() -> {
                    if (generation != request) return;
                    task = null;
                    week = data;
                    selected = day;
                    displayed = ids;
                    if (changed) map.showWeek(paths, fitOnLoad);
                    else if (fitOnLoad) map.fitWeek();
                    if (showingPaths()) fitOnLoad = false;
                    fit.setVisibility(showingPaths() ? View.VISIBLE : View.GONE);
                    boolean hasDrives = data.all().count() > 0;
                    filter.setEnabled(hasDrives);
                    if (hasDrives) {
                        filter.setText(activity.getString(R.string.week_routes_select, label(data, day)));
                    } else if (data.missingRoads()) {
                        filter.setText(FlexibleRoads.preparing() ? R.string.flex_roads_preparing : R.string.flex_roads_needed);
                    } else {
                        filter.setText(R.string.week_routes_empty);
                    }
                });
            } catch (RuntimeException failure) {
                if (Thread.currentThread().isInterrupted()) return;
                Log.w("WeekRoutePreview", "Unable to load the week", failure);
                activity.runOnUiThread(() -> {
                    if (generation != request) return;
                    task = null;
                    week = null;
                    displayed = Set.of();
                    map.showWeek(null, false);
                    filter.setText(R.string.week_routes_error);
                    filter.setEnabled(false);
                    fit.setVisibility(View.GONE);
                });
            }
        });
    }

    private String label(WeekRoutes data, LocalDate date) {
        int count = data.forDate(date).count();
        String title = date == null ? activity.getString(R.string.week_routes_all) : dateFormat.format(date);
        String drives = activity.getResources().getQuantityString(R.plurals.week_route_count, count, count);
        return activity.getString(R.string.week_routes_filter, title, drives);
    }

    private void chooseDate() {
        if (week == null) return;
        LocalDate today = week.today();
        String[] items = new String[WeekRoutes.DAYS + 1];
        items[0] = label(week, null);
        int checked = 0;
        for (int i = 1; i < items.length; i++) {
            LocalDate day = today.plusDays(i - 1);
            items[i] = label(week, day);
            if (day.equals(selected)) checked = i;
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.week_routes_title)
                .setSingleChoiceItems(items, checked, (dialog, index) -> {
                    dialog.dismiss();
                    selected = index == 0 ? null : today.plusDays(index - 1);
                    fitOnLoad = true;
                    // Do not reuse a stale snapshot if the schedule changed with this dialog open.
                    load(task == null ? week : null);
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }
}
