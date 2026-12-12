package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;

import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;

final class LocationRemoval {
    private LocationRemoval() {}

    static void confirm(Activity activity, String id, Runnable done) {
        var locations = LocationLibrary.entries(activity);
        var byId = new HashMap<String, LocationLibrary.Entry>();
        for (var entry : locations) byId.put(entry.id(), entry);
        var original = byId.get(id);
        if (original == null) return;

        List<String> uses = new ArrayList<>();
        boolean home = id.equals(FlexibleStore.home(activity));
        boolean siteOnly = home;
        boolean member = false;
        boolean scheduled = false;
        boolean driveRoute = false;
        var removed = new HashSet<String>();
        removed.add(id);
        if (home) uses.add(activity.getString(R.string.dependent_home));
        for (var entry : locations) {
            if (entry.group() == null || !entry.group().ids().contains(id)) continue;
            member = true;
            uses.add(activity.getString(R.string.dependent_group, entry.name()));
            if (entry.members(byId).size() == 1) removed.add(entry.id());
        }
        for (var item : DayChanges.load(activity).edits.entrySet()) {
            var change = item.getValue();
            boolean datedFixed = change.fixed() != null && removed.contains(change.fixed().locationId());
            boolean datedVisit = change.visit() != null && removed.contains(change.visit().location());
            boolean datedAfter = change.visit() != null && removed.contains(change.visit().afterLocation());
            if (datedFixed || datedVisit || datedAfter) {
                scheduled |= datedFixed;
                siteOnly |= datedAfter;
                uses.add(activity.getString(R.string.day_dependency, RoutineControls.date(activity, item.getKey().day())));
            }
        }
        var fixed = new HashSet<String>();
        for (var interval : ScheduleStore.entries(activity)) {
            if (!removed.contains(interval.locationId())) continue;
            scheduled |= id.equals(interval.locationId());
            fixed.add(interval.id());
            uses.add(activity.getString(R.string.dependent_fixed, byId.get(interval.locationId()).name() + " · "
                    + ScheduleDialogs.formatTime(activity, interval.startMinute()) + " – "
                    + ScheduleDialogs.formatTime(activity, interval.endMinute())));
        }
        for (var drive : ScheduleStore.loadFixedPlan(activity).drives().values()) {
            boolean route = drive.route().entry().id().equals(id);
            if (route || fixed.contains(drive.id().from()) || fixed.contains(drive.id().to())) {
                uses.add(activity.getString(R.string.dependent_drive, drive.route().name()));
            }
            driveRoute |= route;
        }
        for (var visit : FlexibleStore.visits(activity)) {
            if (removed.contains(visit.location())) {
                uses.add(activity.getString(R.string.dependent_visit, byId.get(visit.location()).name()
                        + " · " + ScheduleDialogs.formatTime(activity, visit.earliest())));
            }
            if (id.equals(visit.afterLocation())) {
                siteOnly = true;
                var place = byId.get(visit.location());
                uses.add(activity.getString(R.string.dependent_after,
                        place == null ? activity.getString(R.string.schedule_rule_missing) : place.name()));
            }
        }
        String prompt = activity.getString(original.group() == null ? R.string.delete_location_message
                : R.string.group_delete_help, original.name());
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.delete_location_title)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(uses.isEmpty() ? R.string.delete_location : R.string.dependent_remove,
                        (confirm, button) -> {
                            LocationLibrary.remove(activity, id, null, null);
                            done.run();
                        });
        if (!uses.isEmpty()) {
            prompt += "\n\n" + activity.getString(R.string.dependent_heading) + "\n• "
                    + String.join("\n• ", uses) + "\n\n" + activity.getString(home
                    ? R.string.dependent_remove_body : R.string.dependent_remove_regular);
            List<LocationLibrary.Entry> choices = new ArrayList<>();
            for (var entry : locations) {
                if (removed.contains(entry.id()) || entry.members(byId).isEmpty()) continue;
                if (member && entry.group() != null) continue;
                if (siteOnly && !FlexibleStore.isHome(entry)) continue;
                if (driveRoute && !sameRoute(original, entry)) continue;
                choices.add(entry);
            }
            boolean resolveZone = scheduled;
            dialog.setNeutralButton(R.string.dependent_replace, (confirm, button) ->
                    LocationPicker.choose(activity, choices, R.string.dependent_replacement, replacement -> {
                        Place anchor = replacement.members(byId).get(0).target().center();
                        CompletableFuture.supplyAsync(() -> resolveZone ? zone(activity, anchor) : null)
                                .thenAccept(zone -> activity.runOnUiThread(() -> {
                                    if (activity.isDestroyed() || activity.isFinishing()) return;
                                    if (resolveZone && zone == null) {
                                        Toast.makeText(activity, R.string.dependent_no_zone, Toast.LENGTH_LONG).show();
                                        return;
                                    }
                                    new AlertDialog.Builder(activity).setTitle(R.string.dependent_update)
                                            .setMessage(activity.getString(R.string.dependent_confirm, original.name(), replacement.name()))
                                            .setPositiveButton(R.string.dependent_update, (accept, action) -> {
                                                LocationLibrary.remove(activity, id, replacement.id(), zone);
                                                done.run();
                                            }).setNegativeButton(android.R.string.cancel, null).show();
                                }));
                    }));
        }
        dialog.setMessage(prompt).show();
    }

    private static boolean sameRoute(LocationLibrary.Entry original, LocationLibrary.Entry replacement) {
        RoadRoute route = original.target().route();
        return route != null && replacement.target() != null && replacement.target().route() != null
                && SchedulePlan.connects(replacement.target().route(), route.origin(), route.destination());
    }

    private static ZoneId zone(Activity activity, Place anchor) {
        try {
            String id = TimeZoneLookup.forPlace(activity.getAssets(), anchor);
            return id == null ? null : ZoneId.of(id);
        } catch (IOException error) {
            return null;
        }
    }
}
