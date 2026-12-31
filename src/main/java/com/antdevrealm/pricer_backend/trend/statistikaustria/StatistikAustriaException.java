package com.antdevrealm.pricer_backend.trend.statistikaustria;

/** A file could not be downloaded or read. Nothing of it may be stored. */
public class StatistikAustriaException extends RuntimeException {

    StatistikAustriaException(String message, Throwable cause) {
        super("Statistik Austria: " + message, cause);
    }

    StatistikAustriaException(String message) {
        this(message, null);
    }
}
