package com.antdevrealm.pricer_backend.ingestion.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RawPayloadArchiveTest {

    @TempDir
    Path root;

    @Test
    void storesTheExactBytesUnderTheSegments() throws IOException {
        byte[] body = "{\"calculatedPrice\":1.59,\"name\":\"Teebutter Ö\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        Path stored = new RawPayloadArchive(root).store(List.of("spar", "price", "2026-12-13", "8999", "1.json"), body);

        assertThat(stored).isEqualTo(root.resolve("spar/price/2026-12-13/8999/1.json"));
        assertThat(Files.readAllBytes(stored)).isEqualTo(body);
    }

    @Test
    void aSecondStoreOnTheSameDayReplacesTheFile() throws IOException {
        RawPayloadArchive archive = new RawPayloadArchive(root);
        List<String> segments = List.of("spar", "1.json");

        archive.store(segments, "first, and longer".getBytes());
        Path stored = archive.store(segments, "second".getBytes());

        assertThat(Files.readString(stored)).isEqualTo("second");
    }

    @Test
    void aFailedRewriteLeavesTheEarlierBodyIntact() throws IOException {
        RawPayloadArchive archive = new RawPayloadArchive(root);
        List<String> segments = List.of("spar", "1.json");
        Path stored = archive.store(segments, "morning".getBytes());
        Path directory = stored.getParent();
        directory.toFile().setWritable(false);
        try {
            assumeFalse(Files.isWritable(directory), "running as a user that ignores directory permissions");
            assertThatThrownBy(() -> archive.store(segments, "evening".getBytes())).isInstanceOf(IOException.class);
        } finally {
            directory.toFile().setWritable(true);
        }

        assertThat(Files.readString(stored)).isEqualTo("morning");
    }

    @Test
    void aFailedMoveLeavesNoTemporaryFileBehind() throws IOException {
        Path occupied = Files.createDirectories(root.resolve("spar/1.json/child"));

        assertThatThrownBy(() -> new RawPayloadArchive(root).store(List.of("spar", "1.json"), "x".getBytes()))
                .isInstanceOf(IOException.class);

        try (var entries = Files.list(root.resolve("spar"))) {
            assertThat(entries).containsExactly(occupied.getParent());
        }
    }

    @Test
    void storesAnEmptyBody() throws IOException {
        Path stored = new RawPayloadArchive(root).store(List.of("empty.json"), new byte[0]);

        assertThat(stored).isEmptyFile();
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "a/b", "a\\b", "", " "})
    void rejectsASegmentThatCouldLeaveTheRoot(String segment) {
        assertThatThrownBy(() -> new RawPayloadArchive(root).store(List.of("spar", segment, "x.json"), new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(root).isEmptyDirectory();
    }

    @Test
    void rejectsNoSegments() {
        assertThatThrownBy(() -> new RawPayloadArchive(root).store(List.of(), new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUnwritableRootIsAnIOException() throws IOException {
        Path file = Files.writeString(root.resolve("blocker"), "x");

        assertThatThrownBy(() -> new RawPayloadArchive(file).store(List.of("spar", "1.json"), new byte[0]))
                .isInstanceOf(IOException.class);
    }
}
