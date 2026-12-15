package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * The storage treats every object key as untrusted. A key is accepted only if the file it really points at is a
 * readable, non-empty PDF inside the storage root, after links are followed. Whatever is wrong, the caller sees the
 * same CONTENT_UNAVAILABLE, with no hint of why or where.
 */
class LocalContentStorageTest {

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
        Files.write(outside.resolve("secret.pdf"), PdfFixtures.pdf("secret"));
        write("books/a/v1/content.pdf", PdfFixtures.pdf("a book"));
    }

    // ------------------------------------------------------------------ the good case

    @Test
    void opensAPdfInsideTheRootAndReportsItsLength() throws IOException {
        Resource resource = storage.open("books/a/v1/content.pdf");

        assertThat(resource.contentLength()).isEqualTo(Files.size(root.resolve("books/a/v1/content.pdf")));
        try (var in = resource.getInputStream()) {
            assertThat(new String(in.readNBytes(5))).isEqualTo("%PDF-");
        }
    }

    @Test
    void aLinkThatStaysInsideTheRootIsFine() throws IOException {
        Files.createSymbolicLink(root.resolve("alias.pdf"), root.resolve("books/a/v1/content.pdf"));

        assertThat(storage.open("alias.pdf").exists()).isTrue();
    }

    // ------------------------------------------------------------------ keys that must never be followed

    @Test
    void anAbsoluteKeyIsRejected() {
        assertRejected(root.resolve("books/a/v1/content.pdf").toString());
        assertRejected(outside.resolve("secret.pdf").toString());
        assertRejected("/etc/passwd");
    }

    @Test
    void aKeyThatClimbsOutOfTheRootIsRejected() {
        assertRejected("../outside/secret.pdf");
        assertRejected("books/../../outside/secret.pdf");
        assertRejected("books/a/v1/../../../../outside/secret.pdf");
        assertRejected("./books/a/v1/content.pdf");
        assertRejected("books/./a/v1/content.pdf");
        assertRejected("books/a/v1/..");
    }

    @Test
    void emptySegmentsBackslashesDrivesAndControlCharactersAreRejected() {
        assertRejected("books//a/v1/content.pdf");
        assertRejected("books/a/v1/content.pdf/");
        assertRejected("books\\a\\v1\\content.pdf");
        assertRejected("C:\\secret.pdf");
        assertRejected("books/a/v1/content.pdf\0.txt");
        assertRejected(null);
        assertRejected("");
        assertRejected("   ");
        assertRejected("a/".repeat(300) + "x.pdf");
    }

    @Test
    void anEncodedTraversalIsJustAFilenameThatDoesNotExist() {
        // Nothing here decodes a key, so "%2e%2e" is a literal name and not "..".
        assertRejected("%2e%2e/outside/secret.pdf");
        assertRejected("..%2foutside/secret.pdf");
    }

    // ------------------------------------------------------------------ links that point outside

    @Test
    void aFileLinkThatLeavesTheRootIsRejected() throws IOException {
        Files.createSymbolicLink(root.resolve("leak.pdf"), outside.resolve("secret.pdf"));

        assertRejected("leak.pdf");
    }

    @Test
    void aFolderLinkThatLeavesTheRootIsRejected() throws IOException {
        Files.createSymbolicLink(root.resolve("escape"), outside);

        assertRejected("escape/secret.pdf");
    }

    @Test
    void aLinkInTheMiddleOfAnOtherwiseNormalKeyIsStillFollowedAndChecked() throws IOException {
        Files.createDirectories(root.resolve("books/b"));
        Files.createSymbolicLink(root.resolve("books/b/v1"), outside);

        assertRejected("books/b/v1/secret.pdf");
    }

    // ------------------------------------------------------------------ files that must not be served

    @Test
    void aMissingFileIsRejected() {
        assertRejected("books/none/v1/content.pdf");
    }

    @Test
    void aFolderIsRejected() {
        assertRejected("books/a/v1");
    }

    @Test
    void aFileWithoutAPdfNameIsRejectedEvenIfItLooksLikeOne() throws IOException {
        write("books/a/v1/content.txt", PdfFixtures.pdf("renamed"));
        write("books/a/v1/content.PDF.exe", PdfFixtures.pdf("renamed"));

        assertRejected("books/a/v1/content.txt");
        assertRejected("books/a/v1/content.PDF.exe");
    }

    @Test
    void anEmptyFileIsRejected() throws IOException {
        write("books/empty/content.pdf", new byte[0]);

        assertRejected("books/empty/content.pdf");
    }

    @Test
    void aFileThatIsNotAPdfIsRejectedEvenWithAPdfName() throws IOException {
        write("books/html/content.pdf", "<html>not a pdf</html>".getBytes());
        write("books/short/content.pdf", "%PD".getBytes());

        assertRejected("books/html/content.pdf");
        assertRejected("books/short/content.pdf");
    }

    @Test
    void aMissingRootRejectsEverything() {
        var broken = new LocalContentStorage(base.resolve("no-such-root").toString());

        assertThatThrownBy(() -> broken.open("books/a/v1/content.pdf")).isInstanceOf(ApiException.class);
    }

    // ------------------------------------------------------------------ helpers

    private void write(String key, byte[] bytes) throws IOException {
        Path file = root.resolve(key);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    /** Every refusal is the same CONTENT_UNAVAILABLE and its message names no path, key or reason. */
    private void assertRejected(String key) {
        assertThatThrownBy(() -> storage.open(key))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.CONTENT_UNAVAILABLE);
                    List.of(root.toString(), outside.toString(), "secret", "outside").forEach(
                            hint -> assertThat(e.getMessage()).doesNotContain(hint));
                });
    }
}
