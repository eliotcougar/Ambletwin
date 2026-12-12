package io.github.eliotcougar.ambletwin;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

final class VisitPlanner {
    record Window(long first, long last) {
        Window intersect(Window other) {
            return new Window(Math.max(first, other.first), Math.min(last, other.last));
        }

        Window shift(long millis) { return new Window(first + millis, last + millis); }

        boolean exists() { return first <= last; }
    }

    record Venue(String id, MockTarget target, ZoneId zone) {
        String name() { return target.center().label(); }
        Place arrival() { return target.center(); }
        Place departure() { return SchedulePlan.departurePoint(target); }
    }

    record Option(Venue venue, Window arrival, long minimumStay, long maximumStay, boolean canWait) {
        Option(Venue venue, Window arrival, long minimumStay, long maximumStay) {
            this(venue, arrival, minimumStay, maximumStay, false);
        }

        long maximumBeforeDeparture(long horizon) { return canWait ? horizon - arrival.first() : maximumStay; }
    }
    enum Kind { ORIGIN, VISIT, HOME, AFTER, FIXED }
    record Stage(String id, Kind kind, List<Option> options) {}
    record Transit(RoadRoute route) {
        long duration() { return route == null ? 0 : route.durationMillis(); }
    }
    interface Roads { Transit between(Venue from, Venue to); }
    record Stop(Stage stage, Venue venue, long arrival, long stayEnd, long departure, Transit incoming) {}

    interface Selector {
        int choose(Stage stage, List<Integer> eligible, SplittableRandom random);
    }

    private VisitPlanner() {}

    static List<Stop> solve(List<Stage> stages, Roads roads, long seed, long horizon) {
        return solve(stages, roads, seed, horizon, (stage, choices, random) -> choices.get(random.nextInt(choices.size())));
    }

    static List<Stop> solve(List<Stage> stages, Roads roads, long seed, long horizon, Selector selector) {
        List<List<List<Window>>> feasible = new ArrayList<>();
        List<List<List<Transit>>> legs = new ArrayList<>();
        for (int i = 0; i < stages.size(); i++) {
            feasible.add(new ArrayList<>());
            legs.add(new ArrayList<>());
        }
        for (int i = stages.size() - 1; i >= 0; i--) {
            for (Option option : stages.get(i).options()) {
                List<Window> windows = new ArrayList<>();
                List<Transit> outgoing = new ArrayList<>();
                if (i == stages.size() - 1) {
                    windows.add(option.arrival().intersect(new Window(Long.MIN_VALUE, horizon - option.minimumStay())));
                } else {
                    Stage following = stages.get(i + 1);
                    for (int j = 0; j < following.options().size(); j++) {
                        Transit leg = roads.between(option.venue(), following.options().get(j).venue());
                        outgoing.add(leg);
                        if (leg != null) {
                            for (Window next : feasible.get(i + 1).get(j)) {
                                windows.add(option.arrival().intersect(new Window(
                                        next.first() - leg.duration() - option.maximumBeforeDeparture(horizon),
                                        next.last() - leg.duration() - option.minimumStay())));
                            }
                        }
                    }
                }
                feasible.get(i).add(merge(windows));
                legs.get(i).add(outgoing);
            }
        }

        SplittableRandom random = new SplittableRandom(seed);
        List<Stop> result = new ArrayList<>();
        Choice choice = choose(random, feasible.get(0), stages.get(0), selector);
        if (choice == null) {
            return result;
        }
        long arrival = choice.time();
        int index = choice.index();
        Transit incoming = null;
        for (int i = 0; i < stages.size(); i++) {
            Stage stage = stages.get(i);
            Option option = stage.options().get(index);
            Window dwell = new Window(arrival + option.minimumStay(), arrival + option.maximumStay());
            if (i == stages.size() - 1) {
                long departure = draw(random, List.of(dwell.intersect(new Window(arrival, horizon))));
                result.add(new Stop(stage, option.venue(), arrival, departure, departure, incoming));
            } else {
                List<List<Window>> departures = new ArrayList<>();
                List<Transit> outgoing = legs.get(i).get(index);
                for (int j = 0; j < outgoing.size(); j++) {
                    Transit leg = outgoing.get(j);
                    List<Window> times = new ArrayList<>();
                    if (leg != null) {
                        for (Window next : feasible.get(i + 1).get(j)) {
                            Window allowed = next.shift(-leg.duration()).intersect(option.canWait()
                                    ? new Window(dwell.first(), horizon) : dwell);
                            if (allowed.exists()) {
                                times.add(allowed);
                            }
                        }
                    }
                    departures.add(times);
                }
                choice = choose(random, departures, stages.get(i + 1), selector);
                if (choice == null) {
                    throw new IllegalStateException("A feasible visit has no outgoing option");
                }
                long stayEnd = option.canWait() ? draw(random, List.of(dwell.intersect(new Window(arrival, choice.time())))) : choice.time();
                result.add(new Stop(stage, option.venue(), arrival, stayEnd, choice.time(), incoming));
                index = choice.index();
                incoming = outgoing.get(index);
                arrival = choice.time() + incoming.duration();
            }
        }
        return result;
    }

    private record Choice(int index, long time) {}

    private static Choice choose(SplittableRandom random, List<List<Window>> options, Stage stage, Selector selector) {
        List<Integer> available = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            if (!options.get(i).isEmpty()) {
                available.add(i);
            }
        }
        if (available.isEmpty()) {
            return null;
        }
        int index = selector.choose(stage, available, random);
        return new Choice(index, draw(random, options.get(index)));
    }

    private static long draw(SplittableRandom random, List<Window> windows) {
        long total = 0;
        for (Window window : windows) {
            total += window.last() - window.first() + 1;
        }
        long offset = random.nextLong(total);
        for (Window window : windows) {
            long size = window.last() - window.first() + 1;
            if (offset < size) {
                return window.first() + offset;
            }
            offset -= size;
        }
        throw new IllegalStateException("No time in the feasible windows");
    }

    private static List<Window> merge(List<Window> windows) {
        windows.sort(Comparator.comparingLong(Window::first));
        List<Window> merged = new ArrayList<>();
        for (Window window : windows) {
            if (window.exists()) {
                int last = merged.size() - 1;
                if (last >= 0 && window.first() <= merged.get(last).last() + 1) {
                    Window previous = merged.get(last);
                    merged.set(last, new Window(previous.first(), Math.max(previous.last(), window.last())));
                } else {
                    merged.add(window);
                }
            }
        }
        return merged;
    }
}
