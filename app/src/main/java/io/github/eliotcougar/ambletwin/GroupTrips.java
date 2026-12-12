package io.github.eliotcougar.ambletwin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.Function;

import static io.github.eliotcougar.ambletwin.VisitPlanner.*;

/** Extend a feasible itinerary one leg at a time. Failed trials never replace the last complete plan. */
final class GroupTrips {
    private GroupTrips() {}

    record Result(List<Stop> stops, boolean missingRoad) {}

    static Result extend(List<Stop> initial, int index, List<Option> members, int count,
                         LocationLibrary.Group group, List<String> history, FlexibleRoads roads, long seed,
                         Function<List<Stage>, List<Stop>> solve) {
        if (members.size() < 2) return new Result(initial, false);
        List<Stop> best = initial;
        List<Stage> stages = new ArrayList<>();
        for (Stop stop : initial) stages.add(stop.stage());
        Stage first = stages.get(index);
        Venue finalPlace = null;
        if (index + 1 < stages.size()) {
            Stage next = stages.get(index + 1);
            if (next.kind() == Kind.HOME || next.kind() == Kind.AFTER) finalPlace = next.options().get(0).venue();
        }
        long deadline = members.get(0).arrival().last();
        for (int i = index + 1; i < stages.size(); i++) {
            Stage stage = stages.get(i);
            if (stage.kind() != Kind.VISIT && stage.kind() != Kind.FIXED) continue;
            long latest = stage.options().stream().mapToLong(option -> option.arrival().last()).max().orElse(deadline);
            deadline = Math.min(deadline, latest);
            break;
        }
        SplittableRandom random = new SplittableRandom(seed);
        boolean missing = false;
        for (int step = 1; step < count; step++) {
            if (Thread.currentThread().isInterrupted()) break;
            int tail = index + step - 1;
            Venue current = best.get(tail).venue();
            List<Option> remaining = new ArrayList<>();
            long elapsed = 0;
            for (int i = index; i < tail; i++) {
                elapsed += stages.get(i).options().get(0).minimumStay() + best.get(i + 1).incoming().duration();
            }
            Option chosen = option(stages.get(tail).options(), current);
            Option reverseEnd = option(members, current);
            for (Option option : members) {
                Venue candidate = option.venue();
                if (finalPlace != null && same(candidate, finalPlace)) continue;
                if (visited(best, index, tail, candidate)) continue;
                remaining.add(option);
            }
            rank(remaining, group, history, random);
            // Keep the drawn first member when possible. A one-way road may require the reverse order.
            boolean added = false;
            boolean requested = false;
            for (int pass = 0; pass < (step == 1 ? 2 : 1) && !added; pass++) {
                if (pass == 1 && (reverseEnd == null || (finalPlace != null && same(current, finalPlace)))) break;
                for (Option candidate : remaining) {
                    if (Thread.currentThread().isInterrupted()) return new Result(best, missing);
                    Option start = pass == 0 ? chosen : option(first.options(), candidate.venue());
                    Option extra = pass == 0 ? candidate : reverseEnd;
                    if (start == null || start.venue().departure().sameCoordinates(extra.venue().arrival())) continue;
                    // Reject even a zero-drive-time impossibility without fetching any roads.
                    long earliest = step == 1 ? start.arrival().first() : stages.get(index).options().get(0).arrival().first();
                    if (earliest + elapsed + start.minimumStay() + extra.minimumStay() > deadline) continue;
                    // Only discover one unknown inter-member edge per step and preparation pass.
                    // Already cached alternatives are still usable offline, even with a failed download.
                    if (roads.pending(start.venue(), extra.venue())) {
                        missing = true;
                        if (!requested) {
                            roads.between(start.venue(), extra.venue());
                            requested = true;
                        }
                        continue;
                    }
                    if (roads.between(start.venue(), extra.venue()) == null) {
                        missing = true;
                        continue;
                    }
                    List<Stage> trial = new ArrayList<>(stages);
                    Option depart = new Option(start.venue(), start.arrival(), start.minimumStay(), start.maximumStay(), false);
                    trial.set(tail, new Stage(first.id(), Kind.VISIT, List.of(depart)));
                    trial.add(tail + 1, new Stage(first.id(), Kind.VISIT, List.of(extra)));
                    List<Stop> resolved = solve.apply(trial);
                    if (resolved.isEmpty()) {
                        if (finalPlace != null && roads.pending(extra.venue(), finalPlace)) missing = true;
                        continue;
                    }
                    stages = trial;
                    best = resolved;
                    added = true;
                    break;
                }
            }
            if (!added) break;
        }
        return new Result(best, missing && best.size() < initial.size() + count - 1);
    }

    // A weighted random permutation gives every alternative a stable place in the fallback order.
    private static void rank(List<Option> candidates, LocationLibrary.Group group, List<String> history,
                             SplittableRandom random) {
        var rank = new HashMap<String, Double>();
        for (Option option : candidates) {
            String id = option.venue().id();
            rank.put(id, -Math.log1p(-random.nextDouble()) / group.weight(id));
        }
        var deferred = new HashMap<String, Integer>();
        for (int i = history.size() - 1; i >= 0 && deferred.size() < group.avoid(); i--) {
            String id = history.get(i);
            if (rank.containsKey(id)) deferred.putIfAbsent(id, i + 1);
        }
        candidates.sort(Comparator.<Option>comparingInt(item -> deferred.getOrDefault(item.venue().id(), 0))
                .thenComparingDouble(item -> rank.get(item.venue().id())));
    }

    private static boolean same(Venue a, Venue b) {
        return a.id().equals(b.id()) || a.arrival().sameCoordinates(b.arrival());
    }

    private static boolean visited(List<Stop> stops, int first, int last, Venue venue) {
        for (int i = first; i <= last; i++) {
            if (same(venue, stops.get(i).venue())) return true;
        }
        return false;
    }

    private static Option option(List<Option> options, Venue venue) {
        for (Option option : options) if (option.venue().id().equals(venue.id())) return option;
        return null;
    }
}
