package io.github.eliotcougar.ambletwin;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class PositionEditor {
    record Saved(String id, MockTarget target, ZoneId zone) {}

    final LinearLayout view;
    private final MainActivity activity;
    private final MapPicker map;
    private final ExecutorService worker;
    private final Consumer<Saved> onSave;
    private final TextView title;
    private final TextView coordinates;
    private final TextView message;
    private final Button save;
    private LocationLibrary.Entry original;
    private Place draft;
    private boolean creating;
    private int initialRadius;
    private AlertDialog details;
    private Future<?> request;
    private int generation;

    PositionEditor(MainActivity activity, MapPicker map, ExecutorService worker, Consumer<Saved> onSave, Runnable onCancel) {
        this.activity = activity;
        this.map = map;
        this.worker = worker;
        this.onSave = onSave;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setVisibility(View.GONE);

        title = new TextView(activity);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.addView(title);
        coordinates = new TextView(activity);
        coordinates.setTextSize(14);
        coordinates.setId(R.id.position_coordinates);
        view.addView(coordinates);
        message = new TextView(activity);
        message.setTextSize(14);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(message);

        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END);
        Button cancel = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        cancel.setId(R.id.position_cancel);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(view -> onCancel.run());
        actions.addView(cancel);
        save = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        save.setId(R.id.position_save);
        save.setOnClickListener(view -> {
            if (creating) {
                showDetails(null);
            } else {
                saveMove();
            }
        });
        actions.addView(save);
        view.addView(actions);
    }

    boolean isOpen() { return original != null || creating; }

    void open(LocationLibrary.Entry entry, Place initial) {
        original = entry;
        title.setText(activity.getString(R.string.position_title, entry.target().center().title(activity)));
        save.setText(R.string.position_save);
        view.setVisibility(View.VISIBLE);
        map.setDisplayedLocationId(entry.id());
        pick(initial, true);
    }

    void create(boolean radius) {
        creating = true;
        initialRadius = radius ? LocationLibrary.DEFAULT_RADIUS_METERS : 0;
        title.setText(radius ? R.string.location_new_radius : R.string.location_new_point);
        save.setText(R.string.position_continue);
        view.setVisibility(View.VISIBLE);
        map.setDisplayedLocationId(null);
        map.select(null, false);
        map.showMockPoint(null, null);
        render(radius ? R.string.position_choose_radius : R.string.position_choose_point);
    }

    void pick(Place place, boolean center) {
        cancelRequest();
        draft = creating ? place : new Place(place.latitude(), place.longitude(), original.target().center().label());
        int radius = creating ? initialRadius : original.target().radiusMeters();
        map.select(new MockTarget(draft, radius), center);
        map.showMockPoint(null, null);
        render(creating ? (radius == 0 ? R.string.position_choose_point : R.string.position_choose_radius)
                : R.string.position_help);
    }

    private void showDetails(Bundle state) {
        if (draft == null || details != null) {
            return;
        }
        MockTarget target = new MockTarget(draft, initialRadius);
        AlertDialog dialog = LocationDialogs.create(activity, target, meters -> map.select(new MockTarget(draft, meters), true),
                updated -> onSave.accept(new Saved(null, updated, null)));
        details = dialog;
        dialog.setOnDismissListener(dismissed -> {
            if (details == dialog) {
                details = null;
                map.select(target, true);
            }
        });
        if (state != null) {
            dialog.onRestoreInstanceState(state);
        }
    }

    private void render(int status) {
        coordinates.setVisibility(draft == null ? View.GONE : View.VISIBLE);
        coordinates.setText(draft == null ? "" : draft.coordinates());
        message.setText(status);
        save.setEnabled(request == null && draft != null && (creating || !draft.sameCoordinates(original.target().center())));
    }

    private void saveMove() {
        LocationLibrary.Entry entry = original;
        MockTarget updated = new MockTarget(draft, entry.target().radiusMeters());
        boolean scheduled = ScheduleStore.entries(activity).stream().anyMatch(interval -> interval.locationId().equals(entry.id()));
        if (!scheduled) {
            onSave.accept(new Saved(entry.id(), updated, null));
            return;
        }
        int token = ++generation;
        request = worker.submit(() -> {
            String id = null;
            try {
                id = TimeZoneLookup.forPlace(activity.getAssets(), updated.center());
            } catch (IOException error) {
                Log.w("Ambletwin", "Could not resolve time zone at the new position", error);
            }
            String resolved = id;
            activity.runOnUiThread(() -> {
                if (token != generation || !isOpen() || activity.isDestroyed()) {
                    return;
                }
                request = null;
                if (resolved == null) {
                    render(R.string.schedule_zone_unavailable);
                } else {
                    onSave.accept(new Saved(entry.id(), updated, ZoneId.of(resolved)));
                }
            });
        });
        render(R.string.time_zone_loading);
    }

    void saveState(Bundle out) {
        if (creating) {
            out.putBoolean("creatingPosition", true);
            out.putBoolean("creatingRadius", initialRadius > 0);
            if (draft != null) {
                out.putString("positionLabel", draft.label());
                out.putDouble("positionLatitude", draft.latitude());
                out.putDouble("positionLongitude", draft.longitude());
            }
            if (details != null) {
                out.putBundle("positionDetails", details.onSaveInstanceState());
            }
        } else if (isOpen()) {
            out.putString("movingId", original.id());
            out.putDouble("movingLatitude", draft.latitude());
            out.putDouble("movingLongitude", draft.longitude());
        }
    }

    void restoreCreation(Bundle state) {
        create(state.getBoolean("creatingRadius"));
        if (state.containsKey("positionLabel")) {
            pick(new Place(state.getDouble("positionLatitude"), state.getDouble("positionLongitude"),
                    state.getString("positionLabel", "")), true);
            Bundle dialogState = state.getBundle("positionDetails");
            if (dialogState != null) {
                showDetails(dialogState);
            }
        }
    }

    void close() {
        cancelRequest();
        AlertDialog dialog = details;
        details = null;
        if (dialog != null) {
            dialog.dismiss();
        }
        creating = false;
        original = null;
        draft = null;
        view.setVisibility(View.GONE);
    }

    private void cancelRequest() {
        generation++;
        if (request != null) {
            request.cancel(true);
            request = null;
        }
    }
}
