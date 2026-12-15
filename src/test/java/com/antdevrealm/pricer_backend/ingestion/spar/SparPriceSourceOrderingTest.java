package com.antdevrealm.pricer_backend.ingestion.spar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SparPriceSourceOrderingTest {

    private static final String ID = "2020001016297";
    private static final String OUTLET = "8999";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path root;

    private final SparPriceHttpClient http = mock(SparPriceHttpClient.class);
    private final SparPriceParser parser = mock(SparPriceParser.class);

    private SparPriceSource source(Path archiveRoot) {
        return new SparPriceSource(http, new RawPayloadArchive(archiveRoot), parser, CLOCK);
    }

    @Test
    void theBodyIsOnDiskAtTheMomentTheParserIsCalledAndTheParserSeesTheSameText() {
        Path file = root.resolve("spar/price/2026-12-13/" + OUTLET + "/" + ID + ".json");
        byte[] body = "{\"k\":\"Ü\"}".getBytes(StandardCharsets.UTF_8);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(200, body, 7));
        AtomicBoolean existedDuringParse = new AtomicBoolean();
        when(parser.parse(anyString(), anyString())).thenAnswer(inv -> {
            existedDuringParse.set(Files.exists(file));
            throw new SparPriceParseException(ID, "boom", null);
        });

        assertThatThrownBy(() -> source(root).fetch(ID, OUTLET)).isInstanceOf(SparPriceParseException.class);

        assertThat(existedDuringParse).isTrue();
        verify(parser).parse(ID, new String(body, StandardCharsets.UTF_8));
    }

    @Test
    void aParseExceptionPropagatesAsTheSameInstance() {
        SparPriceParseException failure = new SparPriceParseException(ID, "bad body", null);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(200, "{}".getBytes(), 1));
        when(parser.parse(anyString(), anyString())).thenThrow(failure);

        assertThatThrownBy(() -> source(root).fetch(ID, OUTLET)).isSameAs(failure);
        assertThat(failure.remainingRequests()).isEqualTo(1);
    }

    @Test
    void aNotFoundWithoutTheCodeAndAFailedArchiveCarryTheBudget() throws IOException {
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(404, "<html/>".getBytes(), 3));
        assertThatThrownBy(() -> source(root).fetch(ID, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.remainingRequests()).isEqualTo(3));

        Path notADirectory = Files.writeString(root.resolve("blocker"), "x");
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(200, "{}".getBytes(), 4));
        assertThatThrownBy(() -> source(notADirectory).fetch(ID, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.remainingRequests()).isEqualTo(4));
    }

    @Test
    void theParserIsNeverCalledWhenTheArchiveFails() throws IOException {
        Path notADirectory = Files.writeString(root.resolve("blocker"), "x");
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(200, "{}".getBytes(), 1));

        assertThatThrownBy(() -> source(notADirectory).fetch(ID, OUTLET))
                .isInstanceOf(SparPriceFetchException.class);

        verifyNoInteractions(parser);
    }

    @Test
    void theParserIsNeverCalledWhenTheFetchFails() {
        when(http.get(ID, OUTLET)).thenThrow(new SparPriceFetchException(ID, 500, null, "boom", null));

        assertThatThrownBy(() -> source(root).fetch(ID, OUTLET)).isInstanceOf(SparPriceFetchException.class);

        verifyNoInteractions(parser);
    }
}
