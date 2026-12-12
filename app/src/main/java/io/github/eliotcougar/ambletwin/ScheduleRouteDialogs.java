package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.util.Log;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

final class ScheduleRouteDialogs {
    private record Coordinates(double latitude, double longitude) {
        Coordinates(Place point) { this(point.latitude(), point.longitude()); }
    }

    private record Endpoints(Coordinates from, Coordinates to) {}
    private record Segment(Place from, Place to) {}

    private ScheduleRouteDialogs() {}

    static void choose(Activity activity, ExecutorService worker, List<SchedulePlan.AdjacentPoints> pairs,
                       Map<SchedulePlan.PairId, SchedulePlan.Drive> drives, Runnable onSaved) {
        String[] names = new String[pairs.size()];
        for (int index = 0; index < pairs.size(); index++) {
            SchedulePlan.AdjacentPoints pair = pairs.get(index);
            names[index] = activity.getString(R.string.schedule_drive_choice,
                    pair.from().name(),
                    ScheduleDialogs.formatTime(activity, pair.from().entry().endMinute()),
                    pair.to().name(),
                    ScheduleDialogs.formatTime(activity, pair.to().entry().startMinute()),
                    ScheduleDialogs.describeDays(activity, pair.startDays()));
        }
        new AlertDialog.Builder(activity).setTitle(R.string.schedule_drive_choose)
                .setItems(names, (dialog, which) -> {
                    SchedulePlan.AdjacentPoints pair = pairs.get(which);
                    generate(activity, worker, pair, drives.get(pair.id()), onSaved);
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void generate(Activity activity, ExecutorService worker, SchedulePlan.AdjacentPoints pair,
                                 SchedulePlan.Drive existing, Runnable onSaved) {
        boolean groupDrive = pair.from().isGroup() || pair.to().isGroup();
        List<RoadRoute> saved = groupDrive && existing != null ? existing.variants() : Collections.emptyList();
        Map<Endpoints, Segment> segments = new LinkedHashMap<>();
        List<MockTarget> destinations = pair.to().options();
        for (MockTarget from : pair.from().options()) {
            Place origin = SchedulePlan.departurePoint(from);
            for (MockTarget to : destinations) {
                if (!origin.sameCoordinates(to.center()) && (saved.isEmpty() || existing.path(origin, to.center()) == null)) {
                    segments.putIfAbsent(new Endpoints(new Coordinates(origin), new Coordinates(to.center())),
                            new Segment(origin, to.center()));
                }
            }
        }
        AlertDialog progress = new AlertDialog.Builder(activity).setMessage(R.string.route_generating)
                .setNegativeButton(android.R.string.cancel, null).show();
        Future<?> request = worker.submit(() -> {
            // Keep existing paths available to visits whose members are already locked in.
            List<RoadRoute> routes = new ArrayList<>(saved);
            int message = 0;
            try {
                for (Segment segment : segments.values()) {
                    if (groupDrive) {
                        int step = routes.size() - saved.size() + 1;
                        activity.runOnUiThread(() -> progress.setMessage(activity.getString(
                                R.string.group_drive_progress, step, segments.size())));
                    }
                    RoadRoute route = RoadRouter.generate(segment.from(), segment.to());
                    if (route == null) {
                        message = groupDrive ? R.string.group_drive_no_route : R.string.route_not_found;
                        break;
                    }
                    routes.add(route);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | JSONException | IllegalArgumentException failure) {
                Log.w("Ambletwin", "Could not generate the scheduled drive", failure);
                message = R.string.route_failed;
            }
            if (routes.isEmpty() && message == 0) {
                message = R.string.schedule_drive_changed;
            }
            int status = message;
            activity.runOnUiThread(() -> {
                if (!progress.isShowing() || activity.isDestroyed() || activity.isFinishing()) {
                    return;
                }
                int error = status != 0 ? status : groupDrive ? ScheduleStore.addGroupDrive(activity, pair, routes)
                        : ScheduleStore.addDrive(activity, pair, routes.get(0));
                progress.dismiss();
                if (error == 0) {
                    onSaved.run();
                } else {
                    new AlertDialog.Builder(activity).setMessage(error)
                            .setPositiveButton(android.R.string.ok, null).show();
                }
            });
        });
        progress.setOnDismissListener(dialog -> request.cancel(true));
    }

    static void remove(Activity activity, SchedulePlan.Drive drive, Runnable onRemoved) {
        new AlertDialog.Builder(activity).setTitle(R.string.schedule_drive_remove)
                .setMessage(drive.hasVariants() ? R.string.group_drive_remove_help : R.string.schedule_drive_remove_help)
                .setPositiveButton(R.string.schedule_drive_remove_action, (dialog, which) -> {
                    ScheduleStore.removeDrive(activity, drive.id());
                    onRemoved.run();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }
}
