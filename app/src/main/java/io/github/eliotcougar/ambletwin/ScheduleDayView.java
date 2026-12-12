package io.github.eliotcougar.ambletwin;

import android.app.DatePickerDialog;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class ScheduleDayView {
    private record Row(String key, String time, String title, String details, String rule, LocalDate day,
                       boolean current, boolean warning) {}

    private final ScheduleActivity activity;
    final LinearLayout view;
    private final Runnable dayChanged;
    private final Button date;
    private final LinearLayout navigation;
    private final LinearLayout shortcuts;
    private final Button previous;
    private final Button following;
    private final ListView list;
    private final DayAdapter adapter;
    private final TextView empty;
    private LocalDate selectedDate;
    private LocalDate today;
    private boolean week;
    private static boolean header(Row row) { return row.key().startsWith("day/"); }

    ScheduleDayView(ScheduleActivity activity, LocalDate selectedDate, Runnable dayChanged, BiConsumer<String, LocalDate> edit) {
        this.activity = activity;
        this.selectedDate = selectedDate;
        this.dayChanged = dayChanged;
        view = activity.column();

        shortcuts = new LinearLayout(activity);
        shortcuts.setId(R.id.week_jump);
        shortcuts.setPadding(activity.dp(10), activity.dp(6), activity.dp(10), activity.dp(6));
        view.addView(shortcuts, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        for (int i = 0; i < 7; i++) {
            var jump = activity.action(View.NO_ID, CollectionScreenActivity.SOFT, CollectionScreenActivity.GREEN);
            jump.setSingleLine(false);
            jump.setMaxLines(2);
            jump.setPadding(0, 0, 0, 0);
            jump.setMinWidth(0);
            jump.setTextSize(13);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
            size.setMargins(activity.dp(2), 0, activity.dp(2), 0);
            shortcuts.addView(jump, size);
        }
        LinearLayout days = navigation = new LinearLayout(activity);
        days.setGravity(Gravity.CENTER_VERTICAL);
        days.setPadding(activity.dp(16), activity.dp(6), activity.dp(16), activity.dp(8));
        view.addView(days, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        previous = activity.action(R.id.schedule_previous_day, CollectionScreenActivity.SOFT, CollectionScreenActivity.GREEN);
        previous.setText("‹");
        previous.setContentDescription(activity.getString(R.string.schedule_previous_day));
        previous.setOnClickListener(view -> changeDate(day().minusDays(1)));
        days.addView(previous, new LinearLayout.LayoutParams(activity.dp(48), WRAP_CONTENT));
        date = activity.action(R.id.schedule_date, CollectionScreenActivity.SOFT, CollectionScreenActivity.GREEN);
        date.setOnClickListener(view -> chooseDate());
        LinearLayout.LayoutParams dateParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        dateParams.setMargins(activity.dp(8), 0, activity.dp(8), 0);
        days.addView(date, dateParams);
        following = activity.action(R.id.schedule_next_day, CollectionScreenActivity.SOFT, CollectionScreenActivity.GREEN);
        following.setText("›");
        following.setContentDescription(activity.getString(R.string.schedule_next_day));
        following.setOnClickListener(view -> changeDate(day().plusDays(1)));
        days.addView(following, new LinearLayout.LayoutParams(activity.dp(48), WRAP_CONTENT));

        FrameLayout body = new FrameLayout(activity);
        view.addView(body, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        list = new ListView(activity);
        list.setId(R.id.schedule_plan_entries);
        list.setSaveEnabled(false);
        list.setDivider(new ColorDrawable(CollectionScreenActivity.OUTLINE));
        list.setDividerHeight(activity.dp(1));
        list.setFastScrollEnabled(true);
        adapter = new DayAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, index, id) -> {
            Row row = adapter.getItem(index);
            if (header(row)) {
                this.selectedDate = row.day();
                activity.showWeek(false);
            } else if (row.rule() != null) {
                edit.accept(row.rule(), row.day());
            }
        });
        body.addView(list, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        empty = activity.label(16, CollectionScreenActivity.MUTED, false);
        empty.setText(R.string.schedule_timeline_empty);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(activity.dp(24), 0, activity.dp(24), 0);
        body.addView(empty, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        list.setEmptyView(empty);
    }

    LocalDate selectedDate() { return selectedDate; }

    void show(SchedulePlan plan, Instant now, boolean running, boolean resetScroll,
              boolean hasLocations, boolean weekly) {
        this.week = weekly;
        today = now.atZone(plan.calendarZone(now)).toLocalDate();
        LocalDate displayed = day();
        navigation.setVisibility(week ? View.GONE : View.VISIBLE);
        shortcuts.setVisibility(week ? View.VISIBLE : View.GONE);
        String dayText = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(activity.getResources().getConfiguration().getLocales().get(0)).format(displayed);
        date.setText(displayed.equals(today) ? activity.getString(R.string.schedule_today_date, dayText) : dayText);
        previous.setEnabled(displayed.isAfter(today));
        previous.setAlpha(previous.isEnabled() ? 1f : .45f);
        following.setEnabled(displayed.isBefore(limit()));
        following.setAlpha(following.isEnabled() ? 1f : .45f);
        empty.setText(hasLocations ? R.string.schedule_timeline_empty : R.string.schedule_empty_library);

        List<Row> rows = new ArrayList<>();
        if (plan.flexible() != null) plan.flexible().prepareThrough(now, displayed.plusDays(week ? 8 : 2));
        for (int i = 0; i < (week ? 7 : 1); i++) {
            LocalDate day = displayed.plusDays(i);
            if (week) {
                String title = DateTimeFormatter.ofPattern("EEEE, MMM d",
                        activity.getResources().getConfiguration().getLocales().get(0)).format(day);
                rows.add(new Row("day/" + day, "", title, "", null, day, false, false));
            }
            int count = rows.size();
            for (var conflict : plan.overlaps(day)) {
                var stop = conflict.second();
                String id = stop.slot().entry().id();
                String first = conflict.first().slot().target().center().title(activity);
                boolean same = conflict.first().start().equals(stop.start());
                rows.add(new Row("overlap/" + day + id, activity.getString(R.string.fixed_overlap),
                        stop.slot().target().center().title(activity),
                        activity.getString(same ? R.string.fixed_overlap_same : R.string.fixed_overlap_body, first),
                        id, day, false, true));
            }
            if (plan.flexible() != null && !FlexibleRoads.preparing()) {
                for (String visit : plan.flexible().missedOn(now, day)) {
                    String name = activity.nameFor(visit, day);
                    if (name != null) rows.add(new Row("warning/" + day + visit, activity.getString(R.string.visit_unplaced), name,
                            ScheduleDialogs.explain(activity, plan.flexible().problem(day, visit)), visit, day, false, true));
                }
            }
            if (week) {
                boolean warning = rows.size() > count;
                int anchorIndex = count - 1;
                Button shortcut = (Button) shortcuts.getChildAt(i);
                String weekday = day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT,
                        activity.getResources().getConfiguration().getLocales().get(0));
                String caption = weekday + "\n" + day.getDayOfMonth() + (warning ? " !" : "");
                shortcut.setText(caption);
                shortcut.setTextColor(warning ? 0xFFA72F26 : CollectionScreenActivity.GREEN);
                shortcut.setContentDescription(activity.getString(warning ? R.string.week_day_conflict : R.string.week_jump,
                        RoutineControls.date(activity, day)));
                shortcut.setBackground(activity.surface(warning ? 0xFFFFECE9 : day.equals(today)
                        ? CollectionScreenActivity.MINT : CollectionScreenActivity.SOFT, 12, 0x2616664E));
                shortcut.setOnClickListener(v -> list.setSelectionFromTop(anchorIndex, 0));
            }
            for (SchedulePlan.Moment moment : plan.localDayTimeline(day, now)) {
                rows.add(row(moment, now, running, plan, day));
            }
            for (var edit : plan.exceptions().edits.entrySet()) {
                var key = edit.getKey();
                if (!day.equals(key.day()) || !edit.getValue().skipped()) continue;
                String name = activity.nameFor(key.id(), day);
                if (name != null) rows.add(new Row("skip/" + key, activity.getString(R.string.date_skipped), name,
                        activity.getString(R.string.date_skipped_hint), key.id(), day, false, false));
            }
            if (plan.flexible() != null) {
                for (String rule : plan.flexible().omittedOn(day)) {
                    String name = activity.nameFor(rule, day);
                    if (name != null) rows.add(new Row("omit/" + day + rule, activity.getString(R.string.date_omitted), name,
                            activity.getString(R.string.date_omitted_hint, activity.chanceFor(rule)), rule, day, false, false));
                }
            }
            if (week && rows.size() == count) rows.add(new Row("empty/" + day, "", activity.getString(R.string.week_empty),
                    "", null, day, false, false));
        }
        int first = list.getFirstVisiblePosition();
        Row anchor = first >= 0 && first < adapter.getCount() ? adapter.getItem(first) : null;
        int offset = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        adapter.replace(rows);
        if (resetScroll) {
            list.setSelectionFromTop(0, 0);
        } else if (anchor != null) {
            for (int index = 0; index < rows.size(); index++) {
                if (rows.get(index).key().equals(anchor.key())) {
                    list.setSelectionFromTop(index, offset);
                    return;
                }
            }
        }
    }

    private Row row(SchedulePlan.Moment moment, Instant now, boolean running, SchedulePlan plan, LocalDate day) {
        SchedulePlan.Match match = moment.match();
        String id = match.slot().entry().id();
        var kind = match.isFlexible() ? FlexibleSchedule.segmentKind(id) : null;
        String rule = match.isFlexible() ? FlexibleSchedule.visitId(id) : id;
        String name = match.slot().target().center().title(activity);
        String title = name;
        String note = "";
        if (kind == FlexibleSchedule.Kind.HOME) {
            title = activity.getString(R.string.schedule_timeline_home, name);
        } else if (kind == FlexibleSchedule.Kind.WAIT || !match.inInterval()) {
            title = activity.getString(R.string.schedule_timeline_wait, name);
        } else if (kind == FlexibleSchedule.Kind.DRIVE || (kind == null && match.slot().scheduledDrive())) {
            title = activity.getString(R.string.schedule_timeline_drive, name);
        } else if (kind == FlexibleSchedule.Kind.VISIT) {
            String number = FlexibleSchedule.stopNumber(id);
            title = number == null ? activity.getString(R.string.schedule_timeline_visit, name)
                    : activity.getString(R.string.group_trip_position, number, name);
        } else if (kind == FlexibleSchedule.Kind.AFTER) {
            title = activity.getString(R.string.schedule_timeline_after, name);
        } else {
            note = activity.getString(R.string.schedule_timeline_fixed);
        }
        ZoneId localZone = match.slot().entry().zone();
        note = note.isEmpty() ? localZone.getId() : activity.getString(R.string.library_entry_details, note, localZone.getId());
        String time = timeRange(moment.from(), moment.to(), localZone);
        LocalDate scheduledDay = match.isFlexible() ? FlexibleSchedule.visitDate(id) : match.start().atZone(localZone).toLocalDate();
        if (!match.isFlexible() && match.slot().scheduledDrive()) {
            // Day and Week actions affect one destination. Removing a recurring drive belongs in Edit stops.
            var destination = plan.fixedNextStartAfter(match.start());
            rule = destination == null ? null : destination.slot().entry().id();
            if (destination != null) scheduledDay = destination.start().atZone(destination.slot().entry().zone()).toLocalDate();
        }
        if (rule != null && plan.exceptions().get(scheduledDay, rule) != null) {
            note = activity.getString(R.string.library_entry_details, activity.getString(R.string.date_changed), note);
        }
        return new Row(day + "/" + id + '/' + match.occurrenceId() + '/' + match.inInterval(), time, title, note, rule, scheduledDay,
                running && !now.isBefore(moment.from()) && now.isBefore(moment.to()), false);
    }

    private String timeRange(Instant from, Instant to, ZoneId zone) {
        var first = from.atZone(zone);
        var last = to.atZone(zone);
        boolean endsAtMidnight = to.equals(first.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant());
        if (endsAtMidnight && from.equals(first.toLocalDate().atStartOfDay(zone).toInstant())) {
            return activity.getString(R.string.schedule_timeline_all_day);
        }
        boolean seconds = from.getEpochSecond() / 60 == to.getEpochSecond() / 60;
        if (seconds) {
            String pattern = android.text.format.DateFormat.is24HourFormat(activity) ? "HH:mm:ss" : "h:mm:ss a";
            DateTimeFormatter clock = DateTimeFormatter.ofPattern(pattern, activity.getResources().getConfiguration().getLocales().get(0)).withZone(zone);
            return activity.getString(R.string.flex_preview_time, clock.format(from), clock.format(to));
        }
        return activity.getString(R.string.flex_preview_time,
                ScheduleDialogs.formatTime(activity, first.getHour() * 60 + first.getMinute()),
                endsAtMidnight ? activity.getString(R.string.schedule_timeline_midnight)
                        : ScheduleDialogs.formatTime(activity, last.getHour() * 60 + last.getMinute()));
    }

    private LocalDate limit() { return today.plusDays(7); }

    LocalDate day() {
        if (week || selectedDate == null || selectedDate.isBefore(today)) {
            return today;
        }
        LocalDate lastDay = limit();
        return selectedDate.isAfter(lastDay) ? lastDay : selectedDate;
    }

    private void changeDate(LocalDate day) {
        selectedDate = day.equals(today) ? null : day;
        dayChanged.run();
    }

    private void chooseDate() {
        LocalDate current = day();
        DatePickerDialog dialog = new DatePickerDialog(activity, (picker, year, month, day) ->
                changeDate(LocalDate.of(year, month + 1, day)), current.getYear(), current.getMonthValue() - 1, current.getDayOfMonth());
        dialog.setTitle(R.string.schedule_choose_date);
        // The native picker encodes its date bounds in the device zone.
        ZoneId pickerZone = ZoneId.systemDefault();
        dialog.getDatePicker().setMinDate(today.atStartOfDay(pickerZone).toInstant().toEpochMilli());
        dialog.getDatePicker().setMaxDate(limit().atStartOfDay(pickerZone).toInstant().toEpochMilli());
        dialog.show();
    }

    private final class DayAdapter extends BaseAdapter {
        private List<Row> rows = List.of();

        void replace(List<Row> next) {
            rows = next;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Row getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Card card = recycled instanceof Card existing ? existing : new Card();
            Row row = getItem(position);
            card.setBackgroundColor(header(row) ? CollectionScreenActivity.SOFT
                    : row.current() ? CollectionScreenActivity.MINT : CollectionScreenActivity.SURFACE);
            card.title.setTextColor(header(row) ? CollectionScreenActivity.GREEN : CollectionScreenActivity.INK);
            card.time.setVisibility(row.time().isEmpty() ? View.GONE : View.VISIBLE);
            card.setGravity(Gravity.CENTER_VERTICAL);
            int vertical = activity.dp(week ? 5 : 10);
            card.setPadding(activity.dp(20), vertical, activity.dp(20), vertical);
            card.setMinimumHeight(activity.dp(week ? 48 : 68));
            card.time.setText(row.current() ? activity.getString(R.string.library_entry_details,
                    activity.getString(R.string.schedule_timeline_now), row.time()) : row.time());
            card.time.setTextColor(row.warning() ? 0xFFA72F26 : CollectionScreenActivity.GREEN);
            card.title.setText(row.title());
            card.note.setText(row.details());
            card.note.setVisibility(row.details().isEmpty() ? View.GONE : View.VISIBLE);
            return card;
        }
    }

    private final class Card extends LinearLayout {
        private final TextView time = activity.label(14, CollectionScreenActivity.GREEN, true);
        private final TextView title = activity.label(17, CollectionScreenActivity.INK, true);
        private final TextView note = activity.label(13, CollectionScreenActivity.MUTED, false);

        Card() {
            super(activity);
            setOrientation(VERTICAL);
            setMinimumHeight(activity.dp(68));
            setPadding(activity.dp(20), activity.dp(10), activity.dp(20), activity.dp(10));
            addView(time, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            addView(title, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            addView(note, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
    }
}
