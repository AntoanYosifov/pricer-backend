package com.antdevrealm.pricer_backend.ingestion.value;

public record RunCounts(Integer seen, Integer written, Integer failed, Integer warnings) {

    public static final RunCounts UNKNOWN = new RunCounts(null, null, null, null);

    public RunCounts {
        requireNonNegativeOrNull(seen, "seen");
        requireNonNegativeOrNull(written, "written");
        requireNonNegativeOrNull(failed, "failed");
        requireNonNegativeOrNull(warnings, "warnings");
    }

    public boolean isComplete() {
        return seen != null && written != null && failed != null && warnings != null;
    }

    private static void requireNonNegativeOrNull(Integer value, String field) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(field + " must be >= 0, was " + value);
        }
    }
}
