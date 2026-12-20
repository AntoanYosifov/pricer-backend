package com.antdevrealm.pricer_backend.ingestion.value;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

public record FailureReason(String text) {

    public FailureReason {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("failure reason must not be blank");
        }
    }

    public static FailureReason of(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        Throwable root = rootCause(cause);
        String text = describe(cause);
        if (root != cause) {
            text += "; caused by " + describe(root);
        }
        return new FailureReason(text);
    }

    /** Like {@link #of}, without the messages: safe to send outside, where an exception's text may not go. */
    public static FailureReason typesOf(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        Throwable root = rootCause(cause);
        String text = cause.getClass().getName();
        if (root != cause) {
            text += "; caused by " + root.getClass().getName();
        }
        return new FailureReason(text);
    }

    private static Throwable rootCause(Throwable t) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = t;
        while (current.getCause() != null && seen.add(current)) {
            current = current.getCause();
        }
        return current;
    }

    private static String describe(Throwable t) {
        String type = t.getClass().getName();
        String message = t.getMessage();
        return message == null || message.isBlank() ? type : type + ": " + message;
    }
}
