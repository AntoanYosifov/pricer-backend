package com.antdevrealm.pricer_backend.ingestion.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RawPayloadArchiveContractTest {

    @TempDir
    Path root;

    private static long files(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void createsAMissingRootOnFirstUse() throws IOException {
        Path notYet = root.resolve("var/raw");

        Path stored = new RawPayloadArchive(notYet).store(List.of("spar", "price", "1.json"), "x".getBytes());

        assertThat(stored).isEqualTo(notYet.resolve("spar/price/1.json"));
        assertThat(Files.readString(stored)).isEqualTo("x");
    }

    @Test
    void leavesNoTemporaryFilesBesideTheArchivedFile() throws IOException {
        new RawPayloadArchive(root).store(List.of("spar", "1.json"), "body".getBytes());
        new RawPayloadArchive(root).store(List.of("spar", "1.json"), "body two".getBytes());

        try (Stream<Path> siblings = Files.list(root.resolve("spar"))) {
            assertThat(siblings.map(p -> p.getFileName().toString())).containsExactly("1.json");
        }
    }

    @Test
    void storesNonAsciiSegmentsAndBytesUnchanged() throws IOException {
        byte[] body = new byte[] {(byte) 0xFF, (byte) 0xFE, 0x00, 0x0A, 0x7B};

        Path stored = new RawPayloadArchive(root).store(List.of("spar", "\u00fc-1.json"), body);

        assertThat(Files.readAllBytes(stored)).isEqualTo(body);
        assertThat(stored.getFileName().toString()).isEqualTo("\u00fc-1.json");
    }

    @Test
    void storedPathStaysInsideTheRoot() throws IOException {
        Path stored = new RawPayloadArchive(root).store(List.of("a", "b", "c.json"), new byte[0]);

        assertThat(stored.toRealPath()).startsWith(root.toRealPath());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a/", "/a", "a/..", "../a", "/etc/passwd", "C:\\x", "\\", "\t", "\n"})
    void rejectsMoreEscapingOrBlankSegmentsAndWritesNothing(String segment) throws IOException {
        Path archiveRoot = Files.createDirectory(root.resolve("archive"));

        assertThatThrownBy(() -> new RawPayloadArchive(archiveRoot)
                .store(List.of("spar", segment, "x.json"), "x".getBytes()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(files(root)).isZero();
        try (Stream<Path> inside = Files.list(archiveRoot)) {
            assertThat(inside).isEmpty();
        }
    }

    @Test
    void rejectsANulCharacterInASegmentAndWritesNothing() throws IOException {
        assertThatThrownBy(() -> new RawPayloadArchive(root).store(List.of("spar", "a\0b.json"), "x".getBytes()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(files(root)).isZero();
    }

    @Test
    void aRejectedLastSegmentLeavesNoEarlierDirectoriesBehind() throws IOException {
        Path archiveRoot = Files.createDirectory(root.resolve("archive"));

        assertThatThrownBy(() -> new RawPayloadArchive(archiveRoot).store(List.of("spar", "price", ".."), "x".getBytes()))
                .isInstanceOf(IllegalArgumentException.class);

        try (Stream<Path> inside = Files.list(archiveRoot)) {
            assertThat(inside).isEmpty();
        }
    }

    @Test
    void storingOverAnExistingDirectoryIsAnIOExceptionAndKeepsTheDirectory() throws IOException {
        Path dir = Files.createDirectories(root.resolve("spar/1.json"));
        Files.writeString(dir.resolve("keep"), "keep");

        assertThatThrownBy(() -> new RawPayloadArchive(root).store(List.of("spar", "1.json"), "x".getBytes()))
                .isInstanceOf(IOException.class);

        assertThat(Files.readString(dir.resolve("keep"))).isEqualTo("keep");
    }

    @Test
    void anUnwritableDirectoryIsAnIOExceptionAndCreatesNothing() throws IOException {
        Path dir = Files.createDirectories(root.resolve("spar"));
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assumeFalse(Files.isWritable(dir), "running as a user that ignores directory permissions");

            assertThatThrownBy(() -> new RawPayloadArchive(root).store(List.of("spar", "1.json"), "new".getBytes()))
                    .isInstanceOf(IOException.class);

            try (Stream<Path> siblings = Files.list(dir)) {
                assertThat(siblings).isEmpty();
            }
        } finally {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }
}
