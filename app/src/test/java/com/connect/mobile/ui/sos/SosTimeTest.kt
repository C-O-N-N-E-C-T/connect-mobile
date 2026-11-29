package com.connect.mobile.ui.sos

import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-92 (#7): geri sayım ve geçen süre hesapları (saf fonksiyonlar). */
class SosTimeTest {

    @Test fun remainingCountsDownToZeroAndClampsAtZero() {
        assertEquals(45_000L, countdownRemainingMs(deadlineElapsedMs = 45_000L, nowElapsedMs = 0L))
        assertEquals(1_000L, countdownRemainingMs(deadlineElapsedMs = 45_000L, nowElapsedMs = 44_000L))
        assertEquals(0L, countdownRemainingMs(deadlineElapsedMs = 45_000L, nowElapsedMs = 45_000L))
        assertEquals(0L, countdownRemainingMs(deadlineElapsedMs = 45_000L, nowElapsedMs = 90_000L))
    }

    @Test fun elapsedIsNeverNegativeEvenIfWallClockMovedBack() {
        assertEquals(5_000L, elapsedSinceMs(startedAtEpochMs = 1_000L, nowEpochMs = 6_000L))
        assertEquals(0L, elapsedSinceMs(startedAtEpochMs = 6_000L, nowEpochMs = 1_000L))
    }

    @Test fun formatsMinutesAndSeconds() {
        assertEquals("00:00", formatDuration(0L))
        assertEquals("00:00", formatDuration(-5_000L))
        assertEquals("00:09", formatDuration(9_999L))
        assertEquals("00:45", formatDuration(45_000L))
        assertEquals("01:05", formatDuration(65_000L))
    }

    @Test fun formatsHoursWhenOverAnHour() {
        assertEquals("1:00:00", formatDuration(3_600_000L))
        assertEquals("2:01:01", formatDuration(7_261_000L))
    }
}
