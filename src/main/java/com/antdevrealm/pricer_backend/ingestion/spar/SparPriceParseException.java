package com.antdevrealm.pricer_backend.ingestion.spar;

public class SparPriceParseException extends RuntimeException {

    private final String articleId;

    SparPriceParseException(String articleId, String message, Throwable cause) {
        super("Spar price for article " + articleId + ": " + message, cause);
        this.articleId = articleId;
    }

    public String articleId() {
        return articleId;
    }
}
