package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

final class RoutineControls {
    private RoutineControls() {}

    static String date(Activity activity, LocalDate date) {
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(activity.getResources().getConfiguration().getLocales().get(0)).format(date);
    }

    static String tier(Activity activity, int priority) {
        return activity.getString(switch (priority) {
            case 0 -> R.string.tier_low;
            case 2 -> R.string.tier_high;
            default -> R.string.tier_normal;
        });
    }

    static void priority(Activity activity, int current, IntConsumer apply) {
        String[] labels = {tier(activity, 0), tier(activity, 1), tier(activity, 2)};
        new AlertDialog.Builder(activity).setTitle(R.string.priority_help)
                .setSingleChoiceItems(labels, current, (dialog, index) -> {
                    dialog.dismiss();
                    apply.accept(index);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    static void probability(Activity activity, int current, IntConsumer apply) {
        var panel = ScheduleDialogs.panel(activity);
        ScheduleDialogs.addText(panel, activity.getString(R.string.chance_help), 15);
        SeekBar slider = probabilitySlider(activity, panel, current, R.string.visit_chance, R.string.chance_title);
        new AlertDialog.Builder(activity).setTitle(R.string.chance_title).setView(panel)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> apply.accept(slider.getProgress()))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    static void groupTrip(Activity activity, FlexibleStore.GroupStops current, int members,
                          java.util.function.Consumer<FlexibleStore.GroupStops> apply) {
        var panel = ScheduleDialogs.panel(activity);
        ScheduleDialogs.addText(panel, activity.getString(R.string.group_trip_help), 15);
        SeekBar slider = probabilitySlider(activity, panel, current.chance(), R.string.group_trip_chance, R.string.group_trip_title);
        slider.setId(R.id.group_trip_chance);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(row);
        Button less = new Button(activity);
        Button more = new Button(activity);
        less.setText("−");
        more.setText("+");
        less.setId(R.id.group_stop_less);
        more.setId(R.id.group_stop_more);
        less.setContentDescription(activity.getString(R.string.group_trip_fewer));
        more.setContentDescription(activity.getString(R.string.group_trip_more));
        int size = Math.round(52 * activity.getResources().getDisplayMetrics().density);
        row.addView(less, new LinearLayout.LayoutParams(size, -2));
        TextView label = new TextView(activity);
        label.setId(R.id.group_trip_limit);
        label.setGravity(Gravity.CENTER);
        label.setTextSize(16);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(more, new LinearLayout.LayoutParams(size, -2));
        int[] limit = {Math.min(current.limit(), members)};
        Runnable refresh = () -> {
            less.setEnabled(limit[0] > 2);
            more.setEnabled(limit[0] < members);
            label.setText(activity.getString(R.string.group_trip_limit, limit[0]));
        };
        less.setOnClickListener(view -> { limit[0]--; refresh.run(); });
        more.setOnClickListener(view -> { limit[0]++; refresh.run(); });
        refresh.run();
        ScheduleDialogs.addText(panel, activity.getString(R.string.group_trip_limit_help), 14);
        new AlertDialog.Builder(activity).setTitle(R.string.group_trip_title).setView(ScheduleDialogs.scroll(panel))
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        apply.accept(new FlexibleStore.GroupStops(slider.getProgress(), limit[0])))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private static SeekBar probabilitySlider(Activity activity, LinearLayout panel, int current, int format, int title) {
        TextView label = ScheduleDialogs.addText(panel, "", 20);
        label.setGravity(Gravity.CENTER);
        SeekBar slider = new SeekBar(activity);
        slider.setMax(100);
        slider.setProgress(current);
        slider.setContentDescription(activity.getString(title));
        label.setText(activity.getString(format, current));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                label.setText(activity.getString(format, value));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        panel.addView(slider, new LinearLayout.LayoutParams(-1, Math.round(48 * activity.getResources().getDisplayMetrics().density)));
        var presets = new LinearLayout(activity);
        panel.addView(presets);
        for (int percent : new int[]{0, 25, 50, 70, 100}) {
            Button button = new Button(activity);
            button.setPadding(0, 0, 0, 0);
            button.setText(activity.getString(R.string.chance_value, percent));
            button.setOnClickListener(v -> slider.setProgress(percent));
            presets.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        return slider;
    }

    static void preferences(Activity activity, List<LocationLibrary.Entry> members, Map<String, Integer> weights,
                            int current, IntConsumer save) {
        Map<String, Integer> draft = new HashMap<>(weights);
        int[] avoid = {current};
        var panel = ScheduleDialogs.panel(activity);
        ScheduleDialogs.addText(panel, activity.getString(R.string.weight_help), 14);
        Button repeats = ScheduleDialogs.button(panel, R.id.group_avoid);
        String[] labels = new String[6];
        labels[0] = activity.getString(R.string.avoid_none);
        for (int i = 1; i < labels.length; i++) labels[i] = activity.getString(R.string.avoid_count, i);
        repeats.setText(labels[current]);
        repeats.setOnClickListener(v -> new AlertDialog.Builder(activity).setTitle(R.string.group_avoid)
                .setSingleChoiceItems(labels, avoid[0], (dialog, index) -> {
                    avoid[0] = index;
                    repeats.setText(labels[index]);
                    dialog.dismiss();
                }).show());
        ScheduleDialogs.addText(panel, activity.getString(R.string.group_weights), 14);
        ListView list = new ListView(activity);
        list.setId(R.id.group_weights);
        String[] options = new String[10];
        for (int i = 0; i < options.length; i++) options[i] = activity.getString(R.string.weight_value, i + 1);
        var adapter = new ArrayAdapter<LocationLibrary.Entry>(activity, android.R.layout.simple_list_item_1, members) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = (TextView) super.getView(position, recycled, parent);
                var entry = getItem(position);
                row.setText(activity.getString(R.string.library_entry_details,
                        options[draft.getOrDefault(entry.id(), 1) - 1], entry.name()));
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            var entry = members.get(position);
            new AlertDialog.Builder(activity).setTitle(entry.name())
                    .setSingleChoiceItems(options, draft.getOrDefault(entry.id(), 1) - 1, (dialog, index) -> {
                        draft.put(entry.id(), index + 1);
                        adapter.notifyDataSetChanged();
                        dialog.dismiss();
                    }).show();
        });
        var metrics = activity.getResources().getDisplayMetrics();
        panel.addView(list, new LinearLayout.LayoutParams(-1, Math.min(metrics.heightPixels / 3,
                Math.round(56 * metrics.density * members.size()))));
        new AlertDialog.Builder(activity).setTitle(R.string.group_preferences).setView(panel)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    weights.putAll(draft);
                    save.accept(avoid[0]);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }
}
