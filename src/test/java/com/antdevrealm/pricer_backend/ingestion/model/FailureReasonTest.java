package com.antdevrealm.pricer_backend.ingestion.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FailureReasonTest {

    @Test
    void constructorRejectsNullTextBecauseAFailedRunMustSayWhy() {
        assertThatThrownBy(() -> new FailureReason(null)).isInstanceOf(RuntimeException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t", "\n", " \r\n\t "})
    void constructorRejectsBlankTextBecauseAnEmptyErrorIsASilentFailure(String blank) {
        assertThatThrownBy(() -> new FailureReason(blank)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void constructorKeepsTheGivenTextVerbatim() {
        String text = "HTTP 503 from price route\n\tretry-after: 30";

        assertThat(new FailureReason(text).text()).isEqualTo(text);
    }

    @Test
    void constructorKeepsAVeryLongTextUntruncated() {
        String text = "x".repeat(100_000);

        assertThat(new FailureReason(text).text()).isEqualTo(text);
    }

    @Test
    void constructorKeepsUnicodeAndGermanTextUnchanged() {
        String text = "Preis ≠ Grundpreis für Österreichische Teebutter €";

        assertThat(new FailureReason(text).text()).isEqualTo(text);
    }

    @Test
    void reasonsWithTheSameTextAreEqual() {
        assertThat(new FailureReason("boom")).isEqualTo(new FailureReason("boom"));
        assertThat(new FailureReason("boom")).hasSameHashCodeAs(new FailureReason("boom"));
        assertThat(new FailureReason("boom")).isNotEqualTo(new FailureReason("bang"));
    }

    @Test
    void typesOfNamesTheTypesAndLeavesOutTheMessages() {
        Throwable cause = new UncheckedIOException("outer 1.59", new IOException("inner 1.59"));

        assertThat(FailureReason.typesOf(cause).text())
                .isEqualTo("java.io.UncheckedIOException; caused by java.io.IOException");
    }

    @Test
    void typesOfASingleExceptionNamesItOnce() {
        assertThat(FailureReason.typesOf(new IOException("1.59")).text()).isEqualTo("java.io.IOException");
    }

    @Test
    void ofRejectsNullThrowable() {
        assertThatThrownBy(() -> FailureReason.of(null)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void ofNamesTheExceptionTypeAndItsMessage() {
        FailureReason reason = FailureReason.of(new IllegalStateException("price route returned 503"));

        assertThat(reason.text()).contains("IllegalStateException").contains("price route returned 503");
    }

    @Test
    void ofWithoutMessageStillProducesNonBlankTextNamingTheType() {
        FailureReason reason = FailureReason.of(new NullPointerException());

        assertThat(reason.text()).isNotBlank().contains("NullPointerException");
    }

    @Test
    void ofWithBlankMessageStillProducesNonBlankTextNamingTheType() {
        FailureReason reason = FailureReason.of(new IllegalArgumentException("   "));

        assertThat(reason.text()).isNotBlank().contains("IllegalArgumentException");
    }

    @Test
    void ofDoesNotRenderTheLiteralWordNullForAMissingMessage() {
        FailureReason reason = FailureReason.of(new IllegalStateException());

        assertThat(reason.text()).doesNotContain("null");
    }

    @Test
    void ofSurfacesTheRootCauseBecauseTheWrapperAloneHidesWhatActuallyBroke() {
        Throwable wrapped = new RuntimeException("ingestion failed",
                new UncheckedIOException(new IOException("connection reset by peer")));

        assertThat(FailureReason.of(wrapped).text()).contains("connection reset by peer");
    }

    @Test
    void ofNamesTheTopLevelExceptionAndTheRootCauseTypeWhenTheyDiffer() {
        Throwable wrapped = new RuntimeException("ingestion failed",
                new UncheckedIOException(new IOException("connection reset by peer")));

        String text = FailureReason.of(wrapped).text();

        assertThat(text).contains("RuntimeException").contains("ingestion failed");
        assertThat(text).contains("caused by").contains("IOException").contains("connection reset by peer");
    }

    @Test
    void ofOmitsTheCausedByPartForANonWrappedException() {
        assertThat(FailureReason.of(new IllegalStateException("plain")).text()).doesNotContain("caused by");
    }

    @Test
    void ofOmitsTheCausedByPartWhenTheRootCauseIsTheExceptionItself() {
        Exception e = new Exception("solo");
        e.initCause(null);

        assertThat(FailureReason.of(e).text()).doesNotContain("caused by");
    }

    @Test
    void ofSurvivesASelfReferencingCauseChain() {
        Exception a = new Exception("a");
        Exception b = new Exception("b", a);
        a.initCause(b);

        assertThat(FailureReason.of(a).text()).isNotBlank();
    }

    @Test
    void ofAcceptsErrorsNotJustExceptions() {
        FailureReason reason = FailureReason.of(new OutOfMemoryError("Java heap space"));

        assertThat(reason.text()).contains("OutOfMemoryError").contains("Java heap space");
    }

    @Test
    void ofKeepsAMessageWithMultipleLinesIntact() {
        FailureReason reason = FailureReason.of(new RuntimeException("line one\nline two"));

        assertThat(reason.text()).contains("line one\nline two");
    }
}
