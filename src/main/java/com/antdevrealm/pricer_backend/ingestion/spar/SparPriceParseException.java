package com.antdevrealm.pricer_backend.ingestion.spar;

public class SparPriceParseException extends RuntimeException {

    private final String articleId;
    private Integer remainingRequests;

    SparPriceParseException(String articleId, String message, Throwable cause) {
        super("Spar price for article " + articleId + ": " + message, cause);
        this.articleId = articleId;
    }

    public String articleId() {
        return articleId;
    }

    public Integer remainingRequests() {
        return remainingRequests;
    }

    // The parser can't see the response headers; the source attaches the budget to the same instance.
    void attachRemainingRequests(Integer remainingRequests) {
        this.remainingRequests = remainingRequests;
    }
}
