package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;

import com.example.elibrary.content.local.LocalContentStorage;
import com.example.elibrary.shared.ApiException;
import com.example.elibrary.shared.ErrorCode;

/**
 * The storage treats every object key as untrusted. A key is accepted only if it names a page file, and the real file it
 * points at, after links are followed, is a readable, regular file of the supported image type inside the storage root.
 * Whatever is wrong, the caller sees the same CONTENT_UNAVAILABLE, with no hint of why or where.
 */
class LocalContentStorageTest {

    private static final String WEBP = "books/a/v1/page-0001.webp";
    private static final String PNG = "books/a/v1/page-0002.png";

    @TempDir
    Path base;

    Path root;
    Path outside;
    LocalContentStorage storage;

    @BeforeEach
    void layout() throws IOException {
        root = Files.createDirectories(base.resolve("root"));
        outside = Files.createDirectories(base.resolve("outside"));
        storage = new LocalContentStorage(root.toString());
        Files.write(outside.resolve("page-0001.webp"), PageFixtures.webp("secret"));
        write(WEBP, PageFixtures.webp("a webp page"));
        write(PNG, PageFixtures.png("a png page"));
    }

    // ------------------------------------------------------------------ the good cases

    @Test
    void opensAWebpPageAndAPngPageInsideTheRoot() throws IOException {
        Resource webp = storage.loadPage(WEBP);
        Resource png = storage.loadPage(PNG);

        assertThat(webp.contentLength()).isEqualTo(Files.size(root.resolve(WEBP)));
        assertThat(png.contentLength()).isEqualTo(Files.size(root.resolve(PNG)));
        try (var in = webp.getInputStream()) {
            assertThat(new String(in.readNBytes(4))).isEqualTo("RIFF");
        }
    }

    @Test
    void aLinkThatStaysInsideTheRootIsFine() throws IOException {
        Files.createSymbolicLink(root.resolve("page-0007.webp"), root.resolve(WEBP));

        assertThat(storage.loadPage("page-0007.webp").exists()).isTrue();
    }

    // ------------------------------------------------------------------ keys that must never be followed

    @Test
    void anAbsoluteKeyIsRejected() {
        assertRejected(root.resolve(WEBP).toString());
        assertRejected(outside.resolve("page-0001.webp").toString());
        assertRejected("/etc/passwd");
    }

    @Test
    void aKeyThatClimbsOutOfTheRootIsRejected() {
        assertRejected("../outside/page-0001.webp");
        assertRejected("books/../../outside/page-0001.webp");
        assertRejected("books/a/v1/../../../../outside/page-0001.webp");
        assertRejected("./books/a/v1/page-0001.webp");
        assertRejected("books/./a/v1/page-0001.webp");
        assertRejected("books/a/v1/..");
    }

    @Test
    void emptySegmentsBackslashesDrivesAndControlCharactersAreRejected() {
        assertRejected("books//a/v1/page-0001.webp");
        assertRejected("books/a/v1/page-0001.webp/");
        assertRejected("books\\a\\v1\\page-0001.webp");
        assertRejected("C:\\page-0001.webp");
        assertRejected("books/a/v1/page-0001.webp\0.txt");
        assertRejected(null);
        assertRejected("");
        assertRejected("   ");
        assertRejected("a/".repeat(600) + "page-0001.webp");
    }

    @Test
    void anEncodedTraversalIsJustAFilenameThatDoesNotExist() {
        // Nothing here decodes a key, so "%2e%2e" is a literal name and not "..".
        assertRejected("%2e%2e/outside/page-0001.webp");
        assertRejected("..%2foutside/page-0001.webp");
    }

    // ------------------------------------------------------------------ links that point outside

    @Test
    void aFileLinkThatLeavesTheRootIsRejected() throws IOException {
        Files.createSymbolicLink(root.resolve("page-0009.webp"), outside.resolve("page-0001.webp"));

        assertRejected("page-0009.webp");
    }

