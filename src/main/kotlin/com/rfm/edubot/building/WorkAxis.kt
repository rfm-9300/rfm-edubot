package com.rfm.edubot.building

import com.rfm.edubot.building.model.WorkCalendar
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * The company's working days as a number line, so the schedule can add and subtract days instead of walking the
 * calendar: working day 0 is the first one on or after the anchor, 1 the next, -1 the one before the anchor.
 * Weekends and holidays have no number; a date that isn't a working day is read as the next ([onOrAfter]) or the
 * previous ([onOrBefore]) one. The line grows as far as a date asks for, so a long plan or a far baseline costs
 * what it spans.
 */
class WorkAxis(private val calendar: WorkCalendar, private val anchor: LocalDate) {
    private val ahead = ArrayList<LocalDate>()
    private val behind = ArrayList<LocalDate>()
    private var scanAhead: LocalDate = anchor
    private var scanBehind: LocalDate = anchor.plus(-1, DateTimeUnit.DAY)

    init {
        require(calendar.workDays.isNotEmpty()) { "a calendar needs a working day" }
        extendAhead()
    }

    fun isWorkingDay(day: LocalDate): Boolean = day.dayOfWeek in calendar.workDays && day !in calendar.holidays

    /** The date of working day [index]. */
    fun date(index: Int): LocalDate {
        if (index >= 0) {
            while (ahead.size <= index) extendAhead()
            return ahead[index]
        }
        val k = -index - 1
        while (behind.size <= k) extendBehind()
        return behind[k]
    }

    /** The number of [day] if it is a working day, else of the first working day after it. */
    fun onOrAfter(day: LocalDate): Int {
        if (day > ahead[0]) {
            while (ahead.last() < day) extendAhead()
            return firstAtOrAfter(day)
        }
        // At or before working day 0: the working days before the anchor that are not before [day] come first.
        while (scanBehind >= day) extendBehind()
        var low = 0
        var high = behind.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (behind[mid] >= day) low = mid + 1 else high = mid
        }
        return -low
    }

    /** The number of [day] if it is a working day, else of the last working day before it. */
    fun onOrBefore(day: LocalDate): Int {
        val after = onOrAfter(day)
        return if (date(after) == day) after else after - 1
    }

    /** Working days from [from] to [to] (negative when [to] is earlier), each read as a working day on or after it. */
    fun between(from: LocalDate, to: LocalDate): Int = onOrAfter(to) - onOrAfter(from)

    private fun firstAtOrAfter(day: LocalDate): Int {
        var low = 0
        var high = ahead.size - 1
        while (low < high) {
            val mid = (low + high) ushr 1
            if (ahead[mid] >= day) high = mid else low = mid + 1
        }
        return low
    }

    private fun extendAhead() {
        repeat(MAX_SCAN) {
            val day = scanAhead
            scanAhead = day.plus(1, DateTimeUnit.DAY)
            if (isWorkingDay(day)) {
                ahead.add(day)
                return
            }
        }
        error("no working day within $MAX_SCAN days")
    }

    private fun extendBehind() {
        repeat(MAX_SCAN) {
            val day = scanBehind
            scanBehind = day.plus(-1, DateTimeUnit.DAY)
            if (isWorkingDay(day)) {
                behind.add(day)
                return
            }
        }
        error("no working day within $MAX_SCAN days")
    }

    private companion object {
        /** Holidays are capped at a thousand and the week has a working day, so a gap is never this long. */
        const val MAX_SCAN = 8_000
    }
}
