package io.github.eliotcougar.ambletwin;

import java.time.DayOfWeek;

record ScheduleDays(Kind kind, int mask) {
    enum Kind { SPECIFIC, WORKDAYS, WEEKENDS }

    static final int ALL = (1 << 7) - 1;
    static final int DEFAULT_WORKDAYS = (1 << 5) - 1; // Monday through Friday.
    static final ScheduleDays DAILY = specific(ALL);
    static final ScheduleDays WORKDAYS = new ScheduleDays(Kind.WORKDAYS, 0);
    static final ScheduleDays WEEKENDS = new ScheduleDays(Kind.WEEKENDS, 0);

    ScheduleDays {
        if (kind == Kind.SPECIFIC && (mask == 0 || (mask & ~ALL) != 0)) {
            throw new IllegalArgumentException("Invalid schedule days");
        }
    }

    static ScheduleDays specific(int mask) {
        return new ScheduleDays(Kind.SPECIFIC, mask);
    }

    static int bit(DayOfWeek day) {
        return 1 << (day.getValue() - 1);
    }

    int effectiveMask(int workdays) {
        return switch (kind) {
            case SPECIFIC -> mask;
            case WORKDAYS -> workdays;
            case WEEKENDS -> ALL & ~workdays;
        };
    }
}
