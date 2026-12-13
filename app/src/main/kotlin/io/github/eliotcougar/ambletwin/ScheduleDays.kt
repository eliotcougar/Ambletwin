package io.github.eliotcougar.ambletwin

import java.time.DayOfWeek

data class ScheduleDays(val kind: Kind, val mask: Int) {
    enum class Kind {
        SPECIFIC,
        WORKDAYS,
        WEEKENDS,
    }

    init {
        if (kind == Kind.SPECIFIC && (mask == 0 || ((mask and ALL.inv())) != 0)) {
            throw IllegalArgumentException("Invalid schedule days")
        }
    }

    fun effectiveMask(workdays: Int): Int {
        return when (kind) {
            Kind.SPECIFIC -> mask
            Kind.WORKDAYS -> workdays
            Kind.WEEKENDS -> (ALL and workdays.inv())
        }
    }

    companion object {
        const val ALL: Int = (1 shl 7) - 1
        const val DEFAULT_WORKDAYS: Int = (1 shl 5) - 1
        // Monday through Friday.
        val DAILY: ScheduleDays = specific(ALL)
        val WORKDAYS: ScheduleDays = ScheduleDays(Kind.WORKDAYS, 0)
        val WEEKENDS: ScheduleDays = ScheduleDays(Kind.WEEKENDS, 0)

        fun specific(mask: Int): ScheduleDays = ScheduleDays(Kind.SPECIFIC, mask)

        fun bit(day: DayOfWeek): Int = 1 shl (day.value - 1)
    }
}
