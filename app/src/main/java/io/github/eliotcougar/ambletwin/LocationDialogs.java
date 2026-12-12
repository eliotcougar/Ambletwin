package io.github.eliotcougar.ambletwin;

import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class LocationDialogs {
    private LocationDialogs() {}

    static void edit(android.app.Activity context, MockTarget target, String id,
                     Consumer<MockTarget> onSave, Runnable onDelete) {
        showDetails(context, target, id != null, null, onSave, id == null ? null : dialog ->
                LocationRemoval.confirm(context, id, () -> {
                    dialog.dismiss();
                    onDelete.run();
                }));
    }

    static AlertDialog create(Context context, MockTarget target, IntConsumer previewRadius, Consumer<MockTarget> onSave) {
        return showDetails(context, target, false, previewRadius, onSave, null);
    }

    private static AlertDialog showDetails(Context context, MockTarget target, boolean editing, IntConsumer previewRadius,
                                           Consumer<MockTarget> onSave, Consumer<AlertDialog> onDelete) {
        LinearLayout fields = fields(context);
        EditText name = field(context, fields, R.string.location_name,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                target.center().label(), R.id.location_name);
        name.setHint(R.string.location_name_hint);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});

        TextView center = new TextView(context);
        center.setText(context.getString(R.string.location_center, target.center().coordinates()));
        center.setPadding(0, dp(context, 6), 0, dp(context, 10));
        fields.addView(center);
        RadioGroup types = new RadioGroup(context);
        types.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton point = new RadioButton(context);
        point.setId(R.id.location_type_point);
        point.setText(R.string.location_point);
        types.addView(point, new RadioGroup.LayoutParams(0, WRAP_CONTENT, 1));
        RadioButton area = new RadioButton(context);
        area.setId(R.id.location_type_radius);
        area.setText(R.string.location_radius);
        types.addView(area, new RadioGroup.LayoutParams(0, WRAP_CONTENT, 1));
        fields.addView(types);

        LinearLayout radiusFields = new LinearLayout(context);
        radiusFields.setOrientation(LinearLayout.VERTICAL);
        fields.addView(radiusFields);
        EditText radius = field(context, radiusFields, R.string.radius_meters,
                InputType.TYPE_CLASS_NUMBER,
                Integer.toString(target.isRadius() ? target.radiusMeters()
                        : LocationLibrary.DEFAULT_RADIUS_METERS), R.id.radius_meters);
        types.check(target.isRadius() ? area.getId() : point.getId());
        radiusFields.setVisibility(target.isRadius() ? View.VISIBLE : View.GONE);
        int title = editing ? R.string.edit_location : R.string.save_location_title;
        if (previewRadius != null) {
            types.setVisibility(View.GONE);
            title = target.isRadius() ? R.string.location_new_radius : R.string.location_new_point;
            if (target.isRadius()) {
                radius.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable text) {
                        int meters = positiveInteger(radius);
                        if (meters > 0 && meters <= MockTarget.MAX_RADIUS_METERS) {
                            previewRadius.accept(meters);
                        }
                    }
                });
            }
        } else {
            types.setOnCheckedChangeListener((group, id) ->
                    radiusFields.setVisibility(id == area.getId() ? View.VISIBLE : View.GONE));
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(context)
                .setTitle(title)
                .setView(scroll(context, fields))
                .setPositiveButton(R.string.save_location, null)
                .setNegativeButton(android.R.string.cancel, null);
        if (onDelete != null) {
            builder.setNeutralButton(R.string.delete_location, null);
        }
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String label = name.getText().toString().trim();
            if (label.isEmpty()) {
                name.setError(context.getString(R.string.location_name_required));
                name.requestFocus();
                return;
            }
            int meters = 0;
            if (types.getCheckedRadioButtonId() == area.getId()) {
                meters = positiveInteger(radius);
                if (meters < 1 || meters > MockTarget.MAX_RADIUS_METERS) {
                    radius.setError(context.getString(R.string.radius_invalid,
                            NumberFormat.getIntegerInstance().format(MockTarget.MAX_RADIUS_METERS)));
                    radius.requestFocus();
                    return;
                }
            }
            Place centerPoint = new Place(target.center().latitude(), target.center().longitude(), label);
            dialog.dismiss();
            onSave.accept(new MockTarget(centerPoint, meters));
        });
        if (onDelete != null) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> onDelete.accept(dialog));
        }
        return dialog;
    }

    static void showSettings(Context context, Consumer<Boolean> onSave) {
        LinearLayout fields = fields(context);
        int savedWorkdays = ScheduleStore.workdays(context);
        int[] workdays = {savedWorkdays};
        Button workdayButton = new Button(context, null, android.R.attr.borderlessButtonStyle);
        workdayButton.setId(R.id.settings_workdays);
        workdayButton.setAllCaps(false);
        workdayButton.setText(context.getString(R.string.settings_workdays, ScheduleDialogs.describeDays(context, savedWorkdays)));
        workdayButton.setOnClickListener(view -> ScheduleDialogs.pickDays(context, R.string.settings_choose_workdays,
                workdays[0], true, chosen -> {
                    workdays[0] = chosen;
                    workdayButton.setText(context.getString(R.string.settings_workdays, ScheduleDialogs.describeDays(context, chosen)));
                }));
        fields.addView(workdayButton, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        TextView workdayHelp = new TextView(context);
        workdayHelp.setText(R.string.settings_workdays_help);
        fields.addView(workdayHelp);

        EditText minutes = field(context, fields, R.string.radius_minutes, InputType.TYPE_CLASS_NUMBER,
                Integer.toString(LocationLibrary.radiusIntervalMinutes(context)), R.id.radius_minutes);
        TextView description = new TextView(context);
        description.setText(R.string.radius_interval_help);
        description.setPadding(0, dp(context, 8), 0, 0);
        fields.addView(description);
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle(R.string.settings)
                .setView(scroll(context, fields))
                .setPositiveButton(R.string.save_location, null)
                .setNegativeButton(android.R.string.cancel, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int interval = positiveInteger(minutes);
            if (interval < 1) {
                minutes.setError(context.getString(R.string.radius_interval_invalid));
                minutes.requestFocus();
                return;
            }
            LocationLibrary.setRadiusIntervalMinutes(context, interval);
            boolean workdaysChanged = workdays[0] != savedWorkdays;
            if (workdaysChanged) {
                ScheduleStore.setWorkdays(context, workdays[0]);
            }
            dialog.dismiss();
            onSave.accept(workdaysChanged);
        });
    }

    static String radiusDescription(Context context, int meters) {
        return context.getString(R.string.radius_description, NumberFormat.getIntegerInstance().format(meters));
    }

    static String routeDescription(Context context, RoadRoute route) {
        NumberFormat number = NumberFormat.getNumberInstance();
        number.setMaximumFractionDigits(1);
        double meters = route.lengthMeters();
        String distance = meters < 1000
                ? context.getString(R.string.route_meters, number.format(Math.round(meters)))
                : context.getString(R.string.route_kilometers, number.format(meters / 1000));
        long seconds = Math.round(route.durationMillis() / 1000.0);
        String duration = seconds < 60
                ? context.getString(R.string.route_seconds, number.format(seconds))
                : context.getString(R.string.route_minutes, number.format(Math.round(seconds / 60.0)));
        return context.getString(R.string.route_description, distance, duration);
    }

    private static int positiveInteger(EditText field) {
        try {
            return Integer.parseInt(field.getText().toString().trim());
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static LinearLayout fields(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(context, 24), dp(context, 8), dp(context, 24), dp(context, 12));
        return layout;
    }

    private static EditText field(Context context, LinearLayout fields, int label, int inputType,
                                  String initialValue, int id) {
        TextView title = new TextView(context);
        title.setText(label);
        title.setLabelFor(id);
        title.setPadding(0, dp(context, 8), 0, 0);
        fields.addView(title);
        EditText field = new EditText(context);
        field.setId(id);
        field.setSingleLine();
        field.setInputType(inputType);
        field.setText(initialValue);
        fields.addView(field, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return field;
    }

    private static ScrollView scroll(Context context, LinearLayout fields) {
        ScrollView scroll = new ScrollView(context);
        scroll.addView(fields, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return scroll;
    }

    private static int dp(Context context, int size) {
        return Math.round(size * context.getResources().getDisplayMetrics().density);
    }
}
