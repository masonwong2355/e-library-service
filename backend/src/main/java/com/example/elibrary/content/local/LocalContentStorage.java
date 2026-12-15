package com.example.elibrary.content.local;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Pattern;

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
 * Serves page images from a folder on the local disk.
 *
 * <p>An object key is treated as untrusted input even though it comes from the database, because a wrong row must
 * never be able to reach a file outside the storage root. A key is accepted only if it is a plain relative path with
 * no ".." or "." segments, it names a page file (page-0001.webp), the real file it points at (after following any
 * symbolic links) is still inside the real root, and that file is a readable regular file that really is the image
 * its extension says.
 */
@Component
public class LocalContentStorage implements ContentStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalContentStorage.class);
    private static final int MAX_KEY_LENGTH = 1100;
    private static final Pattern PAGE_FILE = Pattern.compile("page-\\d{4}\\.(webp|png)");

    /** The bytes every file of a format starts with. WebP is "RIFF", four bytes of size, then "WEBP". */
    private static final Map<String, Signature> SIGNATURES = Map.of(
            "webp", new Signature(12, bytes -> startsWith(bytes, 0, "RIFF") && startsWith(bytes, 8, "WEBP")),
            "png", new Signature(8, bytes -> Arrays.equals(Arrays.copyOf(bytes, 8),
                    new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' })));

    private record Signature(int length, java.util.function.Predicate<byte[]> matches) {
    }

    private final Path root;

    /** Public so tests can point one at a folder of their own; in the application Spring supplies the root. */
    public LocalContentStorage(@Value("${elibrary.storage.root}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public Resource loadPage(String objectKey) {
        requirePlainRelativeKey(objectKey);
        Path file = realFileInsideRoot(objectKey);
        requireReadableImage(file);
        return new PathResource(file);
    }

    private void requirePlainRelativeKey(String key) {
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH
                || key.startsWith("/") || key.indexOf('\\') >= 0 || key.indexOf('\0') >= 0 || key.indexOf(':') >= 0) {
            throw unavailable("key is not a plain relative path");
        }
        // -1 keeps empty segments, so "a//b" and a trailing "/" are caught as well.
        String[] segments = key.split("/", -1);
        boolean badSegment = Arrays.stream(segments)
                .anyMatch(segment -> segment.isEmpty() || segment.equals(".") || segment.equals(".."));
        if (badSegment) {
            throw unavailable("key has an empty, '.' or '..' segment");
        }
        if (!PAGE_FILE.matcher(segments[segments.length - 1]).matches()) {
            throw unavailable("key does not name a page file");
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

    private void requireReadableImage(Path file) {
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw unavailable("not a readable regular file");
        }
        String name = file.getFileName().toString();
        Signature signature = SIGNATURES.get(name.substring(name.lastIndexOf('.') + 1));
        if (signature == null) {
            throw unavailable("not a supported image format");
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] start = in.readNBytes(signature.length());
            if (start.length < signature.length() || !signature.matches().test(start)) {
                throw unavailable("empty, or not the image its name says");
            }
        } catch (IOException e) {
            throw unavailable("file could not be read: " + e.getClass().getSimpleName());
        }
    }

    private static boolean startsWith(byte[] bytes, int offset, String text) {
        byte[] expected = text.getBytes(StandardCharsets.US_ASCII);
        return Arrays.equals(Arrays.copyOfRange(bytes, offset, offset + expected.length), expected);
    }

    /** The reason goes to the log; the caller, and so the client, only ever sees CONTENT_UNAVAILABLE. */
    private ApiException unavailable(String reason) {
        log.atWarn().addKeyValue("reason", reason).log("Content page refused");
        return new ApiException(ErrorCode.CONTENT_UNAVAILABLE);
    }
}
