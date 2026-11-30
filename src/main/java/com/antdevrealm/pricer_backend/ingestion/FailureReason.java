package com.antdevrealm.pricer_backend.ingestion;

import java.util.Objects;

public record FailureReason(String text) {

    public FailureReason {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("failure reason must not be blank");
        }
    }

    public static FailureReason of(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        String type = cause.getClass().getName();
        String message = cause.getMessage();
        return new FailureReason(message == null || message.isBlank() ? type : type + ": " + message);
    }
}
