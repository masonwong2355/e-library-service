#!/usr/bin/env python3
"""
Writes the sample PDFs that the demo catalogue points at, into ./sample-content.

The files are committed, so nobody has to run this. It exists so they can be regenerated and reviewed. It needs
only the Python standard library, and its output is deterministic (no dates, no random ids), so running it twice
gives identical bytes.

All text is original sample text written for this project. Nothing is copied from any book or journal.

Layout of the output, which is also what the catalogue's object keys say:

    books/<book id>/v1/content.pdf
    journals/<journal id>/articles/<n>/v1/content.pdf        n = 1, 2, 3 in page order within the journal

Articles are numbered instead of named by id because the sample articles' ids are generated when the database is
first created, so they differ between installations while their position in a journal does not.
"""
import os
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "sample-content")

# The sample catalogue, as seeded by V2__sample_catalogue.sql. Ids are the seed's fixed ones.
BOOKS = [  # (n, title, author, pages)
    (1, "Pride and Prejudice", "Jane Austen", 3),
    (2, "Frankenstein", "Mary Shelley", 4),
    (3, "Moby-Dick", "Herman Melville", 3),
    (4, "Dracula", "Bram Stoker", 5),
    (5, "Jane Eyre", "Charlotte Bronte", 4),
    (6, "Great Expectations", "Charles Dickens", 3),
    (7, "The Time Machine", "H. G. Wells", 2),
    (8, "Walden", "Henry David Thoreau", 4),
]
JOURNALS = [  # (n, title, publisher)
    (1, "Journal of Sample Computing - Issue 1", "Demo Press"),
    (2, "Journal of Sample Computing - Issue 2", "Demo Press"),
    (3, "Annals of Placeholder Economics - Issue 1", "Demo Press"),
    (4, "Annals of Placeholder Economics - Issue 2", "Demo Press"),
    (5, "Review of Imaginary Biology - Issue 1", "Example Society"),
    (6, "Review of Imaginary Biology - Issue 2", "Example Society"),
]
ARTICLES_PER_JOURNAL = 3
ARTICLE_AUTHORS = "A. Author, B. Author"

# Original sentences. Each document picks and orders them from its own title, so documents differ from each other.
SENTENCES = [
    "A library lends a licence to read, and the licence is only as useful as the care taken in handing it out.",
    "This sample text stands in for a licensed file so that the lending workflow can be shown end to end.",
    "While a loan is active the reader may open the document, and once it is returned the same request is refused.",
    "The wording here is deliberately plain: it is written for this demonstration and belongs to no publisher.",
    "A good catalogue says what exists without saying who may read it, and a good lending service does the opposite.",
    "Keeping the text out of the database keeps the database small, quick to back up, and easy to reason about.",
    "Every request for this document is checked again, because a loan can end between one request and the next.",
    "Readers move between pages, so the file is served in ranges that a browser can ask for one piece at a time.",
    "Nothing in this paragraph is real literature; it exists to make the page look like a page and to give it weight.",
    "When a licence expires the next borrower can take it over at once, so waiting lists are rarely needed here.",
    "The document is stored under a name that says only what it is, never where on a disk it happens to live.",
    "A reviewer can open this file, read a few lines, and confirm that the right document reached the right person.",
    "Small files are enough to prove the point, and a short document is kinder to a reviewer than a long one.",
    "The sample catalogue contains books and journals, and a journal holds several short articles to choose from.",
    "A page number at the foot of each sheet shows that the whole file arrived and that nothing was cut short.",
    "If the file is missing the service says so plainly and without revealing anything about the machine it runs on.",
    "Borrowing is recorded once even when a request is repeated, so a flaky connection does not cost a second licence.",
    "The reading period is fourteen days, after which access ends whether or not the reader has finished the text.",
    "Ownership is decided by the signed-in user and never by anything the browser claims about who it is.",
    "This closing paragraph repeats nothing important; it simply fills the last lines of the page with calm prose.",
    "Design choices are easier to defend when each one answers a question that someone could actually ask.",
    "A modest system that is correct is worth more than an impressive one that sometimes lends the same copy twice.",
    "The reader's browser keeps the document in memory while it is on screen, and lets go of it when it is closed.",
    "Sample text should be dull enough not to distract and long enough to be scrolled, and this is both.",
]

PAGE_W, PAGE_H = 595, 842          # A4 in points
MARGIN_X, MARGIN_TOP, MARGIN_BOTTOM = 72, 80, 72
BODY_SIZE, LEADING = 11, 15
MAX_CHARS = 84                     # Times at 11 pt averages well under 0.5 em, so this never overruns the margin


def esc(text):
    return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def wrap(text, width=MAX_CHARS):
    lines, line = [], ""
    for word in text.split():
        candidate = word if not line else line + " " + word
        if len(candidate) > width:
            lines.append(line)
            line = word
        else:
            line = candidate
    if line:
        lines.append(line)
    return lines


def seed_for(text):
    value = 7
    for ch in text:
        value = (value * 31 + ord(ch)) % 1000003
    return value


def paragraphs(title, count, per_paragraph=4):
    """Deterministic paragraphs of original sentences, ordered by a seed taken from the title."""
    seed = seed_for(title)
    out = []
    for p in range(count):
        picked = [SENTENCES[(seed + p * 5 + i * 7) % len(SENTENCES)] for i in range(per_paragraph)]
        out.append(" ".join(picked))
    return out


