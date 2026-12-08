package com.example.photoviewer;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FocusTimerTest {
    @Test public void staleSnapshotFallsBackToLastConfirmedDuration() {
        assertFalse(FocusTimer.isStale(6_999));
        assertTrue(FocusTimer.isStale(7_000));
        assertEquals(21, FocusTimer.displaySeconds(21, "running", "focused", 9_000), 0);
    }

    @Test public void freshSnapshotResumesFromNewConfirmedDuration() {
        assertEquals(29.25, FocusTimer.displaySeconds(28, "running", "focused", 1_250), 0);
    }

    @Test public void excludedTimeDoesNotAdvanceTheTimer() {
        assertEquals(21, FocusTimer.displaySeconds(21, "running", "absence", 2_000), 0);
        assertEquals(21, FocusTimer.displaySeconds(21, "running", "application", 2_000), 0);
        assertEquals(21, FocusTimer.displaySeconds(21, "paused", "paused", 2_000), 0);
        assertEquals(21, FocusTimer.displaySeconds(21, "ended", "ended", 2_000), 0);
    }
}
