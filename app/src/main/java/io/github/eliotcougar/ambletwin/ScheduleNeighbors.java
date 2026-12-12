package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

final class ScheduleNeighbors {
    record Draft(SchedulePlan.Entry interval, FlexibleStore.Visit visit, String home, boolean changed) {}

    private final Activity activity;
    private final ExecutorService worker;
    private final LocalDate day;
    private final boolean once;
    private final LinearLayout panel;
    private final TextView status;
    private final TextView previous;
    private final TextView trip;
    private android.widget.Button suggestion;
    private int proposedMinute;
    private final TextView next;
    private final Runnable compute = this::calculate;
    private Draft draft;
    private final Runnable roadsReady = () -> {
        if (!FlexibleRoads.preparing() && draft != null) {
            refresh();
        }
    };
    private Future<?> request;
    private int generation;

    ScheduleNeighbors(Activity activity, LinearLayout contents, ExecutorService worker, LocalDate day, boolean once) {
        this.once = once;
        this.activity = activity;
        this.worker = worker;
        this.day = day;
        panel = new LinearLayout(activity);
        panel.setId(R.id.schedule_adjacent_stops);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(CollectionScreenActivity.SOFT);
        surface.setCornerRadius(dp(12));
        panel.setBackground(surface);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        params.bottomMargin = dp(6);
        contents.addView(panel, params);
        TextView title = ScheduleDialogs.addText(panel, activity.getString(R.string.schedule_adjacent_title), 14);
        title.setTextColor(CollectionScreenActivity.INK);
        title.setTypeface(null, Typeface.BOLD);
        status = ScheduleDialogs.addText(panel, activity.getString(R.string.schedule_adjacent_choose), 13);
        status.setTextColor(CollectionScreenActivity.MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        previous = neighborView(R.id.schedule_previous_stop);
        trip = neighborView(R.id.group_trip_preview);
        trip.setTextColor(CollectionScreenActivity.GREEN);
        next = neighborView(R.id.schedule_next_stop);
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                FlexibleRoads.observe(roadsReady);
            }

            @Override public void onViewDetachedFromWindow(View view) {
                close();
            }
        });
    }

    void offerExtension(java.util.function.IntConsumer apply) {
        suggestion = ScheduleDialogs.button(panel, R.id.extend_arrival);
        suggestion.setTextColor(CollectionScreenActivity.GREEN);
        suggestion.setVisibility(View.GONE);
        suggestion.setOnClickListener(view -> apply.accept(proposedMinute));
    }

    private void showExtension(FlexibleSchedule.Problem problem, FlexibleStore.Visit visit) {
        if (suggestion == null || visit == null || problem.reason() != FlexibleSchedule.Reason.LATE) return;
        long extra = (problem.ready() + problem.travel() - problem.latest() + 59_999) / 60_000;
        int length = Math.floorMod(visit.latest() - visit.earliest(), 1440);
        if (extra < 1 || length + extra >= 1440) return;
        proposedMinute = (visit.latest() + (int) extra) % 1440;
        String proposed = ScheduleDialogs.formatTime(activity, proposedMinute);
        if (proposedMinute < visit.earliest()) proposed = activity.getString(R.string.arrival_tomorrow, proposed);
        suggestion.setText(activity.getString(R.string.extend_arrival, proposed));
        suggestion.setVisibility(View.VISIBLE);
    }

    private TextView neighborView(int id) {
        TextView view = ScheduleDialogs.addText(panel, "", 13);
        view.setId(id);
        view.setTextColor(CollectionScreenActivity.INK);
        view.setPadding(0, dp(5), 0, 0);
        view.setVisibility(View.GONE);
        return view;
    }

    void update(Draft nextDraft) {
        if (!Objects.equals(draft, nextDraft)) {
            draft = nextDraft;
            refresh();
        }
    }

    private void refresh() {
        cancelPending();
        if (suggestion != null) suggestion.setVisibility(View.GONE);
        previous.setVisibility(View.GONE);
        trip.setVisibility(View.GONE);
        next.setVisibility(View.GONE);
        status.setText(draft == null ? R.string.schedule_adjacent_choose : R.string.schedule_adjacent_calculating);
        if (draft != null) {
            panel.postDelayed(compute, 180);
        }
    }

    void close() {
        FlexibleRoads.removeObserver(roadsReady);
        cancelPending();
    }

    private void cancelPending() {
        generation++;
        panel.removeCallbacks(compute);
        if (request != null) {
            request.cancel(true);
            request = null;
        }
    }

    private void calculate() {
        if (activity.isDestroyed() || worker.isShutdown()) {
            return;
        }
        int token = generation;
        Draft snapshot = draft;
        request = worker.submit(() -> {
            try {
                preview(snapshot, token);
            } catch (RuntimeException error) {
                if (Thread.currentThread().isInterrupted()) return;
                android.util.Log.w("Ambletwin", "Could not calculate adjacent stops", error);
                activity.runOnUiThread(() -> {
                    if (token == generation && panel.isAttachedToWindow()) status.setText(R.string.preview_unavailable);
                });
            }
        });
    }

    private void preview(Draft snapshot, int token) {
        SchedulePlan plan = snapshot.changed() ? ScheduleStore.previewPlan(activity, snapshot.interval(), snapshot.visit(), snapshot.home(), once ? day : null)
                : ScheduleStore.loadPlan(activity);
        Instant now = Instant.now();
        AdjacentStops.Focus focus = focus(snapshot, plan, now);
        var result = AdjacentStops.calculate(plan, focus, now, ScheduleStore.workdays(activity));
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        Map<String, FlexibleStore.Visit> visits = new HashMap<>();
        for (FlexibleStore.Visit visit : FlexibleStore.visits(activity)) {
            visits.put(visit.id(), visit);
        }
        boolean pendingTrip = plan.flexible() != null && snapshot.visit() != null &&
                snapshot.visit().groupStops().chance() > 0 && plan.flexible().partialTrip(result.date(), focus.rule());
        var problem = plan.flexible() == null ? null : plan.flexible().problem(result.date(), focus.rule());
        activity.runOnUiThread(() -> {
            if (token == generation && !activity.isDestroyed() && panel.isAttachedToWindow()) {
                display(result, visits, plan.exceptions());
                if (pendingTrip) status.append("\n" + activity.getString(R.string.group_trip_pending));
                if (problem != null && result.current() == null) {
                    showExtension(problem, snapshot.visit());
                    boolean pending = snapshot.changed() && (problem.reason() == FlexibleSchedule.Reason.ROAD_PENDING
                            || problem.reason() == FlexibleSchedule.Reason.ZONE);
                    status.append("\n" + (pending ? activity.getString(R.string.preview_pending)
                            : ScheduleDialogs.explain(activity, problem)));
                }
            }
        });
    }

    private AdjacentStops.Focus focus(Draft snapshot, SchedulePlan plan, Instant now) {
        SchedulePlan.Entry interval = snapshot.interval();
        if (interval != null) {
            int end = interval.endMinute() < interval.startMinute() ? interval.endMinute() + 1440 : interval.endMinute();
            return new AdjacentStops.Focus(interval.id(), day, interval.zone(), interval.startMinute(), end, interval.days());
        }
        FlexibleStore.Visit visit = snapshot.visit();
        ZoneId zone = plan.flexible() == null ? null : plan.flexible().visitZone(visit.location());
        if (zone == null) {
            FlexibleSchedule.Configuration configuration = FlexibleSchedule.configuration(activity);
            LocationLibrary.Entry entry = configuration.locations().get(visit.location());
            List<LocationLibrary.Entry> members = entry == null ? List.of() : entry.members(configuration.locations());
            if (!members.isEmpty()) {
                try {
                    String id = TimeZoneLookup.forPlace(activity.getAssets(), members.get(0).target().center());
                    zone = id == null ? null : ZoneId.of(id);
                } catch (IOException ignored) {
                    // The existing schedule still supplies the reference date while the destination is unavailable.
                }
            }
        }
        int latest = visit.latest() < visit.earliest() ? visit.latest() + 1440 : visit.latest();
        return new AdjacentStops.Focus(visit.id(), day, zone == null ? plan.calendarZone(now) : zone,
                visit.earliest(), latest + visit.minimum(), visit.days());
    }

    private void display(AdjacentStops.Neighbors neighbors, Map<String, FlexibleStore.Visit> visits, DayChanges changes) {
        Locale locale = activity.getResources().getConfiguration().getLocales().get(0);
        DateTimeFormatter date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale);
        String dayText = date.format(neighbors.date());
        status.setText(activity.getString(neighbors.current() == null ? R.string.schedule_adjacent_unplanned
                : R.string.schedule_adjacent_date, dayText));
        showNeighbor(previous, R.string.schedule_adjacent_previous, R.string.schedule_adjacent_no_previous, neighbors.previous(), visits, date, changes);
        showNeighbor(next, R.string.schedule_adjacent_next, R.string.schedule_adjacent_no_next, neighbors.next(), visits, date, changes);
        if (!neighbors.trip().isEmpty()) {
            StringBuilder itinerary = new StringBuilder();
            for (var member : neighbors.trip()) {
                if (itinerary.length() > 0) {
                    long duration = member.inboundMillis();
                    int seconds = (int) ((duration + 999) / 1000);
                    String drive = duration < 60_000
                            ? activity.getResources().getQuantityString(R.plurals.group_trip_seconds, seconds, seconds)
                            : activity.getString(R.string.group_trip_drive, (duration + 59_999) / 60_000);
                    itinerary.append('\n').append(drive).append('\n');
                }
                var from = member.from().atZone(member.zone());
                var to = member.to().atZone(member.zone());
                String start = (from.toLocalDate().equals(neighbors.date()) ? "" : date.format(from) + " ") + clock(from, false);
                String end = (to.toLocalDate().equals(from.toLocalDate()) ? "" : date.format(to) + " ") + clock(to, false);
                itinerary.append(activity.getString(R.string.group_trip_member, start, end, member.name()));
            }
            trip.setText(itinerary);
            trip.setVisibility(View.VISIBLE);
        }
        if (neighbors.current() != null) {
            if (neighbors.current().inboundMillis() > 0) {
                previous.append("\n" + activity.getString(R.string.drive_in, (neighbors.current().inboundMillis() + 59_999) / 60_000));
            }
            if (neighbors.next() != null && neighbors.next().inboundMillis() > 0) {
                next.append("\n" + activity.getString(R.string.drive_out, (neighbors.next().inboundMillis() + 59_999) / 60_000));
            }
        }
    }

    private void showNeighbor(TextView label, int direction, int absent, AdjacentStops.Stop stop,
                              Map<String, FlexibleStore.Visit> visits, DateTimeFormatter date, DayChanges changes) {
        label.setVisibility(View.VISIBLE);
        if (stop == null) {
            label.setText(absent);
            return;
        }
        ZonedDateTime first = stop.from().atZone(stop.zone());
        ZonedDateTime last = stop.to().atZone(stop.zone());
        String lastDay = first.toLocalDate().equals(last.toLocalDate()) ? "" : date.format(last) + " ";
        boolean seconds = stop.from().getEpochSecond() / 60 == stop.to().getEpochSecond() / 60;
        String planned = activity.getString(R.string.schedule_adjacent_time,
                date.format(first), clock(first, seconds), lastDay + clock(last, seconds), stop.zone().getId());
        String name = stop.name().isEmpty() ? activity.getString(R.string.schedule_location_missing) : stop.name();
        String text = activity.getString(direction, name) + '\n' + planned;
        var change = changes.get(stop.day(), stop.rule());
        FlexibleStore.Visit visit = change == null ? visits.get(stop.rule()) : change.visit();
        String number = FlexibleSchedule.stopNumber(stop.occurrence());
        if (visit != null && (number == null || number.startsWith("1/"))) {
            String arrival = ScheduleDialogs.formatTime(activity, visit.earliest());
            if (visit.latest() != visit.earliest()) {
                String latest = ScheduleDialogs.formatTime(activity, visit.latest());
                arrival = activity.getString(visit.latest() < visit.earliest() ? R.string.schedule_adjacent_overnight
                        : R.string.flex_preview_time, arrival, latest);
            }
            text += '\n' + activity.getString(R.string.schedule_adjacent_configured, arrival, FlexibleVisitDialogs.stay(activity, visit));
        }
        label.setText(text);
    }

    private String clock(ZonedDateTime local, boolean seconds) {
        if (seconds) {
            return DateTimeFormatter.ofPattern(DateFormat.is24HourFormat(activity) ? "HH:mm:ss" : "h:mm:ss a",
                    activity.getResources().getConfiguration().getLocales().get(0)).format(local);
        }
        return ScheduleDialogs.formatTime(activity, local.getHour() * 60 + local.getMinute());
    }

    private int dp(int size) {
        return Math.round(size * activity.getResources().getDisplayMetrics().density);
    }
}
