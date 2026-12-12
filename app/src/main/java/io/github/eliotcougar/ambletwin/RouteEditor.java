package io.github.eliotcougar.ambletwin;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class RouteEditor {
    record Saved(String entryId, MockTarget target, ZoneId startZone) {}

    final LinearLayout view;
    private final MainActivity activity;
    private final MapPicker map;
    private final Consumer<Saved> onSave;
    private final Runnable onDelete;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final TextView title;
    private final TextView message;
    private final RadioGroup endpoints;
    private final Button generate;
    private final Button save;
    private final Button delete;
    private Place start;
    private Place end;
    private RoadRoute route;
    private ZoneId startZone;
    private String entryId;
    private String name;
    private Future<?> request;
    private int generation;

    RouteEditor(MainActivity activity, MapPicker map, Consumer<Saved> onSave,
                Runnable onDelete, Runnable onClose, Runnable onPickEndpoint) {
        this.activity = activity;
        this.map = map;
        this.onSave = onSave;
        this.onDelete = onDelete;

        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setVisibility(View.GONE);

        LinearLayout heading = new LinearLayout(activity);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        view.addView(heading);
        title = new TextView(activity);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setTextSize(20);
        heading.addView(title, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        delete = button(activity, R.string.delete_location);
        delete.setOnClickListener(ignored -> confirmDelete());
        heading.addView(delete);

        endpoints = new RadioGroup(activity);
        endpoints.setOrientation(RadioGroup.HORIZONTAL);
        for (int id : new int[]{R.id.route_start, R.id.route_end}) {
            RadioButton endpoint = new RadioButton(activity);
            endpoint.setId(id);
            endpoint.setText(id == R.id.route_start ? R.string.route_start : R.string.route_end);
            endpoints.addView(endpoint, new RadioGroup.LayoutParams(0, WRAP_CONTENT, 1));
        }
        endpoints.setOnCheckedChangeListener((group, id) -> {
            if (isOpen() && !isGenerating()) {
                onPickEndpoint.run();
                refresh(0);
            }
        });
        view.addView(endpoints);

        message = new TextView(activity);
        message.setTextSize(14);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(message);

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        view.addView(actions);
        Button back = button(activity, android.R.string.cancel);
        back.setOnClickListener(ignored -> onClose.run());
        actions.addView(back);
        generate = button(activity, R.string.route_generate);
        generate.setId(R.id.route_generate);
        generate.setOnClickListener(ignored -> generate());
        actions.addView(generate);
        save = button(activity, R.string.route_save);
        save.setId(R.id.route_save);
        save.setOnClickListener(ignored -> showName());
        actions.addView(save);
    }

    boolean isOpen() {
        return view.getVisibility() == View.VISIBLE;
    }

    void saveState(Bundle out) {
        if (!isOpen()) {
            return;
        }
        out.putBoolean("editingRoute", true);
        out.putString("editingRouteId", entryId);
        putPlace(out, "routeOrigin", start);
        putPlace(out, "routeDestination", end);
        out.putInt("routeEndpoint", endpoints.getCheckedRadioButtonId());
    }

    void restoreDraft(Bundle state) {
        start = readPlace(state, "routeOrigin");
        end = readPlace(state, "routeDestination");
        if (route != null && (!route.origin().sameCoordinates(start) || !route.destination().sameCoordinates(end))) {
            route = null;
        }
        endpoints.check(state.getInt("routeEndpoint", R.id.route_start));
        refresh(0);
        map.previewRoute(start, end, route, null);
    }

    private static void putPlace(Bundle out, String key, Place place) {
        if (place != null) {
            out.putDoubleArray(key, new double[]{place.latitude(), place.longitude()});
            out.putString(key + "Label", place.label());
        }
    }

    private static Place readPlace(Bundle state, String key) {
        double[] point = state.getDoubleArray(key);
        return point == null ? null : new Place(point[0], point[1], state.getString(key + "Label", ""));
    }

    void open(String id, MockTarget existing, Place initialStart) {
        entryId = id;
        route = existing == null ? null : existing.route();
        name = existing == null ? "" : existing.center().label();
        start = route == null ? initialStart : route.origin();
        end = route == null ? null : route.destination();
        startZone = null;
        title.setText(id == null ? R.string.route_new : R.string.route_edit);
        delete.setVisibility(id == null ? View.GONE : View.VISIBLE);
        endpoints.check(start == null ? R.id.route_start : R.id.route_end);
        view.setVisibility(View.VISIBLE);
        refresh(0);
        map.previewRoute(start, end, route, start);
    }

    private boolean isGenerating() {
        return request != null;
    }

    void pick(Place point, boolean center) {
        cancelRequest();
        route = null;
        startZone = null;
        if (endpoints.getCheckedRadioButtonId() == R.id.route_start) {
            start = point;
            if (end == null) {
                endpoints.check(R.id.route_end);
            }
        } else {
            end = point;
        }
        refresh(0);
        map.previewRoute(start, end, null, center ? point : null);
    }

    private void generate() {
        Place origin = start;
        Place destination = end;
        int requestId = ++generation;
        request = worker.submit(() -> {
            try {
                RoadRoute result = RoadRouter.generate(origin, destination);
                String zoneId = result == null ? null : TimeZoneLookup.forPlace(activity.getAssets(), result.first());
                ZoneId zone = zoneId == null ? null : ZoneId.of(zoneId);
                activity.runOnUiThread(() -> receive(requestId, result, zone,
                        result == null ? R.string.route_not_found : 0));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | JSONException | IllegalArgumentException failure) {
                activity.runOnUiThread(() -> receive(requestId, null, null, R.string.route_failed));
            }
        });
        refresh(R.string.route_generating);
    }

    private void receive(int requestId, RoadRoute result, ZoneId zone, int status) {
        if (generation != requestId || !isOpen() || activity.isDestroyed()) {
            return;
        }
        request = null;
        route = result;
        startZone = zone;
        refresh(status);
        if (route != null) {
            map.previewRoute(start, end, route, null);
        }
    }

    private void refresh(int status) {
        boolean distinct = start != null && end != null && !start.sameCoordinates(end);
        generate.setEnabled(distinct && !isGenerating());
        generate.setVisibility(route == null ? View.VISIBLE : View.GONE);
        save.setVisibility(route == null ? View.GONE : View.VISIBLE);
        if (status != 0) {
            message.setText(status);
        } else if (route != null) {
            message.setText(LocationDialogs.routeDescription(activity, route));
        } else if (start != null && end != null && !distinct) {
            message.setText(R.string.route_distinct_endpoints);
        } else if (start == null) {
            message.setText(R.string.route_pick_start);
        } else if (end == null) {
            message.setText(R.string.route_pick_end);
        } else {
            message.setText(R.string.route_ready);
        }
    }

    private void showName() {
        EditText input = new EditText(activity);
        input.setId(R.id.location_name);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        input.setHint(R.string.location_name_hint);
        input.setText(name);
        LinearLayout content = new LinearLayout(activity);
        int inset = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(inset, 0, inset, 0);
        content.addView(input, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.route_save).setView(content)
                .setPositiveButton(R.string.save_location, null)
                .setNegativeButton(android.R.string.cancel, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> {
            name = input.getText().toString().trim();
            if (name.isEmpty()) {
                input.setError(activity.getString(R.string.location_name_required));
                return;
            }
            Place point = route.first();
            Place namedStart = new Place(point.latitude(), point.longitude(), name);
            dialog.dismiss();
            onSave.accept(new Saved(entryId, new MockTarget(namedStart, 0, route), startZone));
        });
    }

    private void confirmDelete() {
        LocationRemoval.confirm(activity, entryId, onDelete);
    }

    private void cancelRequest() {
        generation++;
        if (request != null) {
            request.cancel(true);
            request = null;
        }
    }

    void close() {
        cancelRequest();
        view.setVisibility(View.GONE);
        map.endRoutePreview();
    }

    void destroy() {
        cancelRequest();
        worker.shutdownNow();
    }

    private static Button button(Context context, int label) {
        Button button = new Button(context, null, android.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setTextColor(0xFF16664E);
        return button;
    }
}
