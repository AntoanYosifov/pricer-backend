package com.antdevrealm.pricer_backend.ingestion.archive;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

@Component
public class RawPayloadArchive {

    private final Path root;

    public RawPayloadArchive(@Value("${pricer.ingestion.archive-dir:var/raw}") Path root) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
    }

    public Path store(List<String> segments, byte[] body) throws IOException {
        Objects.requireNonNull(body, "body");
        Path target = resolve(segments);
        Files.createDirectories(target.getParent());
        Files.write(target, body);
        return target;
    }

    private Path resolve(List<String> segments) {
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("no path segments");
        }
        Path target = root;
        for (String segment : segments) {
            if (segment == null || segment.isBlank() || segment.contains("/") || segment.contains("\\")
                    || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("unsafe archive path segment: " + segment);
            }
            target = target.resolve(segment);
        }
        return target;
    }
}
