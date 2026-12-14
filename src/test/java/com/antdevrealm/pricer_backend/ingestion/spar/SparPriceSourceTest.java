package com.antdevrealm.pricer_backend.ingestion.spar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SparPriceSourceTest {

    private static final String BUTTER = "2020001016297";
    private static final String OUTLET = "8999";
    // 23:30 UTC is already the next day in Vienna: the archive date must follow the Clock's zone.
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-12T23:30:00Z"), ZoneId.of("Europe/Vienna"));

    @TempDir
    Path root;

    private final SparPriceHttpClient http = mock(SparPriceHttpClient.class);

    private SparPriceSource source(Path archiveRoot) {
        return new SparPriceSource(http, new RawPayloadArchive(archiveRoot), new SparPriceParser(), CLOCK);
    }

    private Path archived() {
        return root.resolve("spar/price/2026-12-13/" + OUTLET + "/" + BUTTER + ".json");
    }

    private void respond(byte[] body, Integer remaining) {
        when(http.get(BUTTER, OUTLET)).thenReturn(new SparPriceHttpResponse(200, body, remaining));
    }

    @Test
    void archivesThenParses() throws IOException {
        byte[] body = Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-butter-2020001016297.json"));
        respond(body, 997);

        SparPriceResponse.Priced response = (SparPriceResponse.Priced) source(root).fetch(BUTTER, OUTLET);

        assertThat(response.price().articleId()).isEqualTo(BUTTER);
        assertThat(response.price().price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(response.remainingRequests()).isEqualTo(997);
        assertThat(Files.readAllBytes(archived())).isEqualTo(body);
    }

    @Test
    void aMissingBudgetPassesThroughAsNull() throws IOException {
        respond(Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-butter-2020001016297.json")), null);

        assertThat(source(root).fetch(BUTTER, OUTLET).remainingRequests()).isNull();
    }

    @Test
    void anUnparseableBodyIsStillArchived() throws IOException {
        byte[] body = "<html>maintenance</html>".getBytes(StandardCharsets.UTF_8);
        respond(body, 999);

        assertThatThrownBy(() -> source(root).fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceParseException.class,
                        e -> assertThat(e.articleId()).isEqualTo(BUTTER));
        assertThat(Files.readAllBytes(archived())).isEqualTo(body);
    }

    @Test
    void anArchiveFailureFailsTheArticleBeforeParsing() throws IOException {
        Path notADirectory = Files.writeString(root.resolve("blocker"), "x");
        respond("not even json".getBytes(StandardCharsets.UTF_8), 999);

        assertThatThrownBy(() -> source(notADirectory).fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.articleId()).isEqualTo(BUTTER));
    }

    @Test
    void anArticleIdThatCannotBeAPathFailsTheArticle() {
        when(http.get("../x", OUTLET)).thenReturn(new SparPriceHttpResponse(200, "{}".getBytes(), 999));

        assertThatThrownBy(() -> source(root).fetch("../x", OUTLET))
                .isInstanceOf(SparPriceFetchException.class);
    }

    @Test
    void aFetchFailurePropagatesUnchanged() {
        SparPriceFetchException failure = new SparPriceFetchException(BUTTER, 503, null, "Service Unavailable", null);
        when(http.get(BUTTER, OUTLET)).thenThrow(failure);

        assertThatThrownBy(() -> source(root).fetch(BUTTER, OUTLET)).isSameAs(failure);
        assertThat(root).isEmptyDirectory();
    }

    @Test
    void noPriceBodyIsArchivedAndReturnedAsNoPriceWithTheBudget() throws IOException {
        byte[] body = Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-no-price-404.json"));
        when(http.get(BUTTER, OUTLET)).thenReturn(new SparPriceHttpResponse(404, body, 998));

        SparPriceResponse response = source(root).fetch(BUTTER, OUTLET);

        assertThat(response).isEqualTo(new SparPriceResponse.NoPrice(BUTTER, 998));
        assertThat(Files.readAllBytes(archivedNoPrice())).isEqualTo(body);
        assertThat(archived()).doesNotExist();
    }

    @Test
    void aNoPriceAfterAPriceTheSameDayKeepsTheArchivedPriceBody() throws IOException {
        byte[] priced = Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-butter-2020001016297.json"));
        byte[] noPrice = Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-no-price-404.json"));
        when(http.get(BUTTER, OUTLET)).thenReturn(new SparPriceHttpResponse(200, priced, 998));
        source(root).fetch(BUTTER, OUTLET);
        when(http.get(BUTTER, OUTLET)).thenReturn(new SparPriceHttpResponse(404, noPrice, 997));

        source(root).fetch(BUTTER, OUTLET);

        assertThat(Files.readAllBytes(archived())).isEqualTo(priced);
        assertThat(Files.readAllBytes(archivedNoPrice())).isEqualTo(noPrice);
    }

    private Path archivedNoPrice() {
        return root.resolve("spar/price/2026-12-13/" + OUTLET + "/" + BUTTER + ".no-price.json");
    }

    @Test
    void aNotFoundWithoutTheNoPriceCodeFailsWithItsStatusAndArchivesNothing() {
        when(http.get(BUTTER, OUTLET)).thenReturn(new SparPriceHttpResponse(404,
                "<html>Cloudflare</html>".getBytes(StandardCharsets.UTF_8), 998));

        assertThatThrownBy(() -> source(root).fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> assertThat(e.httpStatus()).isEqualTo(404));
        assertThat(root).isEmptyDirectory();
    }
}
