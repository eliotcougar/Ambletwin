package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class ScheduleDialogs {
    private ScheduleDialogs() {}

    static void edit(ScheduleActivity activity, Executor zoneWorker, Runnable onChange,
                     List<LocationLibrary.Entry> locations, SchedulePlan.Entry interval, boolean hasDrive,
                     ExecutorService previewWorker, LocalDate day) {
        new Editor(activity, zoneWorker, onChange, locations, interval, hasDrive, previewWorker, day).show();
    }

    static void chooseFilter(Context context, ScheduleDays selected, Consumer<ScheduleDays> onSelect) {
        List<ScheduleDays> filters = new ArrayList<>(Arrays.asList(ScheduleDays.DAILY,
                ScheduleDays.WORKDAYS, ScheduleDays.WEEKENDS));
        for (DayOfWeek day : daysInOrder(locale(context))) {
            filters.add(ScheduleDays.specific(ScheduleDays.bit(day)));
        }
        String[] labels = new String[filters.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = filterLabel(context, filters.get(i));
        }
        new AlertDialog.Builder(context).setTitle(R.string.schedule_filter_days)
                .setSingleChoiceItems(labels, filters.indexOf(selected), (picker, which) -> {
                    picker.dismiss();
                    onSelect.accept(filters.get(which));
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    static String filterLabel(Context context, ScheduleDays filter) {
        if (filter.equals(ScheduleDays.DAILY)) {
            return context.getString(R.string.schedule_all_days);
        }
        if (filter.kind() == ScheduleDays.Kind.SPECIFIC) {
            DayOfWeek day = DayOfWeek.of(Integer.numberOfTrailingZeros(filter.mask()) + 1);
            return day.getDisplayName(TextStyle.FULL, locale(context));
        }
        return describeRepeat(context, filter);
    }

    private static final class Editor {
        private final ScheduleActivity activity;
        private final Executor zoneWorker;
        private final Runnable onChange;
        private final List<LocationLibrary.Entry> locations;
        private final Map<String, LocationLibrary.Entry> byId = new HashMap<>();
        private final SchedulePlan.Entry original;
        private final boolean hasDrive;
        private final ExecutorService previewWorker;
        private final LocalDate day;
        private boolean once() { return day != null && original != null; }
        private final String id;
        private LocationLibrary.Entry location;
        private ZoneId zone;
        private int start = 9 * 60;
        private int end = 17 * 60;
        private ScheduleDays days = ScheduleDays.DAILY;
        private AlertDialog dialog;
        private Button choose;
        private Button daysButton;
        private Button startButton;
        private Button endButton;
        private TextView zoneText;
        private TextView error;
        private ScheduleNeighbors neighbors;

        Editor(ScheduleActivity activity, Executor zoneWorker, Runnable onChange,
               List<LocationLibrary.Entry> locations, SchedulePlan.Entry original, boolean hasDrive,
               ExecutorService previewWorker, LocalDate day) {
            this.activity = activity;
            this.zoneWorker = zoneWorker;
            this.onChange = onChange;
            this.locations = locations;
            for (LocationLibrary.Entry entry : locations) {
                byId.put(entry.id(), entry);
            }
            this.original = original;
            this.hasDrive = hasDrive;
            this.previewWorker = previewWorker;
            this.day = day;
            var saved = activity.restoringDraft();
            id = saved != null ? saved.getString("id") : original == null ? UUID.randomUUID().toString() : original.id();
            if (saved != null) {
                start = saved.getInt("start");
                end = saved.getInt("end");
                days = readDays(saved);
                location = byId.get(saved.getString("location"));
                if (saved.containsKey("zone")) zone = ZoneId.of(saved.getString("zone"));
                return;
            }
            if (original != null) {
                start = original.startMinute();
                end = original.endMinute();
                days = original.days();
                location = findLocation(locations, original.locationId());
                if (location != null) {
                    zone = original.zone();
                }
            }
        }

        void show() {
            LinearLayout fields = panel(activity);
            addText(fields, activity.getString(R.string.schedule_location_label), 14);
            choose = button(fields, R.id.schedule_location);
            choose.setOnClickListener(view -> chooseLocation());
            choose.setEnabled(!locations.isEmpty());
            zoneText = addText(fields, "", 14);
            daysButton = button(fields, R.id.schedule_days);
            daysButton.setVisibility(once() ? View.GONE : View.VISIBLE);
            daysButton.setOnClickListener(view -> chooseDays());
            startButton = button(fields, R.id.schedule_start);
            endButton = button(fields, R.id.schedule_end);
            if (hasDrive) {
                addText(fields, activity.getString(R.string.schedule_drive_end_help), 14);
            }
            startButton.setOnClickListener(view -> pickTime(true));
            endButton.setOnClickListener(view -> pickTime(false));
            error = addText(fields, "", 14);
            error.setTextColor(0xFFA72F26);
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            neighbors = new ScheduleNeighbors(activity, fields, previewWorker, day, once());

            AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                    .setTitle(original == null ? R.string.schedule_add : R.string.schedule_edit)
                    .setView(scroll(fields))
                    .setPositiveButton(R.string.save_location, null)
                    .setNegativeButton(android.R.string.cancel, null);
            if (once()) {
                builder.setTitle(activity.getString(R.string.only_date, RoutineControls.date(activity, day)));
            } else if (original != null) {
                builder.setNeutralButton(R.string.delete_location, null);
            }
            dialog = builder.show();
            activity.trackEditor(dialog, original == null ? null : original.id(), day, out -> {
                out.putString("id", id);
                out.putInt("start", start);
                out.putInt("end", end);
                writeDays(out, days);
                if (location != null) out.putString("location", location.id());
                if (zone != null) out.putString("zone", zone.getId());
            }, neighbors);
            if (location != null && zone == null) resolveZone(location);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> save());
            if (!once() && original != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> confirmDelete());
            }
            render();
        }

        private void chooseLocation() {
            LocationPicker.choose(activity, locations, R.string.schedule_choose_location, this::resolveZone);
        }

        private void resolveZone(LocationLibrary.Entry candidate) {
            if (candidate == location && zone != null) {
                return;
            }
            location = candidate;
            zone = null;
            error.setText("");
            render();
            List<LocationLibrary.Entry> members = candidate.members(byId);
            if (members.isEmpty()) {
                error.setText(R.string.group_member_required);
                render();
                return;
            }
            Place anchor = members.get(0).target().center();
            zoneWorker.execute(() -> {
                String id = null;
                try {
                    id = TimeZoneLookup.forPlace(activity.getAssets(), anchor);
                } catch (IOException e) {
                    Log.w("Ambletwin", "Could not resolve the scheduled location time zone", e);
                }
                String result = id;
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || !dialog.isShowing() || location != candidate) {
                        return;
                    }
                    zone = result == null ? null : ZoneId.of(result);
                    if (zone == null) {
                        error.setText(R.string.schedule_zone_unavailable);
                    }
                    render();
                });
            });
        }

        private void pickTime(boolean isStart) {
            int value = isStart ? start : end;
            TimePickerDialog clock = new TimePickerDialog(activity, (view, hour, minute) -> {
                if (isStart) {
                    start = hour * 60 + minute;
                } else {
                    end = hour * 60 + minute;
                }
                if (zone != null) {
                    error.setText("");
                }
                render();
            }, value / 60, value % 60, DateFormat.is24HourFormat(activity));
            clock.setTitle(isStart ? R.string.schedule_start_label : R.string.schedule_end_label);
            clock.show();
        }

        private void chooseDays() {
            chooseRepeat(activity, days, selection -> {
                days = selection;
                render();
            });
        }

        private void render() {
            choose.setText(location == null ? activity.getString(R.string.schedule_choose_location)
                    : location.name());
            if (zone != null) {
                zoneText.setText(activity.getString(location.group() == null ? R.string.schedule_zone : R.string.schedule_group_zone,
                        zone.getId()));
            } else if (location != null && error.length() == 0) {
                zoneText.setText(R.string.time_zone_loading);
            } else {
                zoneText.setText("");
            }
            daysButton.setText(activity.getString(R.string.schedule_repeat_on, describeRepeat(activity, days)));
            startButton.setText(activity.getString(R.string.schedule_start_time, formatTime(activity, start)));
            endButton.setText(activity.getString(end < start ? R.string.schedule_next_day_end
                    : R.string.schedule_end_time, formatTime(activity, end)));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(location != null && zone != null);
            SchedulePlan.Entry draft = draft();
            neighbors.update(draft == null ? null : new ScheduleNeighbors.Draft(draft, null, null, !draft.equals(original)));
        }

        private SchedulePlan.Entry draft() {
            return location == null || zone == null || start == end ? null
                    : new SchedulePlan.Entry(id, location.id(), start, end, zone, days);
        }

        private void save() {
            if (start == end) {
                error.setText(R.string.schedule_equal_times);
                return;
            }
            SchedulePlan.Entry draft = draft();
            if (draft == null) {
                return;
            }
            if (once()) {
                if (activity.changeDate(id, day, new DayChanges.Change(draft, null))) dialog.dismiss();
                return;
            }
            ScheduleStore.save(activity, draft);
            dialog.dismiss();
            onChange.run();
        }

        private void confirmDelete() {
            new AlertDialog.Builder(activity).setTitle(R.string.schedule_delete)
                    .setPositiveButton(R.string.delete_location, (confirm, which) -> {
                        ScheduleStore.delete(activity, original.id());
                        dialog.dismiss();
                        onChange.run();
                    })
                    .setNegativeButton(android.R.string.cancel, null).show();
        }
    }

    private static LocationLibrary.Entry findLocation(List<LocationLibrary.Entry> locations, String id) {
        for (LocationLibrary.Entry location : locations) {
            if (location.id().equals(id)) {
                return location;
            }
        }
        return null;
    }

    static void writeDays(android.os.Bundle out, ScheduleDays days) {
        out.putString("repeat", days.kind().name());
        out.putInt("mask", days.mask());
    }

    static ScheduleDays readDays(android.os.Bundle saved) {
        return new ScheduleDays(ScheduleDays.Kind.valueOf(saved.getString("repeat")), saved.getInt("mask"));
    }

    static String explain(Context context, FlexibleSchedule.Problem problem) {
        if (problem == null) return context.getString(R.string.problem_conflict);
        if (problem.reason() == FlexibleSchedule.Reason.LATE) {
            long arrival = problem.ready() + problem.travel();
            long extra = (arrival - problem.latest() + 59_999) / 60_000;
            // The editor accepts whole minutes. Round the earliest selectable arrival up, as the action does.
            long selectable = problem.latest() + extra * 60_000;
            String earliest = localClock(context, selectable, problem.zone());
            if (!java.time.Instant.ofEpochMilli(selectable).atZone(problem.zone()).toLocalDate().equals(
                    java.time.Instant.ofEpochMilli(problem.latest()).atZone(problem.zone()).toLocalDate())) {
                earliest = context.getString(R.string.arrival_tomorrow, earliest);
            }
            String ready = localClock(context, problem.ready(), problem.zone());
            String latest = localClock(context, problem.latest(), problem.zone());
            if (problem.travel() == 0) {
                return context.getString(R.string.problem_overlap, problem.from(), ready, latest, problem.zone().getId(), extra);
            }
            return context.getString(R.string.problem_late, problem.from(), ready, (problem.travel() + 59_999) / 60_000,
                    earliest, latest, problem.zone().getId(), extra);
        }
        return context.getString(switch (problem.reason()) {
            case DESTINATION -> R.string.problem_destination;
            case AFTER -> R.string.problem_after;
            case EMPTY_GROUP -> R.string.flex_visit_empty;
            case ZONE -> R.string.problem_zone;
            case EXPIRED -> R.string.problem_expired;
            case STAY -> R.string.problem_stay;
            case ROAD_PENDING -> R.string.problem_pending;
            case NO_ROAD -> R.string.problem_unreachable;
            default -> R.string.problem_conflict;
        });
    }

    private static String localClock(Context context, long millis, ZoneId zone) {
        var local = java.time.Instant.ofEpochMilli(millis).atZone(zone);
        return formatTime(context, local.getHour() * 60 + local.getMinute());
    }

    static String formatTime(Context context, int minute) {
        Locale locale = locale(context);
        Calendar time = Calendar.getInstance(TimeZone.getTimeZone("UTC"), locale);
        time.clear();
        time.set(2000, Calendar.JANUARY, 1, minute / 60, minute % 60);
        String format = DateFormat.getBestDateTimePattern(locale,
                DateFormat.is24HourFormat(context) ? "Hm" : "hm");
        return DateFormat.format(format, time).toString();
    }

    static String describeRepeat(Context context, ScheduleDays days) {
        return switch (days.kind()) {
            case SPECIFIC -> describeDays(context, days.mask());
            case WORKDAYS -> context.getString(R.string.schedule_workdays);
            case WEEKENDS -> context.getString(R.string.schedule_weekends);
        };
    }

    static void chooseRepeat(Context context, ScheduleDays initial, Consumer<ScheduleDays> done) {
        List<ScheduleDays> presets = Arrays.asList(ScheduleDays.DAILY, ScheduleDays.WORKDAYS, ScheduleDays.WEEKENDS);
        String[] labels = {context.getString(R.string.schedule_every_day), context.getString(R.string.schedule_workdays),
                context.getString(R.string.schedule_weekends), context.getString(R.string.schedule_specific_days)};
        int current = presets.indexOf(initial);
        new AlertDialog.Builder(context).setTitle(R.string.schedule_repeat)
                .setSingleChoiceItems(labels, current < 0 ? presets.size() : current, (picker, which) -> {
                    picker.dismiss();
                    if (which < presets.size()) {
                        done.accept(presets.get(which));
                    } else {
                        pickDays(context, R.string.schedule_choose_days,
                                initial.effectiveMask(ScheduleStore.workdays(context)), false,
                                chosen -> done.accept(ScheduleDays.specific(chosen)));
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    static String describeDays(Context context, int days) {
        if (days == ScheduleDays.ALL) {
            return context.getString(R.string.schedule_every_day);
        }
        if (days == 0) {
            return context.getString(R.string.schedule_no_days);
        }
        Locale locale = locale(context);
        List<String> selected = new ArrayList<>();
        for (DayOfWeek day : daysInOrder(locale)) {
            if ((days & ScheduleDays.bit(day)) != 0) {
                selected.add(day.getDisplayName(TextStyle.SHORT, locale));
            }
        }
        return TextUtils.join(", ", selected);
    }

    static void pickDays(Context context, int title, int initialDays, boolean allowEmpty, IntConsumer onDone) {
        Locale locale = locale(context);
        DayOfWeek[] order = daysInOrder(locale);
        String[] names = new String[order.length];
        boolean[] checked = new boolean[order.length];
        for (int i = 0; i < order.length; i++) {
            names[i] = order[i].getDisplayName(TextStyle.FULL, locale);
            checked[i] = (initialDays & ScheduleDays.bit(order[i])) != 0;
        }
        AlertDialog picker = new AlertDialog.Builder(context).setTitle(title)
                .setMultiChoiceItems(names, checked, (view, index, selected) -> checked[index] = selected)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.schedule_clear_days, null)
                .setPositiveButton(R.string.schedule_days_done, null).show();
        picker.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            for (int i = 0; i < checked.length; i++) {
                checked[i] = false;
                picker.getListView().setItemChecked(i, false);
            }
        });
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int chosen = 0;
            for (int i = 0; i < order.length; i++) {
                if (checked[i]) {
                    chosen |= ScheduleDays.bit(order[i]);
                }
            }
            if (chosen == 0 && !allowEmpty) {
                Toast.makeText(context, R.string.schedule_days_required, Toast.LENGTH_SHORT).show();
                return;
            }
            picker.dismiss();
            onDone.accept(chosen);
        });
    }

    private static DayOfWeek[] daysInOrder(Locale locale) {
        DayOfWeek[] days = new DayOfWeek[7];
        DayOfWeek first = WeekFields.of(locale).getFirstDayOfWeek();
        for (int i = 0; i < days.length; i++) {
            days[i] = first.plus(i);
        }
        return days;
    }

    private static Locale locale(Context context) {
        return context.getResources().getConfiguration().getLocales().get(0);
    }

    static LinearLayout panel(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(context, 20), dp(context, 6), dp(context, 20), dp(context, 10));
        return layout;
    }

    static TextView addText(LinearLayout layout, String content, int size) {
        TextView label = new TextView(layout.getContext());
        label.setTextSize(size);
        label.setText(content);
        layout.addView(label, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return label;
    }

    static Button button(LinearLayout layout, int id) {
        Button button = new Button(layout.getContext(), null, android.R.attr.borderlessButtonStyle);
        button.setId(id);
        button.setAllCaps(false);
        layout.addView(button, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return button;
    }

    static ScrollView scroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(content.getContext());
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return scroll;
    }

    private static int dp(Context context, int size) {
        return Math.round(size * context.getResources().getDisplayMetrics().density);
    }
}
