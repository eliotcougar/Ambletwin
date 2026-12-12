package io.github.eliotcougar.ambletwin;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.SectionIndexer;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class ScheduleActivity extends CollectionScreenActivity {
    static final String ADD_VISIT = "add-visit-at";
    private Bundle restoring;
    private android.app.AlertDialog activeEditor;
    private java.util.function.Consumer<Bundle> saveDraft;
    private int loadedRoadVersion;

    static final String START_ON_MAP = "start-schedule-on-map";
    private record Row(String key, SchedulePlan.Entry interval, int endMinute, String name,
                       String recurrence, SchedulePlan.Drive drive, FlexibleStore.Visit visit) {
        Row(String key, SchedulePlan.Entry interval, int endMinute, String name, String recurrence, SchedulePlan.Drive drive) {
            this(key, interval, endMinute, name, recurrence, drive, null);
        }

        int startMinute() { return visit == null ? interval.startMinute() : visit.earliest(); }
    }
    private record ScrollPosition(String key, int index, int offset) {}

    private final ExecutorService zoneWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService routeWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService previewWorker = Executors.newSingleThreadExecutor();
    private final Runnable roadObserver = this::roadChanged;
    private final Runnable playbackObserver = this::playbackChanged;
    private final BroadcastReceiver clock = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (showingDay) {
                renderDay(false);
            }
        }
    };
    private ScheduleDays filter = ScheduleDays.DAILY;
    private boolean showingDay = true;
    private SchedulePlan plan;
    private ScheduleDayView dayView;
    private FrameLayout rules;
    private LinearLayout setupControls;
    private String playingOccurrence;
    private List<LocationLibrary.Entry> locations;
    private List<SchedulePlan.Entry> intervals;
    private List<FlexibleStore.Visit> visits;
    private FlexibleSchedule flexible;
    private Map<SchedulePlan.PairId, SchedulePlan.Drive> drives;
    private Map<SchedulePlan.PairId, SchedulePlan.AdjacentPoints> adjacent;
    private int workdays;
    private ListView list;
    private IntervalAdapter adapter;
    private TextView empty;
    private Button add;
    private Button filterButton;
    private Button addFixed;
    private Button dayTab;
    private Button stopsTab;
    private Button weekTab;
    private boolean showingWeek;
    private Button playback;
    private TextView playbackStatus;
    private LinearLayout routine;
    private Button retry;
    private TextView roadStatus;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollPosition position = null;
        if (state != null) {
            filter = new ScheduleDays(ScheduleDays.Kind.valueOf(state.getString("filterKind", ScheduleDays.Kind.SPECIFIC.name())),
                    state.getInt("filterMask", ScheduleDays.ALL));
            position = new ScrollPosition(state.getString("row"), state.getInt("index"), state.getInt("offset"));
            showingDay = state.getBoolean("showingDay", true);
            showingWeek = state.getBoolean("showingWeek");
        }
        LinearLayout root = column();
        root.setBackgroundColor(SURFACE);
        buildHeader(root);
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        LocalDate selectedDate = state != null && state.containsKey("planDate")
                ? LocalDate.ofEpochDay(state.getLong("planDate")) : null;
        dayView = new ScheduleDayView(this, selectedDate, () -> renderDay(true), this::chooseScope);
        content.addView(dayView.view, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        rules = new FrameLayout(this);
        content.addView(rules, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        buildList(rules);
        configureInsets(root);
        setContentView(root);
        reload(position);
        restoring = state == null ? null : state.getBundle("draft");
        if (restoring != null) {
            String rule = restoring.getString("rule");
            LocalDate day = restoring.containsKey("day") ? LocalDate.ofEpochDay(restoring.getLong("day")) : null;
            if (rule != null) {
                openRule(rule, day);
            } else if (restoring.getBoolean("flexible")) {
                FlexibleVisitDialogs.edit(this, locations, null, this::applyChanges, previewWorker, day);
            } else {
                ScheduleDialogs.edit(this, zoneWorker, this::applyChanges, locations, null, false, previewWorker, day);
            }
            restoring = null;
        } else if (state == null && getIntent().hasExtra(ADD_VISIT)) {
            FlexibleVisitDialogs.edit(this, locations, null, this::applyChanges, previewWorker, null);
        }
    }

    Bundle restoringDraft() { return restoring; }

    void trackEditor(android.app.AlertDialog dialog, String rule, LocalDate day,
                     java.util.function.Consumer<Bundle> save, ScheduleNeighbors neighbors) {
        activeEditor = dialog;
        saveDraft = out -> {
            out.putString("rule", rule);
            if (day != null) out.putLong("day", day.toEpochDay());
            save.accept(out);
        };
        dialog.setOnDismissListener(closed -> {
            neighbors.close();
            if (activeEditor == dialog) {
                activeEditor = null;
                saveDraft = null;
            }
        });
    }

    private void buildHeader(LinearLayout root) {
        LinearLayout header = column();
        header.setPadding(dp(16), dp(6), dp(16), dp(12));
        root.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        add = action(R.id.schedule_add_interval, GREEN, 0xFFFFFFFF);
        add.setText(R.string.schedule_add_visit);
        add.setOnClickListener(view -> FlexibleVisitDialogs.edit(this, locations, null, this::applyChanges,
                previewWorker, showingDay ? dayView.selectedDate() : null));
        header.addView(titleBar(R.string.schedule, R.string.schedule_back_to_map, add),
                new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(0, dp(9), 0, dp(8));
        header.addView(controls, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        playbackStatus = label(14, MUTED, true);
        playbackStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        controls.addView(playbackStatus, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        playback = action(R.id.schedule_enabled, MINT, GREEN);
        playback.setOnClickListener(view -> togglePlayback());
        controls.addView(playback, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        Button options = action(R.id.schedule_actions, SOFT, GREEN);
        options.setText("⋯");
        options.setContentDescription(getString(R.string.schedule_actions));
        options.setOnClickListener(this::showOptions);
        LinearLayout.LayoutParams optionParams = new LinearLayout.LayoutParams(dp(48), WRAP_CONTENT);
        optionParams.setMarginStart(dp(8));
        controls.addView(options, optionParams);

        LinearLayout tabs = new LinearLayout(this);
        header.addView(tabs, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        dayTab = action(R.id.schedule_day_plan, SOFT, GREEN);
        dayTab.setText(R.string.schedule_day_plan);
        dayTab.setOnClickListener(view -> showWeek(false));
        tabs.addView(dayTab, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        weekTab = action(R.id.schedule_week, SOFT, GREEN);
        weekTab.setText(R.string.schedule_week);
        weekTab.setOnClickListener(view -> showWeek(true));
        LinearLayout.LayoutParams weekParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, .75f);
        weekParams.setMarginStart(dp(6));
        tabs.addView(weekTab, weekParams);
        stopsTab = action(R.id.schedule_edit_stops, SOFT, GREEN);
        stopsTab.setText(R.string.schedule_edit_stops);
        stopsTab.setOnClickListener(view -> showRules());
        LinearLayout.LayoutParams stopParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        stopParams.setMarginStart(dp(8));
        tabs.addView(stopsTab, stopParams);

        setupControls = column();
        setupControls.setPadding(0, dp(8), 0, 0);
        header.addView(setupControls, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        filterButton = action(R.id.schedule_day_filter, SOFT, GREEN);
        filterButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        filterButton.setOnClickListener(view -> ScheduleDialogs.chooseFilter(this, filter, selection -> {
            if (!filter.equals(selection)) {
                filter = selection;
                render(null);
            }
        }));
        LinearLayout ruleActions = new LinearLayout(this);
        setupControls.addView(ruleActions, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        ruleActions.addView(filterButton, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        addFixed = action(View.NO_ID, MINT, GREEN);
        addFixed.setText(R.string.schedule_add_fixed);
        addFixed.setOnClickListener(view -> ScheduleDialogs.edit(this, zoneWorker, this::applyChanges, locations, null, false,
                previewWorker, null));
        LinearLayout.LayoutParams fixedParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        fixedParams.setMarginStart(dp(8));
        ruleActions.addView(addFixed, fixedParams);

        routine = column();
        routine.setPadding(0, dp(8), 0, 0);
        header.addView(routine, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout status = new LinearLayout(this);
        status.setGravity(Gravity.CENTER_VERTICAL);
        routine.addView(status, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        roadStatus = label(13, MUTED, false);
        roadStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.addView(roadStatus, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        retry = action(R.id.flex_roads_retry, SOFT, GREEN);
        retry.setText(R.string.flex_roads_retry);
        retry.setOnClickListener(view -> FlexibleRoads.prepare(this, true));
        status.addView(retry, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(OUTLINE);
        root.addView(divider, new LinearLayout.LayoutParams(MATCH_PARENT, dp(1)));
    }

    private void showOptions(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        if (showingDay) {
            if (!showingWeek && (!visits.isEmpty() || intervals.stream().anyMatch(interval -> {
                var place = LocationLibrary.find(this, interval.locationId());
                return place != null && place.group() != null;
            }))) menu.getMenu().add(0, R.string.day_roll, 0, R.string.day_roll);
            menu.getMenu().add(0, R.string.schedule_add_fixed, 0, R.string.schedule_add_fixed).setEnabled(!locations.isEmpty());
        }
        LocationLibrary.Entry home = findHome();
        menu.getMenu().add(0, R.string.flex_choose_home, 1, home == null ? getString(R.string.flex_choose_home)
                : getString(R.string.flex_home_name, home.name()));
        List<SchedulePlan.AdjacentPoints> pairs = new ArrayList<>();
        for (SchedulePlan.AdjacentPoints pair : adjacent.values()) {
            if (ScheduleStore.needsDrive(pair, drives.get(pair.id()))) {
                pairs.add(pair);
            }
        }
        if (!pairs.isEmpty()) {
            menu.getMenu().add(0, R.string.schedule_generate_drive, 2, R.string.schedule_generate_drive);
        }
        if (ScheduleStore.enabled(this)) {
            menu.getMenu().add(0, R.string.schedule_manual_mode, 3, R.string.schedule_manual_mode);
        }
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.string.day_roll) {
                regenerate(dayView.day());
            } else if (item.getItemId() == R.string.flex_choose_home) {
                FlexibleVisitDialogs.chooseHome(this, locations, entry -> {
                    FlexibleStore.setHome(this, entry.id());
                    applyChanges();
                });
            } else if (item.getItemId() == R.string.schedule_generate_drive) {
                ScheduleRouteDialogs.choose(this, routeWorker, pairs, drives, this::applyChanges);
            } else if (item.getItemId() == R.string.schedule_manual_mode) {
                ScheduleStore.setEnabled(this, false);
                applyChanges();
            } else {
                ScheduleDialogs.edit(this, zoneWorker, this::applyChanges, locations, null, false, previewWorker, dayView.selectedDate());
            }
            return true;
        });
        menu.show();
    }

    private void buildList(FrameLayout content) {
        list = new ListView(this);
        list.setId(R.id.schedule_intervals_list);
        list.setSaveEnabled(false);
        list.setDivider(new ColorDrawable(OUTLINE));
        list.setDividerHeight(dp(1));
        list.setFastScrollEnabled(true);
        list.setOnItemClickListener((parent, view, index, id) -> open(adapter.getItem(index)));
        adapter = new IntervalAdapter();
        list.setAdapter(adapter);
        content.addView(list, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        empty = label(16, MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(12), dp(24), dp(12));
        content.addView(empty, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        list.setEmptyView(empty);
    }

    private void open(Row row) {
        if (row.visit() != null) {
            FlexibleVisitDialogs.edit(this, locations, row.visit(), this::applyChanges, previewWorker, null);
        } else if (row.drive() != null) {
            ScheduleRouteDialogs.remove(this, row.drive(), this::applyChanges);
        } else {
            boolean hasDrive = drives.keySet().stream().anyMatch(id -> id.from().equals(row.interval().id()));
            ScheduleDialogs.edit(this, zoneWorker, this::applyChanges, locations, row.interval(), hasDrive, previewWorker, null);
        }
    }

    private FlexibleStore.Visit visitFor(String id) {
        for (var visit : visits) if (id.equals(visit.id())) return visit;
        return null;
    }

    int chanceFor(String id) {
        var visit = visitFor(id);
        return visit == null ? 100 : visit.chance();
    }

    String nameFor(String id, LocalDate date) {
        var change = plan.exceptions().get(date, id);
        String place = null;
        if (change != null && !change.skipped()) {
            place = change.visit() != null ? change.visit().location() : change.fixed().locationId();
        } else {
            var visit = visitFor(id);
            if (visit != null) place = visit.location();
            for (var entry : intervals) if (entry.id().equals(id)) place = entry.locationId();
        }
        if (place == null) return null;
        for (var location : locations) if (place.equals(location.id())) return location.name();
        return getString(R.string.schedule_location_missing);
    }

    private boolean started(String id, LocalDate day, Instant now) {
        if (day == null) return false;
        if (visitFor(id) != null) return flexible != null && flexible.started(day, id, now);
        for (var entry : intervals) {
            if (!entry.id().equals(id)) continue;
            var change = plan.exceptions().get(day, id);
            var stop = change == null || change.skipped() ? entry : change.fixed();
            if (!SchedulePlan.boundary(day, stop.startMinute(), stop.zone()).isAfter(now)) return true;
            var current = plan.targetAt(now);
            if (current != null && current.slot().scheduledDrive() && current.inInterval()
                    && (!current.isFlexible() || current.slot().entry().id().endsWith(":drive-FIXED"))) {
                var next = plan.fixedNextStartAfter(now);
                if (next != null && next.slot().entry().id().equals(id)
                        && next.start().atZone(stop.zone()).toLocalDate().equals(day)) return true;
            }
        }
        return false;
    }

    boolean changeDate(String id, LocalDate day, DayChanges.Change change) {
        Instant now = Instant.now();
        if (change != null && change.fixed() != null &&
                !SchedulePlan.boundary(day, change.fixed().startMinute(), change.fixed().zone()).isAfter(now)) {
            android.widget.Toast.makeText(this, R.string.future_stop, android.widget.Toast.LENGTH_LONG).show();
            return false;
        }
        if (started(id, day, now)) {
            android.widget.Toast.makeText(this, R.string.date_closed, android.widget.Toast.LENGTH_LONG).show();
            return false;
        }
        if (flexible != null) flexible.freeze(day, now);
        DayChanges.update(this, day, id, change);
        applyChanges();
        return true;
    }

    private void regenerate(LocalDate day) {
        new android.app.AlertDialog.Builder(this).setTitle(R.string.day_roll)
                .setMessage(getString(R.string.roll_message, RoutineControls.date(this, day)))
                .setPositiveButton(R.string.day_roll, (dialog, which) -> {
                    Instant now = Instant.now();
                    if (flexible != null) flexible.freeze(day, now);
                    plan.groupPicks().remember(this, plan.settledPicks(day, now), now);
                    DayChanges.regenerate(this, day, now);
                    applyChanges();
                    android.widget.Toast.makeText(this, R.string.roll_done, android.widget.Toast.LENGTH_SHORT).show();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseScope(String id, LocalDate day) {
        String name = nameFor(id, day);
        if (name == null || day == null) {
            openRule(id, null);
            return;
        }
        var change = plan.exceptions().get(day, id);
        var labels = new ArrayList<String>();
        var actions = new ArrayList<Runnable>();
        boolean locked = started(id, day, Instant.now());
        if (!locked) {
            if (change != null) {
                labels.add(getString(R.string.date_restore));
                actions.add(() -> changeDate(id, day, null));
            }
            if (flexible != null && flexible.omittedOn(day).contains(id)) {
                labels.add(getString(R.string.date_include));
                actions.add(() -> {
                    var visit = visitFor(id);
                    var forced = new FlexibleStore.Visit(id, visit.location(), visit.earliest(), visit.latest(), visit.minimum(),
                            visit.maximum(), visit.days(), visit.returnHome(), System.currentTimeMillis(), visit.afterLocation(),
                            100, visit.priority(), visit.groupStops());
                    changeDate(id, day, new DayChanges.Change(null, forced));
                });
            }
            labels.add(getString(R.string.date_edit));
            actions.add(() -> openRule(id, day));
            if (change == null || !change.skipped()) {
                labels.add(getString(R.string.date_skip));
                actions.add(() -> changeDate(id, day, new DayChanges.Change(null, null)));
            }
        }
        labels.add(getString(R.string.date_repeat));
        actions.add(() -> openRule(id, null));
        var dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(name + " · " + RoutineControls.date(this, day))
                .setNegativeButton(android.R.string.cancel, null);
        if (locked) dialog.setMessage(R.string.date_locked).setPositiveButton(R.string.date_repeat, (d, i) -> openRule(id, null));
        else dialog.setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run());
        dialog.show();
    }

    private void openRule(String id, LocalDate day) {
        DayChanges.Change change = day == null ? null : plan.exceptions().get(day, id);
        for (FlexibleStore.Visit visit : visits) {
            if (id.equals(visit.id())) {
                FlexibleVisitDialogs.edit(this, locations, change != null && change.visit() != null ? change.visit() : visit,
                        this::applyChanges, previewWorker, day);
                return;
            }
        }
        for (SchedulePlan.Drive drive : drives.values()) {
            if (id.equals(drive.route().entry().id())) {
                ScheduleRouteDialogs.remove(this, drive, this::applyChanges);
                return;
            }
        }
        for (SchedulePlan.Entry entry : intervals) {
            if (id.equals(entry.id())) {
                boolean hasDrive = drives.keySet().stream().anyMatch(pair -> pair.from().equals(id));
                ScheduleDialogs.edit(this, zoneWorker, this::applyChanges, locations,
                        change != null && change.fixed() != null ? change.fixed() : entry, hasDrive, previewWorker, day);
                return;
            }
        }
    }

    private void togglePlayback() {
        if (ScheduleStore.enabled(this) && MockLocationService.isRunning()) {
            MockLocationService.stop(this);
            return;
        }
        ScheduleStore.setEnabled(this, true);
        boolean notificationPrompt = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PERMISSION_GRANTED
                && !Place.preferences(this).getBoolean("notification_prompt_shown", false);
        if (!MockLocationService.isSelected(this) || !MockLocationService.locationEnabled(this) || notificationPrompt) {
            setResult(RESULT_OK, new Intent(START_ON_MAP));
            finish();
        } else {
            MockLocationService.apply(this);
        }
    }

    private void playbackChanged() {
        renderPlayback();
        SchedulePlan.Match match = MockLocationService.scheduledMatch();
        String next = match == null ? null : match.occurrenceId() + match.inInterval();
        if (!Objects.equals(playingOccurrence, next)) {
            playingOccurrence = next;
            if (showingDay) {
                renderDay(false);
            }
        }
    }

    private void renderPlayback() {
        var state = MockLocationService.state;
        boolean running = state == MockLocationService.State.ACTIVE && ScheduleStore.enabled(this);
        boolean pending = state == MockLocationService.State.STARTING || state == MockLocationService.State.STOPPING;
        playback.setText(running ? R.string.schedule_stop_playback : R.string.schedule_start_playback);
        playback.setEnabled(!pending && (running || !plan.isEmpty()));
        playback.setAlpha(playback.isEnabled() ? 1f : .5f);
        int problem = MockLocationService.errorMessage;
        playbackStatus.setText(problem != 0 ? problem : running ? R.string.schedule_playing
                : state == MockLocationService.State.ACTIVE ? R.string.schedule_manual_active : R.string.schedule_paused);
    }

    private void applyChanges() {
        if (MockLocationService.isRunning()) {
            if (!ScheduleStore.enabled(this) && MockTarget.load(this) == null) {
                MockLocationService.stop(this);
            } else {
                MockLocationService.apply(this);
            }
        }
        reload(scrollPosition());
        FlexibleRoads.prepare(this, false);
    }

    private void reload(ScrollPosition position) {
        loadedRoadVersion = FlexibleRoads.version();
        locations = LocationLibrary.entries(this);
        intervals = ScheduleStore.entries(this);
        visits = FlexibleStore.visits(this);
        workdays = ScheduleStore.workdays(this);
        plan = ScheduleStore.loadPlan(this);
        drives = plan.drives();
        flexible = plan.flexible();
        adjacent = plan.adjacentPoints(Instant.now());
        render(position);
    }

    private void render(ScrollPosition position) {
        add.setEnabled(!locations.isEmpty());
        add.setAlpha(locations.isEmpty() ? 0.55f : 1f);
        addFixed.setEnabled(add.isEnabled());
        addFixed.setAlpha(add.getAlpha());
        renderPlayback();
        renderRoutine();
        updateTabs();
        renderRules(position);
        if (showingDay) {
            renderDay(false);
        }
    }

    void showWeek(boolean selected) {
        showingWeek = selected;
        showingDay = true;
        updateTabs();
        renderDay(true);
    }

    private void showRules() {
        showingDay = false;
        showingWeek = false;
        updateTabs();
    }

    private void updateTabs() {
        dayView.view.setVisibility(showingDay ? View.VISIBLE : View.GONE);
        rules.setVisibility(showingDay ? View.GONE : View.VISIBLE);
        setupControls.setVisibility(showingDay ? View.GONE : View.VISIBLE);
        dayTab.setSelected(showingDay && !showingWeek);
        weekTab.setSelected(showingDay && showingWeek);
        weekTab.setBackground(surface(weekTab.isSelected() ? MINT : SOFT, 16, 0x2616664E));
        stopsTab.setSelected(!showingDay);
        dayTab.setBackground(surface(dayTab.isSelected() ? MINT : SOFT, 16, 0x2616664E));
        stopsTab.setBackground(surface(showingDay ? SOFT : MINT, 16, 0x2616664E));
    }

    private void renderDay(boolean resetScroll) {
        dayView.show(plan, Instant.now(), MockLocationService.isRunning() && ScheduleStore.enabled(this), resetScroll,
                !locations.isEmpty(), showingWeek);
    }

    private void renderRules(ScrollPosition position) {
        int filterMask = filter.effectiveMask(workdays);
        boolean allDays = filter.equals(ScheduleDays.DAILY);
        filterButton.setText(getString(R.string.schedule_show_days, ScheduleDialogs.filterLabel(this, filter)));
        List<Row> rows = rowsFor(filterMask, allDays);
        empty.setText(locations.isEmpty() ? R.string.schedule_empty_library
                : intervals.isEmpty() && visits.isEmpty() ? R.string.schedule_empty : R.string.schedule_filter_empty);
        adapter.replace(rows);
        if (position == null || rows.isEmpty()) {
            list.setSelectionFromTop(0, 0);
            return;
        }
        int index = Math.min(position.index(), rows.size() - 1);
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).key().equals(position.key())) {
                index = i;
                break;
            }
        }
        list.setSelectionFromTop(index, position.offset());
    }

    private LocationLibrary.Entry findHome() {
        String homeId = FlexibleStore.home(this);
        return locations.stream().filter(entry -> entry.id().equals(homeId) && FlexibleStore.isHome(entry))
                .findFirst().orElse(null);
    }

    private void renderRoutine() {
        if (visits.isEmpty() && !ScheduleStore.hasDrives(this)) {
            routine.setVisibility(View.GONE);
            return;
        }
        LocationLibrary.Entry homeEntry = findHome();
        Instant now = Instant.now();
        boolean preparing = FlexibleRoads.preparing();
        boolean missing = plan.drivePending || (flexible != null && flexible.needsRoads(now));
        boolean retryRoads = !preparing && (missing || FlexibleRoads.failed() || plan.driveUnavailable
                || (flexible != null && flexible.hasUnroutableRoads()));
        retry.setVisibility(retryRoads ? View.VISIBLE : View.GONE);
        String status = "";
        if (preparing) {
            status = FlexibleRoads.total() == 0 ? getString(R.string.flex_roads_preparing)
                    : getString(R.string.flex_roads_progress, FlexibleRoads.completed(), FlexibleRoads.total());
        } else if (homeEntry == null && !visits.isEmpty()) {
            status = getString(R.string.flex_home_required);
        } else if (FlexibleRoads.failed()) {
            status = getString(R.string.flex_roads_failed);
        } else if (plan.driveTooLong) {
            status = getString(R.string.drive_impossible);
        } else if (plan.driveUnavailable) {
            status = getString(R.string.retry_drive);
        } else if (missing) {
            status = getString(R.string.flex_roads_needed);
        }
        roadStatus.setText(status);
        roadStatus.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        routine.setVisibility(retryRoads || !status.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void roadChanged() {
        if (FlexibleRoads.preparing()) {
            renderRoutine();
        } else {
            reload(scrollPosition());
        }
    }

    private List<Row> rowsFor(int filterMask, boolean allDays) {
        Map<String, LocationLibrary.Entry> byId = new HashMap<>();
        for (LocationLibrary.Entry location : locations) {
            byId.put(location.id(), location);
        }
        Map<String, List<SchedulePlan.Drive>> outgoing = new HashMap<>();
        for (SchedulePlan.Drive drive : drives.values()) {
            if (!drive.hasVariants()) {
                outgoing.computeIfAbsent(drive.id().from(), ignored -> new ArrayList<>()).add(drive);
            }
        }
        List<Row> rows = new ArrayList<>();
        for (SchedulePlan.Entry interval : intervals) {
            int visibleDays = interval.days().effectiveMask(workdays) & filterMask;
            if (!allDays && visibleDays == 0) {
                continue;
            }
            LocationLibrary.Entry location = byId.get(interval.locationId());
            String title = location == null ? getString(R.string.schedule_location_missing) : location.name();
            int remaining = visibleDays;
            for (SchedulePlan.Drive drive : outgoing.getOrDefault(interval.id(), Collections.emptyList())) {
                SchedulePlan.AdjacentPoints pair = adjacent.get(drive.id());
                int departing = pair == null ? 0 : remaining & pair.startDays();
                if (departing != 0) {
                    SchedulePlan.Entry route = drive.route().entry();
                    rows.add(new Row(interval.id() + "/" + route.id(), interval, route.startMinute(), title,
                            ScheduleDialogs.describeDays(this, departing), null));
                    remaining &= ~departing;
                }
            }
            if (remaining != 0 || visibleDays == 0) {
                String repeat = remaining == visibleDays ? ScheduleDialogs.describeRepeat(this, interval.days())
                        : ScheduleDialogs.describeDays(this, remaining);
                rows.add(new Row(interval.id(), interval, interval.endMinute(), title, repeat, null));
            }
        }
        for (SchedulePlan.Drive drive : drives.values()) {
            SchedulePlan.Entry from = drive.points().from().entry();
            SchedulePlan.Entry route = drive.route().entry();
            SchedulePlan.AdjacentPoints pair = adjacent.get(drive.id());
            int days = pair == null ? 0 : pair.startDays();
            if (from.endMinute() < from.startMinute() && route.startMinute() < from.startMinute()) {
                days = ((days << 1) & ScheduleDays.ALL) | (days >> 6);
            }
            if (allDays || (days & filterMask) != 0) {
                String repeat = days == 0 ? getString(R.string.schedule_drive_no_occurrences) : ScheduleDialogs.describeDays(this, days);
                if (drive.hasVariants()) {
                    repeat = getString(R.string.library_entry_details, repeat,
                            getString(R.string.group_drive_earliest, drive.minutes()));
                }
                rows.add(new Row(route.id(), route, route.endMinute(), drive.route().target().center().label(), repeat, drive));
            }
        }
        for (FlexibleStore.Visit visit : visits) {
            if (!allDays && (visit.days().effectiveMask(workdays) & filterMask) == 0) {
                continue;
            }
            LocationLibrary.Entry location = byId.get(visit.location());
            String title = location == null ? getString(R.string.schedule_location_missing) : location.name();
            String detail = getString(R.string.library_entry_details, ScheduleDialogs.describeRepeat(this, visit.days()),
                    FlexibleVisitDialogs.stay(this, visit));
            if (visit.chance() != 100 || visit.priority() != 1) {
                detail += "\n" + getString(R.string.preference_detail, visit.chance(), RoutineControls.tier(this, visit.priority()));
            }
            if (location != null && location.group() != null && visit.groupStops().chance() > 0
                    && location.group().ids().size() > 1) {
                detail += "\n" + FlexibleVisitDialogs.tripSummary(this, visit.groupStops(), location.group().ids().size());
            }
            if (visit.returnHome()) {
                detail = getString(R.string.library_entry_details, detail, getString(R.string.flex_returns_home));
            } else if (visit.afterLocation() != null) {
                LocationLibrary.Entry after = byId.get(visit.afterLocation());
                detail = getString(R.string.library_entry_details, detail, getString(R.string.flex_after_place_named,
                        after == null ? getString(R.string.schedule_rule_missing) : after.name()));
            }
            rows.add(new Row(visit.id(), null, visit.latest(), title, detail, null, visit));
        }
        rows.sort(Comparator.comparingInt(Row::startMinute).thenComparingInt(Row::endMinute));
        return rows;
    }

    private ScrollPosition scrollPosition() {
        int first = list.getFirstVisiblePosition();
        if (list.getChildCount() == 0 || first >= adapter.getCount()) {
            return null;
        }
        return new ScrollPosition(adapter.getItem(first).key(), first, list.getChildAt(0).getTop());
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (activeEditor != null && activeEditor.isShowing()) {
            Bundle draft = new Bundle();
            saveDraft.accept(draft);
            out.putBundle("draft", draft);
        }
        out.putString("filterKind", filter.kind().name());
        out.putInt("filterMask", filter.mask());
        out.putBoolean("showingDay", showingDay);
        out.putBoolean("showingWeek", showingWeek);
        if (dayView.selectedDate() != null) {
            out.putLong("planDate", dayView.selectedDate().toEpochDay());
        }
        ScrollPosition position = scrollPosition();
        if (position != null) {
            out.putString("row", position.key());
            out.putInt("index", position.index());
            out.putInt("offset", position.offset());
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (loadedRoadVersion != FlexibleRoads.version()) reload(scrollPosition());
        FlexibleRoads.observe(roadObserver);
        MockLocationService.observe(playbackObserver);
        IntentFilter updates = new IntentFilter(Intent.ACTION_TIME_TICK);
        updates.addAction(Intent.ACTION_TIME_CHANGED);
        updates.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clock, updates);
        FlexibleRoads.prepare(this, false);
    }

    @Override protected void onStop() {
        unregisterReceiver(clock);
        MockLocationService.removeObserver(playbackObserver);
        FlexibleRoads.removeObserver(roadObserver);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (activeEditor != null) activeEditor.dismiss();
        routeWorker.shutdownNow();
        zoneWorker.shutdownNow();
        previewWorker.shutdownNow();
        super.onDestroy();
    }

    private final class IntervalAdapter extends BaseAdapter implements SectionIndexer {
        private final SparseArray<String> times = new SparseArray<>();
        private final List<Integer> sectionStarts = new ArrayList<>();
        private List<Row> rows = Collections.emptyList();
        private String[] sections = new String[0];

        void replace(List<Row> updated) {
            rows = updated;
            sectionStarts.clear();
            List<String> labels = new ArrayList<>();
            int previousHour = -1;
            for (int position = 0; position < rows.size(); position++) {
                int hour = getItem(position).startMinute() / 60;
                if (hour != previousHour) {
                    sectionStarts.add(position);
                    labels.add(time(hour * 60));
                    previousHour = hour;
                }
            }
            sections = labels.toArray(new String[0]);
            notifyDataSetChanged();
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Row getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public String[] getSections() { return sections; }

        @Override public int getPositionForSection(int section) {
            return sectionStarts.isEmpty() ? 0 : sectionStarts.get(Math.min(Math.max(0, section), sectionStarts.size() - 1));
        }

        @Override public int getSectionForPosition(int position) {
            int section = sectionStarts.size() - 1;
            while (section > 0 && sectionStarts.get(section) > position) {
                section--;
            }
            return Math.max(section, 0);
        }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            IntervalRow view = convertView instanceof IntervalRow recycled ? recycled : new IntervalRow();
            Row row = getItem(position);
            SchedulePlan.Entry entry = row.interval();
            String start = time(row.startMinute());
            String end = time(row.endMinute());
            boolean overnight = row.endMinute() < row.startMinute();
            if (row.visit() != null) {
                boolean exact = row.endMinute() == row.startMinute();
                view.start.setText(getString(exact ? R.string.flex_exact_arrival : R.string.flex_earliest, start));
                view.start.setContentDescription(null);
                view.end.setVisibility(exact ? View.GONE : View.VISIBLE);
                view.end.setText(getString(R.string.flex_latest, end));
                view.end.setContentDescription(null);
                view.nextDay.setVisibility(overnight ? View.VISIBLE : View.GONE);
                view.title.setText(row.name());
                view.title.setTextColor(INK);
                view.details.setText(row.recurrence());
                return view;
            }
            view.start.setText(start);
            view.start.setContentDescription(getString(R.string.schedule_start_time, start));
            view.end.setVisibility(View.VISIBLE);
            view.end.setText(getString(R.string.schedule_list_end, end));
            view.end.setContentDescription(getString(overnight ? R.string.schedule_next_day_end : R.string.schedule_end_time, end));
            view.nextDay.setVisibility(overnight ? View.VISIBLE : View.GONE);
            view.title.setText(row.name());
            view.title.setTextColor(row.drive() == null ? INK : GREEN);
            view.details.setText(getString(R.string.schedule_list_details, row.recurrence(), entry.zone().getId()));
            return view;
        }

        private String time(int minute) {
            String text = times.get(minute);
            if (text == null) {
                text = ScheduleDialogs.formatTime(ScheduleActivity.this, minute);
                times.put(minute, text);
            }
            return text;
        }
    }

    private final class IntervalRow extends LinearLayout {
        private final TextView start = label(16, INK, true);
        private final TextView end = label(14, MUTED, false);
        private final TextView nextDay = label(12, MUTED, false);
        private final TextView title = label(16, INK, true);
        private final TextView details = label(13, MUTED, false);

        IntervalRow() {
            super(ScheduleActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(72));
            setPaddingRelative(dp(18), dp(10), dp(26), dp(10));

            LinearLayout time = column();
            time.addView(start);
            time.addView(end);
            nextDay.setText(R.string.schedule_list_next_day);
            nextDay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            time.addView(nextDay);
            addView(time, wideLayout() ? new LinearLayout.LayoutParams(dp(116), WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));

            LinearLayout label = column();
            label.setPaddingRelative(dp(12), 0, 0, 0);
            label.addView(title);
            details.setPadding(0, dp(3), 0, 0);
            label.addView(details);
            addView(label, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 2.4f));
        }
    }

}
