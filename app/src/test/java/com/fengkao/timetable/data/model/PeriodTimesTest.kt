package com.fengkao.timetable.data.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PeriodTimesTest {

    @Test
    fun `defaultPeriodTimes aligns with HMU LearningPass 12-period schedule`() {
        val defaults = defaultPeriodTimes()
        assertEquals(12, defaults.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), defaults.map { it.period })
        assertEquals("08:00", defaults[0].startText())
        assertEquals("08:45", defaults[0].endText())
        assertEquals("11:50", defaults[4].startText())
        assertEquals("12:35", defaults[4].endText())
        assertEquals("14:30", defaults[5].startText())
        assertEquals("15:15", defaults[5].endText())
        assertEquals("19:00", defaults[9].startText())
        assertEquals("19:45", defaults[9].endText())
        assertEquals("19:55", defaults[10].startText())
        assertEquals("20:40", defaults[10].endText())
        assertEquals("20:50", defaults[11].startText())
        assertEquals("21:35", defaults[11].endText())
    }

    @Test
    fun `normalizePeriodTimes pads 10-period LearningPass response to 12 periods`() {
        val tenPeriods = defaultPeriodTimes().take(10).map {
            if (it.period == 1) it.copy(startHour = 8, startMinute = 5, endHour = 8, endMinute = 50) else it
        }
        val normalized = normalizePeriodTimes(tenPeriods)
        assertEquals(12, normalized.size)
        assertEquals("08:05", normalized[0].startText())
        assertEquals("08:50", normalized[0].endText())
        assertEquals("19:00", normalized[9].startText())
        assertEquals("19:55", normalized[10].startText())
        assertEquals("20:40", normalized[10].endText())
        assertEquals("20:50", normalized[11].startText())
        assertEquals("21:35", normalized[11].endText())
    }

    @Test
    fun `normalizePeriodTimes fills missing middle gaps and sorts`() {
        val gapped = listOf(
            PeriodTime(5, 11, 50, 12, 35),
            PeriodTime(1, 8, 0, 8, 45),
            PeriodTime(2, 8, 55, 9, 40),
        )
        val normalized = normalizePeriodTimes(gapped)
        assertEquals(12, normalized.size)
        assertEquals((1..12).toList(), normalized.map { it.period })
        assertEquals("10:00", normalized[2].startText())
        assertEquals("10:45", normalized[2].endText())
        assertEquals("10:55", normalized[3].startText())
        assertEquals("11:40", normalized[3].endText())
    }

    @Test
    fun `normalizePeriodTimes extrapolates period 13 cleanly`() {
        val normalized = normalizePeriodTimes(defaultPeriodTimes(), minCount = 13)
        assertEquals(13, normalized.size)
        assertEquals(13, normalized[12].period)
        assertEquals("21:45", normalized[12].startText())
        assertEquals("22:30", normalized[12].endText())
    }
}