    @Test
    void aFolderLinkThatLeavesTheRootIsRejected() throws IOException {
        Files.createSymbolicLink(root.resolve("escape"), outside);

        assertRejected("escape/page-0001.webp");
    }

    @Test
    void aLinkInTheMiddleOfAnOtherwiseNormalKeyIsStillFollowedAndChecked() throws IOException {
        Files.createDirectories(root.resolve("books/b"));
        Files.createSymbolicLink(root.resolve("books/b/v1"), outside);

        assertRejected("books/b/v1/page-0001.webp");
    }

    // ------------------------------------------------------------------ names that are not page files

    @Test
    void onlyAPageFileNameIsAccepted() throws IOException {
        for (String name : List.of("cover.webp", "content.pdf", "page-1.webp", "page-00001.webp", "page-0001.WEBP",
                "PAGE-0001.webp", "page-0001.webp.exe", "page-0001.jpg", "page-0001.gif", "page-0001.pdf", "page-0001.svg",
                "page-0001", ".page-0001.webp", "page-000a.webp")) {
            write("books/a/v1/" + name, PageFixtures.webp("renamed"));
            assertRejected("books/a/v1/" + name);
        }
    }

    // ------------------------------------------------------------------ files that must not be served

    @Test
    void aMissingFileIsRejected() {
        assertRejected("books/none/v1/page-0001.webp");
    }

    @Test
    void aFolderWithAPageLikeNameIsRejected() throws IOException {
        Files.createDirectories(root.resolve("books/a/v1/page-0003.webp"));

        assertRejected("books/a/v1/page-0003.webp");
    }

    /** A named pipe is not a regular file. It is refused before anything tries to open it, which would block. */
    @Test
    void aFileThatIsNotARegularFileIsRejected() throws Exception {
        Path pipe = root.resolve("books/a/v1/page-0004.webp");
        Process mkfifo = new ProcessBuilder("mkfifo", pipe.toString()).start();
        assumeTrue(mkfifo.waitFor() == 0, "mkfifo is not available here");

        assertRejected("books/a/v1/page-0004.webp");
    }

    @Test
    void anEmptyOrTooShortFileIsRejected() throws IOException {
        write("books/a/v1/page-0005.webp", new byte[0]);
        write("books/a/v1/page-0006.png", "\u0089PN".getBytes());

        assertRejected("books/a/v1/page-0005.webp");
        assertRejected("books/a/v1/page-0006.png");
    }

    @Test
    void aFileThatIsNotTheImageItsNameSaysIsRejected() throws IOException {
        write("books/a/v1/page-0005.webp", PageFixtures.png("a png under a webp name"));
        write("books/a/v1/page-0006.png", PageFixtures.webp("a webp under a png name"));
        write("books/a/v1/page-0007.webp", "<html>not an image</html>".getBytes());
        write("books/a/v1/page-0008.png", "%PDF-1.4 a pdf under a png name".getBytes());

        assertRejected("books/a/v1/page-0005.webp");
        assertRejected("books/a/v1/page-0006.png");
        assertRejected("books/a/v1/page-0007.webp");
        assertRejected("books/a/v1/page-0008.png");
    }

    @Test
    void aMissingRootRejectsEverything() {
        var broken = new LocalContentStorage(base.resolve("no-such-root").toString());

        assertThatThrownBy(() -> broken.loadPage(WEBP)).isInstanceOf(ApiException.class);
    }

    // ------------------------------------------------------------------ helpers

    private void write(String key, byte[] bytes) throws IOException {
        Path file = root.resolve(key);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    /** Every refusal is the same CONTENT_UNAVAILABLE and its message names no path, key or reason. */
    private void assertRejected(String key) {
        assertThatThrownBy(() -> storage.loadPage(key))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.CONTENT_UNAVAILABLE);
                    List.of(root.toString(), outside.toString(), "secret", "outside").forEach(
                            hint -> assertThat(e.getMessage()).doesNotContain(hint));
                });
    }
}
