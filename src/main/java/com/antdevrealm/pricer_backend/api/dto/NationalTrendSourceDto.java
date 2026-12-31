package com.antdevrealm.pricer_backend.api.dto;

/** The attribution that the licence of the data asks for; the note says what we changed. */
public record NationalTrendSourceDto(String text, String url, String license, String licenseUrl, String note) {
}
