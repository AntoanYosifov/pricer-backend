package com.antdevrealm.pricer_backend.ingestion.spar;

public class SparPriceFetchException extends RuntimeException {

    private final String articleId;
    private final Integer httpStatus;

    SparPriceFetchException(String articleId, Integer httpStatus, String message, Throwable cause) {
        super("Spar price fetch for article " + articleId
                + (httpStatus == null ? "" : " (HTTP " + httpStatus + ")") + ": " + message, cause);
        this.articleId = articleId;
        this.httpStatus = httpStatus;
    }

    public String articleId() {
        return articleId;
    }

    public Integer httpStatus() {
        return httpStatus;
    }
}
