package com.example.photoviewer;

final class FocusTimer {
    // Allow two regular polls before the display falls back to the last confirmed total.
    private static final long SNAPSHOT_MAX_AGE_MS = 7_000;

    private FocusTimer() {}

    static boolean isStale(long elapsedSinceSync) {
        return elapsedSinceSync >= SNAPSHOT_MAX_AGE_MS;
    }

    static double displaySeconds(double confirmed, String state, String focus, long elapsedSinceSync) {
        if (!"running".equals(state) || "absence".equals(focus) || "application".equals(focus)
                || isStale(elapsedSinceSync)) {
            return confirmed;
        }
        return confirmed + Math.max(0, elapsedSinceSync) / 1000.0;
    }
}