class Doc:
    """A tiny PDF writer: text pages in the standard Times and Helvetica fonts, which every reader has."""

    def __init__(self, title, author):
        self.title, self.author = title, author
        self.pages = []   # each page is a list of (font, size, x, y, text)

    def new_page(self):
        self.pages.append([])
        return self.pages[-1]

    def build(self):
        total = len(self.pages)
        objects = {}

        def add(num, body):
            objects[num] = body

        # 1 catalog, 2 pages tree, 3..5 fonts, 6 info; then a page object and a content stream per page
        first_page_obj = 7
        kids = " ".join(f"{first_page_obj + 2 * i} 0 R" for i in range(total))
        add(1, "<< /Type /Catalog /Pages 2 0 R >>")
        add(2, f"<< /Type /Pages /Kids [{kids}] /Count {total} >>")
        add(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>")
        add(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Bold >>")
        add(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        add(6, f"<< /Title ({esc(self.title)}) /Author ({esc(self.author)}) /Producer (E-Library sample generator) >>")
        for i, items in enumerate(self.pages):
            page_obj, stream_obj = first_page_obj + 2 * i, first_page_obj + 2 * i + 1
            items = items + [("F3", 9, PAGE_W / 2 - 30, 40, f"Page {i + 1} of {total}")]
            stream = "\n".join(
                f"BT /{font} {size} Tf {x:.1f} {y:.1f} Td ({esc(text)}) Tj ET" for font, size, x, y, text in items
            )
            add(page_obj, f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {PAGE_W} {PAGE_H}] "
                          f"/Resources << /Font << /F1 3 0 R /F2 4 0 R /F3 5 0 R >> >> /Contents {stream_obj} 0 R >>")
            add(stream_obj, f"<< /Length {len(stream.encode('latin-1'))} >>\nstream\n{stream}\nendstream")

        out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
        offsets = {}
        for num in sorted(objects):
            offsets[num] = len(out)
            out += f"{num} 0 obj\n{objects[num]}\nendobj\n".encode("latin-1")
        xref_at = len(out)
        size = max(objects) + 1
        out += f"xref\n0 {size}\n".encode("latin-1")
        out += b"0000000000 65535 f \n"
        for num in range(1, size):
            out += f"{offsets[num]:010d} 00000 n \n".encode("latin-1")
        out += f"trailer\n<< /Size {size} /Root 1 0 R /Info 6 0 R >>\nstartxref\n{xref_at}\n%%EOF\n".encode("latin-1")
        return bytes(out)


def layout(doc, heading, subtitle_lines, body_paragraphs):
    """Flows a heading, some detail lines and paragraphs over as many pages as they need."""
    page = doc.new_page()
    y = PAGE_H - MARGIN_TOP
    page.append(("F2", 20, MARGIN_X, y, heading[:60]))
    y -= 30
    for line in subtitle_lines:
        page.append(("F3", 11, MARGIN_X, y, line))
        y -= 16
    y -= 14
    for paragraph in body_paragraphs:
        for line in wrap(paragraph):
            if y < MARGIN_BOTTOM + 30:
                page = doc.new_page()
                y = PAGE_H - MARGIN_TOP
                page.append(("F3", 9, MARGIN_X, PAGE_H - 50, heading[:70]))
            page.append(("F1", BODY_SIZE, MARGIN_X, y, line))
            y -= LEADING
        y -= LEADING * 0.6


def fill_to(doc, heading, subtitle, want_pages, title_for_seed):
    """Adds paragraphs until the document has exactly want_pages pages (never an empty trailing page)."""
    count = 3
    while True:
        trial = Doc(doc.title, doc.author)
        layout(trial, heading, subtitle, paragraphs(title_for_seed, count))
        if len(trial.pages) >= want_pages or count > 60:
            break
        count += 1
    trial_pages = trial.pages
    # drop paragraphs one at a time if we overshot, so the page count is exact
    while len(trial_pages) > want_pages and count > 1:
        count -= 1
        trial = Doc(doc.title, doc.author)
        layout(trial, heading, subtitle, paragraphs(title_for_seed, count))
        trial_pages = trial.pages
    doc.pages = trial_pages
    return doc


def write(relative, data):
    path = os.path.join(ROOT, relative)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as handle:
        handle.write(data)
    os.chmod(path, 0o644)


def main():
    written = 0
    for n, title, author, pages in BOOKS:
        book_id = f"10000000-0000-4000-8000-{n:012d}"
        doc = Doc(title, author)
        fill_to(doc, title, [f"by {author}", "Sample edition for the E-Library demo. Original sample text."],
                pages, title)
        write(f"books/{book_id}/v1/content.pdf", doc.build())
        written += 1
    for n, title, publisher in JOURNALS:
        journal_id = f"20000000-0000-4000-8000-{n:012d}"
        for a in range(1, ARTICLES_PER_JOURNAL + 1):
            article_title = f"Sample article {a} of {title}"
            doc = Doc(article_title, ARTICLE_AUTHORS)
            fill_to(doc, article_title,
                    [ARTICLE_AUTHORS, f"{title}", f"Published by {publisher}", "Original sample text."],
                    1 + (a % 2), article_title)
            write(f"journals/{journal_id}/articles/{a}/v1/content.pdf", doc.build())
            written += 1
    print(f"wrote {written} PDFs under {os.path.normpath(ROOT)}")


if __name__ == "__main__":
    sys.exit(main())
