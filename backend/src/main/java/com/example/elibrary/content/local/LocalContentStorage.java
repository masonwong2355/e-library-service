package com.example.elibrary.content.local;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.PathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import com.example.elibrary.content.ContentStorage;
import com.example.elibrary.shared.ApiException;
import com.example.elibrary.shared.ErrorCode;

/**
 * Serves files from a folder on the local disk.
 *
 * <p>An object key is treated as untrusted input even though it comes from the database, because a wrong row must
 * never be able to reach a file outside the storage root. A key is accepted only if it is a plain relative path with
 * no ".." or "." segments, the real file it points at (after following any symbolic links) is still inside the real
 * root, and that file is a readable, non-empty regular file that really is a PDF.
 */
@Component
public class LocalContentStorage implements ContentStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalContentStorage.class);
    private static final int MAX_KEY_LENGTH = 512;
    private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    private final Path root;

    /** Public so tests can point one at a folder of their own; in the application Spring supplies the root. */
    public LocalContentStorage(@Value("${elibrary.storage.root}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public Resource open(String objectKey) {
        requirePlainRelativeKey(objectKey);
        Path file = realFileInsideRoot(objectKey);
        requireReadablePdf(file, objectKey);
        return new PathResource(file);
    }

    private void requirePlainRelativeKey(String key) {
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH
                || key.startsWith("/") || key.indexOf('\\') >= 0 || key.indexOf('\0') >= 0 || key.indexOf(':') >= 0) {
            throw unavailable("key is not a plain relative path");
        }
        // -1 keeps empty segments, so "a//b" and a trailing "/" are caught as well.
        boolean badSegment = Arrays.stream(key.split("/", -1))
                .anyMatch(segment -> segment.isEmpty() || segment.equals(".") || segment.equals(".."));
        if (badSegment) {
            throw unavailable("key has an empty, '.' or '..' segment");
        }
    }

    /** Follows symbolic links, then checks the real location is still under the real root. */
    private Path realFileInsideRoot(String key) {
        try {
            Path candidate = root.resolve(key).normalize();
            if (!candidate.startsWith(root)) {
                throw unavailable("key resolves outside the storage root");
            }
            Path real = candidate.toRealPath();
            if (!real.startsWith(root.toRealPath())) {
                throw unavailable("key resolves outside the storage root through a link");
            }
            return real;
        } catch (NoSuchFileException e) {
            throw unavailable("file does not exist");
        } catch (IOException e) {
            throw unavailable("file could not be resolved: " + e.getClass().getSimpleName());
        }
    }

    private void requireReadablePdf(Path file, String key) {
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw unavailable("not a readable regular file");
        }
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw unavailable("not a .pdf file");
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] start = in.readNBytes(PDF_SIGNATURE.length);
            if (!Arrays.equals(start, PDF_SIGNATURE)) {
                throw unavailable("empty, or does not start like a PDF");
            }
        } catch (IOException e) {
            throw unavailable("file could not be read: " + e.getClass().getSimpleName());
        }
    }

    /** The reason goes to the log; the caller, and so the client, only ever sees CONTENT_UNAVAILABLE. */
    private ApiException unavailable(String reason) {
        log.atWarn().addKeyValue("reason", reason).log("Content file refused");
        return new ApiException(ErrorCode.CONTENT_UNAVAILABLE);
    }
}
