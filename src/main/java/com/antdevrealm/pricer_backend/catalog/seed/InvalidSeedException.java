package com.antdevrealm.pricer_backend.catalog.seed;

class InvalidSeedException extends RuntimeException {

    InvalidSeedException(String message, Throwable cause) {
        super(message, cause);
    }
}
