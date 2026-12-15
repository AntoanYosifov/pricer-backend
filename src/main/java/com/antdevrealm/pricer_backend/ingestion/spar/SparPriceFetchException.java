package com.antdevrealm.pricer_backend.ingestion.spar;

public class SparPriceFetchException extends RuntimeException {

    private final String articleId;
    private final Integer httpStatus;
    private final Integer remainingRequests;

    SparPriceFetchException(String articleId, Integer httpStatus, Integer remainingRequests, String message,
                            Throwable cause) {
        super("Spar price fetch for article " + articleId
                + (httpStatus == null ? "" : " (HTTP " + httpStatus + ")") + ": " + message, cause);
        this.articleId = articleId;
        this.httpStatus = httpStatus;
        this.remainingRequests = remainingRequests;
    }

    public String articleId() {
        return articleId;
    }

    public Integer httpStatus() {
        return httpStatus;
    }

    public Integer remainingRequests() {
        return remainingRequests;
    }
}
