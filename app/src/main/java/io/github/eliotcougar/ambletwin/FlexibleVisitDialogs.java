package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class FlexibleVisitDialogs {
    private FlexibleVisitDialogs() {}

    static void edit(ScheduleActivity activity, List<LocationLibrary.Entry> locations, FlexibleStore.Visit visit, Runnable changed,
                     ExecutorService previewWorker, LocalDate day) {
        new Editor(activity, locations, visit, changed, previewWorker, day).show();
    }

    static void chooseHome(Activity activity, List<LocationLibrary.Entry> locations, Consumer<LocationLibrary.Entry> chosen) {
        chooseLocation(activity, locations, R.string.flex_choose_home, true, chosen);
    }

    private static void chooseLocation(Activity activity, List<LocationLibrary.Entry> locations, int title, boolean siteOnly,
                                       Consumer<LocationLibrary.Entry> chosen) {
        List<LocationLibrary.Entry> choices = new ArrayList<>();
        for (var entry : locations) {
            if (!siteOnly || FlexibleStore.isHome(entry)) choices.add(entry);
        }
        if (choices.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle(title)
                    .setMessage(siteOnly ? R.string.flex_home_empty : R.string.schedule_empty_library)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        LocationPicker.choose(activity, choices, title, chosen);
    }

    private enum After { CONTINUE, HOME, PLACE }

    private static final class Editor {
        private final ScheduleActivity activity;
        private final android.os.Bundle saved;
        private final List<LocationLibrary.Entry> locations;
        private final Map<String, LocationLibrary.Entry> byId = new HashMap<>();
        private final FlexibleStore.Visit original;
        private final Runnable changed;
        private final ExecutorService previewWorker;
        private final LocalDate day;
        private final String id;
        private final long openedAt = System.currentTimeMillis();
        private LocationLibrary.Entry destination;
        private LocationLibrary.Entry home;
        private LocationLibrary.Entry afterPlace;
        private After after = After.CONTINUE;
        private ScheduleDays days = ScheduleDays.DAILY;
        private int chance = 100;
        private int priority = 1;
        private Button chanceButton;
        private Button priorityButton;
        private boolean once() { return day != null && original != null; }
        private int earliest = 12 * 60;
        private int latest = 13 * 60;
        private boolean arrivalWindow = true;
        private boolean durationRange = true;
        private Button choose;
        private Button homeButton;
        private Button first;
        private Button last;
        private Button repeat;
        private Button afterButton;
        private TextView groupNote;
        private Button tripButton;
        private TextView arrivalLabel;
        private TextView stayLabel;
        private TextView afterLabel;
        private FlexibleStore.GroupStops groupStops = FlexibleStore.GroupStops.SINGLE;
        private TextView minLabel;
        private TextView afterHelp;
        private EditText minimum;
        private EditText maximum;
        private TextView guidance;
        private AlertDialog dialog;
        private ScheduleNeighbors neighbors;

        Editor(ScheduleActivity activity, List<LocationLibrary.Entry> locations, FlexibleStore.Visit original, Runnable changed,
               ExecutorService previewWorker, LocalDate day) {
            this.activity = activity;
            this.locations = locations;
            this.original = original;
            this.changed = changed;
            this.previewWorker = previewWorker;
            this.day = day;
            saved = activity.restoringDraft();
            id = saved != null ? saved.getString("id") : original == null ? UUID.randomUUID().toString() : original.id();
            for (LocationLibrary.Entry entry : locations) {
                byId.put(entry.id(), entry);
            }
            if (saved != null) {
                destination = byId.get(saved.getString("destination"));
                home = byId.get(saved.getString("home"));
                afterPlace = byId.get(saved.getString("afterPlace"));
                after = After.valueOf(saved.getString("after"));
                days = ScheduleDialogs.readDays(saved);
                chance = saved.getInt("chance", 100);
                groupStops = new FlexibleStore.GroupStops(saved.getInt("continueChance"), saved.getInt("stopLimit", 2));
                priority = saved.getInt("priority", 1);
                earliest = saved.getInt("earliest");
                latest = saved.getInt("latest");
                arrivalWindow = saved.getBoolean("arrivalWindow");
                durationRange = saved.getBoolean("durationRange");
                return;
            }
            if (original == null) {
                destination = byId.get(activity.getIntent().getStringExtra(ScheduleActivity.ADD_VISIT));
                activity.getIntent().removeExtra(ScheduleActivity.ADD_VISIT);
            }
            LocationLibrary.Entry savedHome = byId.get(FlexibleStore.home(activity));
            if (FlexibleStore.isHome(savedHome)) {
                home = savedHome;
            }
            if (original != null) {
                destination = byId.get(original.location());
                earliest = original.earliest();
                latest = original.latest();
                arrivalWindow = earliest != latest;
                durationRange = original.minimum() != original.maximum();
                days = original.days();
                priority = original.priority();
                groupStops = original.groupStops();
                if (!once()) chance = original.chance();
                after = original.returnHome() ? After.HOME : original.afterLocation() == null ? After.CONTINUE : After.PLACE;
                afterPlace = byId.get(original.afterLocation());
            }
        }

        void show() {
            LinearLayout fields = ScheduleDialogs.panel(activity);
            fields.setFocusableInTouchMode(true);
            label(fields, R.string.schedule_location_label);
            choose = action(fields, R.id.flex_destination);
            choose.setOnClickListener(view -> pickDestination());
            groupNote = ScheduleDialogs.addText(fields, activity.getString(R.string.flex_group_random), 13);
            tripButton = action(fields, R.id.group_trip);
            tripButton.setOnClickListener(view -> RoutineControls.groupTrip(activity, groupStops,
                    destination.members(byId).size(), settings -> {
                        groupStops = settings;
                        render();
                    }));
            arrivalLabel = label(fields, R.string.flex_arrival);
            modes(fields, R.id.flex_arrival_mode, R.string.flex_arrival_at, R.string.flex_arrival_between, arrivalWindow, ranged -> {
                arrivalWindow = ranged;
                if (ranged && latest == earliest) {
                    latest = (earliest + 60) % 1440;
                }
                render();
            });
            LinearLayout times = row(fields);
            first = action(times, R.id.flex_earliest);
            last = action(times, R.id.flex_latest);
            first.setOnClickListener(view -> pickTime(earliest, R.string.flex_earliest_label, value -> earliest = value));
            last.setOnClickListener(view -> pickTime(latest, R.string.flex_latest_label, value -> latest = value));
            ScheduleDialogs.addText(fields, activity.getString(R.string.flex_local_time), 13);

            stayLabel = label(fields, R.string.flex_stay_for);
            modes(fields, R.id.flex_stay_mode, R.string.flex_duration_fixed, R.string.flex_duration_range, durationRange, ranged -> {
                durationRange = ranged;
                render();
            });
            LinearLayout duration = row(fields);
            NumberField min = number(duration, R.id.flex_minimum, R.string.flex_minimum, original == null ? 30 : original.minimum());
            minLabel = min.label();
            minimum = min.input();
            maximum = number(duration, R.id.flex_maximum, R.string.flex_maximum, original == null ? 40 : original.maximum()).input();
            if (saved != null) {
                minimum.setText(saved.getString("minimum"));
                maximum.setText(saved.getString("maximum"));
            }
            repeat = action(fields, R.id.schedule_days);
            repeat.setOnClickListener(view -> ScheduleDialogs.chooseRepeat(activity, days, selected -> {
                days = selected;
                render();
            }));
            repeat.setVisibility(once() ? View.GONE : View.VISIBLE);
            chanceButton = action(fields, R.id.visit_probability);
            chanceButton.setVisibility(once() ? View.GONE : View.VISIBLE);
            chanceButton.setOnClickListener(view -> RoutineControls.probability(activity, chance, value -> {
                chance = value;
                render();
            }));
            priorityButton = action(fields, R.id.visit_priority);
            priorityButton.setOnClickListener(view -> RoutineControls.priority(activity, priority, value -> {
                priority = value;
                render();
            }));
            neighbors = new ScheduleNeighbors(activity, fields, previewWorker, day, once());
            neighbors.offerExtension(minute -> {
                latest = minute;
                arrivalWindow = true;
                RadioGroup modes = fields.findViewById(R.id.flex_arrival_mode);
                modes.check(modes.getChildAt(1).getId());
                render();
            });
            TextWatcher durationChanged = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) { refreshNeighbors(); }
                @Override public void afterTextChanged(Editable text) {}
            };
            minimum.addTextChangedListener(durationChanged);
            maximum.addTextChangedListener(durationChanged);

            afterLabel = label(fields, R.string.flex_after);
            afterButton = action(fields, R.id.flex_after);
            afterButton.setOnClickListener(view -> chooseAfter());
            afterHelp = ScheduleDialogs.addText(fields, "", 13);
            homeButton = action(fields, R.id.flex_home);
            homeButton.setOnClickListener(view -> pickHome());
            guidance = ScheduleDialogs.addText(fields, "", 13);
            guidance.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

            AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                    .setTitle(original == null ? R.string.flex_new_visit : R.string.flex_edit_visit)
                    .setView(ScheduleDialogs.scroll(fields)).setPositiveButton(R.string.save_location, null)
                    .setNegativeButton(android.R.string.cancel, null);
            if (once()) {
                builder.setTitle(activity.getString(R.string.only_date, RoutineControls.date(activity, day)));
            } else if (original != null) {
                builder.setNeutralButton(R.string.delete_location, null);
            }
            dialog = builder.show();
            activity.trackEditor(dialog, original == null ? null : original.id(), day, out -> {
                out.putBoolean("flexible", true);
                out.putString("id", id);
                out.putInt("chance", chance);
                out.putInt("continueChance", groupStops.chance());
                out.putInt("stopLimit", groupStops.limit());
                out.putInt("priority", priority);
                if (destination != null) out.putString("destination", destination.id());
                if (home != null) out.putString("home", home.id());
                if (afterPlace != null) out.putString("afterPlace", afterPlace.id());
                out.putString("after", after.name());
                ScheduleDialogs.writeDays(out, days);
                out.putBoolean("arrivalWindow", arrivalWindow);
                out.putBoolean("durationRange", durationRange);
                out.putInt("earliest", earliest);
                out.putInt("latest", latest);
                out.putString("minimum", minimum.getText().toString());
                out.putString("maximum", maximum.getText().toString());
            }, neighbors);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            fields.requestFocus();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> save());
            if (!once() && original != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> confirmDelete());
            }
            render();
            if (original == null && destination == null && saved == null) {
                pickDestination();
            }
        }

        private void pickDestination() {
            chooseLocation(activity, locations, R.string.flex_destination, false, selected -> {
                destination = selected;
                render();
            });
        }

        private void pickHome() {
            chooseHome(activity, locations, selected -> {
                home = selected;
                render();
            });
        }

        private void chooseAfter() {
            String[] actions = {activity.getString(R.string.flex_after_continue),
                    home == null ? activity.getString(R.string.flex_return_home) : activity.getString(R.string.flex_after_home_named, home.name()),
                    activity.getString(R.string.flex_after_place)};
            new AlertDialog.Builder(activity).setTitle(R.string.flex_after)
                    .setSingleChoiceItems(actions, after.ordinal(), (picker, which) -> {
                        picker.dismiss();
                        if (which == After.PLACE.ordinal()) {
                            chooseLocation(activity, locations, R.string.flex_choose_after, true, selected -> {
                                afterPlace = selected;
                                after = After.PLACE;
                                render();
                            });
                        } else {
                            after = After.values()[which];
                            render();
                            if (after == After.HOME && home == null) {
                                pickHome();
                            }
                        }
                    }).setNegativeButton(android.R.string.cancel, null).show();
        }

        private void pickTime(int value, int title, IntConsumer chosen) {
            TimePickerDialog clock = new TimePickerDialog(activity, (view, hour, minute) -> {
                chosen.accept(hour * 60 + minute);
                render();
            }, value / 60, value % 60, DateFormat.is24HourFormat(activity));
            clock.setTitle(title);
            clock.show();
        }

        private void render() {
            choose.setText(destination == null ? activity.getString(R.string.flex_destination) : destination.name());
            boolean group = destination != null && destination.group() != null;
            int members = group ? destination.members(byId).size() : 0;
            boolean multiple = members > 1 && groupStops.chance() > 0;
            groupNote.setVisibility(group ? View.VISIBLE : View.GONE);
            groupNote.setText(members < 2 ? R.string.group_trip_single : multiple
                    ? R.string.group_trip_note : R.string.flex_group_random);
            tripButton.setVisibility(members > 1 ? View.VISIBLE : View.GONE);
            tripButton.setText(multiple ? tripSummary(activity, groupStops, members) : activity.getString(R.string.group_trip_off));
            arrivalLabel.setText(multiple ? R.string.group_trip_arrival : R.string.flex_arrival);
            stayLabel.setText(multiple ? R.string.group_trip_stay : R.string.flex_stay_for);
            afterLabel.setText(multiple ? R.string.group_trip_after : R.string.flex_after);
            first.setText(activity.getString(arrivalWindow ? R.string.flex_from_time : R.string.flex_exact_arrival,
                    ScheduleDialogs.formatTime(activity, earliest)));
            last.setText(activity.getString(latest < earliest ? R.string.flex_latest_next_day : R.string.flex_until_time,
                    ScheduleDialogs.formatTime(activity, latest)));
            last.setVisibility(arrivalWindow ? View.VISIBLE : View.GONE);
            minLabel.setText(durationRange ? R.string.flex_minimum : R.string.flex_duration_minutes);
            ((View) maximum.getParent()).setVisibility(durationRange ? View.VISIBLE : View.GONE);
            chanceButton.setText(activity.getString(R.string.visit_chance, chance));
            priorityButton.setText(activity.getString(R.string.visit_priority, RoutineControls.tier(activity, priority)));
            repeat.setText(activity.getString(R.string.schedule_repeat_on, ScheduleDialogs.describeRepeat(activity, days)));
            afterButton.setText(switch (after) {
                case CONTINUE -> activity.getString(R.string.flex_after_continue);
                case HOME -> home == null ? activity.getString(R.string.flex_return_home) : activity.getString(R.string.flex_after_home_named, home.name());
                case PLACE -> afterPlace == null ? activity.getString(R.string.flex_choose_after)
                        : activity.getString(R.string.flex_after_place_named, afterPlace.name());
            });
            afterHelp.setText(after == After.CONTINUE ? R.string.flex_after_wait : R.string.flex_after_depart);
            homeButton.setText(home == null ? activity.getString(R.string.flex_choose_home) : activity.getString(R.string.flex_home_name, home.name()));
            homeButton.setVisibility(home == null || (!once() && after == After.HOME) ? View.VISIBLE : View.GONE);
            boolean emptyGroup = destination != null && destination.group() != null && destination.members(byId).isEmpty();
            guidance.setText(emptyGroup ? activity.getString(R.string.flex_visit_empty)
                    : home == null ? activity.getString(R.string.flex_home_needed_short) : "");
            guidance.setVisibility(guidance.length() == 0 ? View.GONE : View.VISIBLE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(destination != null && home != null && !emptyGroup
                    && (after != After.PLACE || afterPlace != null));
            refreshNeighbors();
        }

        private FlexibleStore.Visit draft() {
            int min = minutes(minimum);
            int max = durationRange ? minutes(maximum) : min;
            if (destination == null || (after == After.PLACE && afterPlace == null)
                    || min < 1 || max < min || max > FlexibleStore.MAX_STAY_MINUTES) {
                return null;
            }
            int endWindow = arrivalWindow ? latest : earliest;
            String next = after == After.PLACE ? afterPlace.id() : null;
            return new FlexibleStore.Visit(id, destination.id(), earliest, endWindow, min, max, days,
                    after == After.HOME, original == null ? 0 : original.savedAt(), next, chance, priority,
                    destination.group() == null ? FlexibleStore.GroupStops.SINGLE : groupStops);
        }

        private void refreshNeighbors() {
            FlexibleStore.Visit visit = draft();
            String homeId = home == null ? null : home.id();
            if (visit == null) {
                neighbors.update(null);
                return;
            }
            boolean edited = !visit.equals(original);
            neighbors.update(new ScheduleNeighbors.Draft(null, edited ? visit.savedAt(openedAt) : visit, homeId,
                    edited || !Objects.equals(homeId, FlexibleStore.home(activity))));
        }

        private void save() {
            FlexibleStore.Visit visit = draft();
            if (visit == null) {
                (durationRange && minutes(minimum) >= 1 ? maximum : minimum).setError(activity.getString(R.string.flex_invalid_stay));
                return;
            }
            if (once()) {
                if (activity.changeDate(id, day, new DayChanges.Change(null, visit.savedAt(System.currentTimeMillis())))) {
                    dialog.dismiss();
                }
                return;
            }
            if (!visit.equals(original) || !Objects.equals(home.id(), FlexibleStore.home(activity))) {
                if (!visit.equals(original)) {
                    visit = visit.savedAt(System.currentTimeMillis());
                }
                FlexibleStore.save(activity, visit, home.id());
                changed.run();
            }
            dialog.dismiss();
        }

        private void confirmDelete() {
            new AlertDialog.Builder(activity).setTitle(R.string.flex_delete)
                    .setPositiveButton(R.string.delete_location, (confirm, which) -> {
                        FlexibleStore.delete(activity, original.id());
                        dialog.dismiss();
                        changed.run();
                    }).setNegativeButton(android.R.string.cancel, null).show();
        }
    }

    static String tripSummary(Context context, FlexibleStore.GroupStops settings, int members) {
        int limit = Math.min(members, settings.limit());
        return context.getResources().getQuantityString(R.plurals.group_trip_summary, limit, settings.chance(), limit);
    }

    static String stay(Context context, FlexibleStore.Visit visit) {
        return visit.minimum() == visit.maximum() ? context.getString(R.string.flex_stay_exact, visit.minimum())
                : context.getString(R.string.flex_stay_range, visit.minimum(), visit.maximum());
    }

    private static int minutes(EditText field) {
        try {
            return Integer.parseInt(field.getText().toString().trim());
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static TextView label(LinearLayout fields, int text) {
        TextView label = ScheduleDialogs.addText(fields, fields.getContext().getString(text), 14);
        label.setTypeface(null, Typeface.BOLD);
        label.setPadding(0, dp(fields.getContext(), 8), 0, 0);
        return label;
    }

    private static LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(parent.getContext());
        parent.addView(row, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return row;
    }

    private static Button action(LinearLayout fields, int id) {
        Button button = ScheduleDialogs.button(fields, id);
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(CollectionScreenActivity.SOFT);
        surface.setCornerRadius(dp(fields.getContext(), 12));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2616664E), surface, null));
        button.setTextColor(CollectionScreenActivity.GREEN);
        if (fields.getOrientation() == LinearLayout.HORIZONTAL) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
            if (fields.getChildCount() > 1) {
                params.setMarginStart(dp(fields.getContext(), 8));
            }
            button.setLayoutParams(params);
        } else {
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) button.getLayoutParams();
            params.topMargin = dp(fields.getContext(), 4);
            params.bottomMargin = dp(fields.getContext(), 4);
        }
        return button;
    }

    private record NumberField(TextView label, EditText input) {}

    private static NumberField number(LinearLayout row, int id, int hint, int value) {
        LinearLayout field = new LinearLayout(row.getContext());
        field.setOrientation(LinearLayout.VERTICAL);
        row.addView(field, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        TextView label = ScheduleDialogs.addText(field, field.getContext().getString(hint), 13);
        label.setLabelFor(id);
        EditText input = new EditText(field.getContext());
        input.setId(id);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
        input.setText(String.format(field.getResources().getConfiguration().getLocales().get(0), "%d", value));
        field.addView(input, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        return new NumberField(label, input);
    }

    private static void modes(LinearLayout fields, int id, int single, int range, boolean ranged, Consumer<Boolean> selected) {
        RadioGroup group = new RadioGroup(fields.getContext());
        group.setId(id);
        group.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton exact = new RadioButton(fields.getContext());
        exact.setId(View.generateViewId());
        exact.setText(single);
        group.addView(exact, new RadioGroup.LayoutParams(0, WRAP_CONTENT, 1));
        RadioButton window = new RadioButton(fields.getContext());
        window.setId(View.generateViewId());
        window.setText(range);
        group.addView(window, new RadioGroup.LayoutParams(0, WRAP_CONTENT, 1));
        group.check(ranged ? window.getId() : exact.getId());
        group.setOnCheckedChangeListener((view, checked) -> selected.accept(checked == window.getId()));
        fields.addView(group, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
    }

    private static int dp(Context context, int size) {
        return Math.round(context.getResources().getDisplayMetrics().density * size);
    }
}
