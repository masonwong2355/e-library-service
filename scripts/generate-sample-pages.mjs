#!/usr/bin/env node
/**
 * Renders the sample catalogue into page images under ../sample-content, one WebP file per page.
 *
 * The images are committed, so nobody has to run this to start the application. It is here so they can be
 * regenerated and reviewed. It runs offline, before the application exists, and is not part of it: the backend only ever
 * reads finished page files and does no document conversion at run time.
 *
 * It needs Node, `npm install` in this folder, Google Chrome (it lays pages out as HTML and photographs them) and
 * cwebp (`brew install webp`, or your package manager's libwebp tools).
 * Output can differ slightly between machines because it depends on the fonts installed; the committed files are
 * the reference. All text is original sample text written for this project.
 *
 * Layout of the output, which is also what the catalogue's object prefixes say:
 *   books/<book id>/v1/page-0001.webp ...
 *   journals/<journal id>/articles/<n>/v1/page-0001.webp ...      n = 1, 2, 3 in page order within the journal
 * Articles are numbered by position because the sample articles' ids are made up when a database is created, so they
 * differ between installations while their position in a journal does not.
 *
 * The page counts below are mirrored in V6__page_content.sql; SampleContentTest fails if the two ever disagree.
 */
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { chromium } from 'playwright-core';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', 'sample-content');
const PAGE_WIDTH = 800;
const PAGE_HEIGHT = 1130;          // A4 proportions
const SCALE = Number(process.env.SCALE ?? 1.25);

const BOOKS = [
  { n: 1, title: 'Pride and Prejudice', author: 'Jane Austen', pages: 7 },
  { n: 2, title: 'Frankenstein', author: 'Mary Shelley', pages: 8 },
  { n: 3, title: 'Moby-Dick', author: 'Herman Melville', pages: 6 },
  { n: 4, title: 'Dracula', author: 'Bram Stoker', pages: 8 },
  { n: 5, title: 'Jane Eyre', author: 'Charlotte Bronte', pages: 7 },
  { n: 6, title: 'Great Expectations', author: 'Charles Dickens', pages: 6 },
  { n: 7, title: 'The Time Machine', author: 'H. G. Wells', pages: 5 },
  { n: 8, title: 'Walden', author: 'Henry David Thoreau', pages: 7 },
];
const JOURNALS = [
  { n: 1, title: 'Journal of Sample Computing - Issue 1', publisher: 'Demo Press' },
  { n: 2, title: 'Journal of Sample Computing - Issue 2', publisher: 'Demo Press' },
  { n: 3, title: 'Annals of Placeholder Economics - Issue 1', publisher: 'Demo Press' },
  { n: 4, title: 'Annals of Placeholder Economics - Issue 2', publisher: 'Demo Press' },
  { n: 5, title: 'Review of Imaginary Biology - Issue 1', publisher: 'Example Society' },
  { n: 6, title: 'Review of Imaginary Biology - Issue 2', publisher: 'Example Society' },
];
const ARTICLES_PER_JOURNAL = 3;
const ARTICLE_AUTHORS = 'A. Author, B. Author';
/** 2, 3 or 4 pages, depending on the journal and the article's position in it. */
const articlePages = (journal, position) => 2 + ((journal + position) % 3);

// Original sentences. Each document picks and orders them from its own title, so no two documents read alike.
const SENTENCES = [
  'A library lends a licence to read, and a licence is only as useful as the care taken in handing it out.',
  'This sample text stands in for a licensed work so that the whole lending workflow can be shown from end to end.',
  'While a loan is active the reader may turn its pages, and once it is returned the next page is simply refused.',
  'The wording here is plain on purpose: it was written for this demonstration and belongs to no publisher.',
  'A good catalogue says what exists without saying who may read it, and a good lending service does the opposite.',
  'Keeping the pages out of the database keeps the database small, quick to back up and easy to reason about.',
  'Every page is asked for separately, because a loan can come to an end between one page and the next.',
  'Readers move at their own pace, so the application sends one page at a time rather than the whole work.',
  'Nothing in this paragraph is real literature; it exists to make a page look like a page and to give it some weight.',
  'When a licence expires the next borrower can take it over at once, so long waiting lists are rarely needed.',
  'The pages are stored under names that say only what they are, never where on a disk they happen to live.',
  'A reviewer can open any page, read a few lines, and confirm that the right page reached the right person.',
  'Short documents are enough to prove the point, and a short document is kinder to a reviewer than a long one.',
  'The sample catalogue holds books and journals, and each journal holds several short articles to choose from.',
  'A number at the foot of every sheet shows where the reader is, and how much of the work is still ahead.',
  'If a page is missing the service says so plainly, and without revealing anything about the machine it runs on.',
  'Borrowing is recorded once even when a request is repeated, so a flaky connection does not cost a second licence.',
  'The reading period is fourteen days, after which access ends whether or not the reader has reached the last page.',
  'Ownership is decided by the signed-in user and never by anything the browser claims about who it is.',
  'Design choices are easier to defend when each one answers a question that someone could really ask.',
  'A modest system that is correct is worth more than an impressive one that sometimes lends the same copy twice.',
  'The reader\'s browser keeps one page in memory at a time, and lets go of it as soon as the next one arrives.',
  'Sample text should be dull enough not to distract and long enough to fill a page, and this is both.',
  'Reading on screen is different from reading on paper, so margins, line length and spacing all matter.',
  'A page that is easy to read needs a steady rhythm: lines of moderate length, generous space and quiet type.',
  'The licence limits how many people may read at once, and the loan limits how long any one of them may keep it.',
  'Returning a book early is a courtesy to the next reader, and the system makes it a single step.',
  'Quiet defaults are the mark of careful software: nothing surprising happens unless someone asks for it.',
  'Each article in a journal is short enough to read in one sitting, and is lent together with its journal.',
  'When access ends the reader sees a clear message rather than a blank page or an error nobody can act on.',
  'Pages that have already been seen cannot be taken back, and this sample makes no claim that they can.',
  'A catalogue grows slowly and is read constantly, which is why it is kept apart from the records of who borrowed what.',
  'Good documentation tells the next engineer what was decided, what was given up, and why it was worth it.',
  'The most useful tests are the ones that fail when a rule is broken and stay quiet while the rule holds.',
  'Small, plain pages load quickly even on a slow connection, which makes the whole reader feel more reliable.',
  'The reading room is open at all hours, and the only thing that closes is the loan itself.',
  'A reader who has lost their place can type a page number and go straight to it.',
  'Consistent typography across every page helps a reader forget the software and attend to the text.',
  'The final sentence of a sample is no different from the first, except that nothing follows it.',
  'Words in a sample carry no meaning of their own, yet a careful reader will still notice when they run out.',
];

const seedOf = (text) => [...text].reduce((value, ch) => (value * 31 + ch.charCodeAt(0)) % 1000003, 7);

/** A small seeded random generator, so every run orders the sentences the same way. */
function random(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** Endless, deterministic sentences: the whole bank in a title-specific order, then again in another order. */
function* sentencesFor(title) {
  for (let pass = 0; ; pass++) {
    const next = random(seedOf(title) + pass * 7919);
    const order = SENTENCES.map((text) => [next(), text]).sort((x, y) => x[0] - y[0]).map(([, text]) => text);
    yield* order;
  }
}

const STYLE = `
  html, body { margin: 0; background: #fff; }
  .page { width: ${PAGE_WIDTH}px; height: ${PAGE_HEIGHT}px; box-sizing: border-box; position: relative; overflow: hidden;
          padding: 96px 92px 104px; color: #1d1d1f; font-family: Georgia, 'Times New Roman', serif; background: #fff; }
  .running { position: absolute; top: 44px; left: 92px; right: 92px; display: flex; justify-content: space-between;
             font: 12px/1 Helvetica, Arial, sans-serif; letter-spacing: .09em; text-transform: uppercase; color: #77706a;
             padding-bottom: 10px; border-bottom: 1px solid #e6e1da; }
  .footer { position: absolute; bottom: 44px; left: 0; right: 0; text-align: center;
            font: 14px/1 Helvetica, Arial, sans-serif; color: #77706a; letter-spacing: .04em; }
  .body { height: ${PAGE_HEIGHT - 96 - 104}px; overflow: hidden; }
  .kicker { font: 13px/1.4 Helvetica, Arial, sans-serif; letter-spacing: .12em; text-transform: uppercase; color: #8a6d3b; margin: 26px 0 0; }
  h1 { font-size: 46px; line-height: 1.12; margin: 14px 0 12px; font-weight: 700; letter-spacing: -.01em; }
  h1.article { font-size: 36px; }
  .author { font-size: 23px; font-style: italic; color: #4a4540; margin: 0 0 6px; }
  .detail { font: 15px/1.5 Helvetica, Arial, sans-serif; color: #77706a; margin: 0; }
  hr { border: 0; border-top: 2px solid #1d1d1f; width: 64px; margin: 28px 0 30px; }
  h2 { font-size: 26px; line-height: 1.25; margin: 4px 0 20px; font-weight: 700; }
  p { font-size: 20.5px; line-height: 1.7; margin: 0 0 17px; text-align: justify; hyphens: auto; }
  p:last-of-type { margin-bottom: 0; }
  .end { text-align: center; color: #77706a; font-size: 16px; font-style: italic; margin-top: 26px; }
`;

const escapeHtml = (text) => text.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

/**
 * Lays one page out in the browser. Sentences are added one at a time, grouped into paragraphs of the given lengths,
 * until the next one would not fit. Returns how many sentences the page took.
 */
async function layout(browser, doc, index, total, sentences, lengths) {
  const head = index === 0
    ? `<div class="kicker">${escapeHtml(doc.kicker)}</div>
       <h1 class="${doc.kind === 'article' ? 'article' : ''}">${escapeHtml(doc.title)}</h1>
       <p class="author">${escapeHtml(doc.byline)}</p>
       ${doc.detail ? `<p class="detail">${escapeHtml(doc.detail)}</p>` : ''}<hr>`
    : '';
  const chapter = doc.kind === 'book' && index % 3 === 0 ? `<h2>Chapter ${['One', 'Two', 'Three'][index / 3]}</h2>` : '';
  const html = `<style>${STYLE}</style>
    <div class="page">
      <div class="running"><span>${escapeHtml(doc.runningLeft)}</span><span>${escapeHtml(doc.runningRight)}</span></div>
      <div class="body">${head}${chapter}<div id="end" class="end">${index === total - 1 ? 'End of the sample text' : ''}</div></div>
      <div class="footer">Page ${index + 1} of ${total}</div>
    </div>`;
  await browser.setContent(html);
  return browser.evaluate(({ sentences, lengths }) => {
    const body = document.querySelector('.body');
    const end = document.getElementById('end');
    const overflows = () => body.scrollHeight > body.clientHeight;
    let used = 0, paragraph = null, inParagraph = 0, which = -1;
    for (const sentence of sentences) {
      if (!paragraph || inParagraph >= lengths[which]) {
        paragraph = document.createElement('p');
        body.insertBefore(paragraph, end);
        inParagraph = 0;
        which++;
      }
      const before = paragraph.textContent;
      paragraph.textContent = before ? `${before} ${sentence}` : sentence;
      if (overflows()) {
        if (before) paragraph.textContent = before; else paragraph.remove();
        break;
      }
      inParagraph++;
      used++;
    }
    return used;
  }, { sentences, lengths });
}

/** WebP encoding is done by Google's cwebp (libwebp), which has a preset tuned for text. */
function toWebp(png) {
  const directory = mkdtempSync(join(tmpdir(), 'pages-'));
  try {
    writeFileSync(join(directory, 'page.png'), png);
    // Lossless: pages are black text on white, which compresses far better without loss than with it, and stays sharp.
    execFileSync('cwebp', ['-quiet', '-lossless', '-z', '9', join(directory, 'page.png'), '-o', join(directory, 'page.webp')]);
    return readFileSync(join(directory, 'page.webp'));
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

async function render(browser, doc, directory) {
  const stream = sentencesFor(doc.title);
  const seed = seedOf(doc.title);
  const queue = [];
  mkdirSync(join(ROOT, directory), { recursive: true });
  let bytes = 0;
  for (let index = 0; index < doc.pages; index++) {
    while (queue.length < 40) queue.push(stream.next().value);      // more than a page can take
    const lengths = Array.from({ length: 20 }, (_, i) => 3 + ((seed + index + i) % 3));
    const used = await layout(browser, doc, index, doc.pages, queue, lengths);
    if (used === 0) throw new Error(`nothing fits on page ${index + 1} of ${doc.title}`);
    queue.splice(0, used);                                            // what was not used starts the next page
    const png = await browser.locator('.page').screenshot({ type: 'png' });
    const webp = toWebp(png);
    writeFileSync(join(ROOT, directory, `page-${String(index + 1).padStart(4, '0')}.webp`), webp);
    bytes += webp.length;
  }
  return bytes;
}

const chrome = await chromium.launch({ channel: 'chrome' });
const context = await chrome.newContext({ viewport: { width: PAGE_WIDTH, height: PAGE_HEIGHT }, deviceScaleFactor: SCALE });
const page = await context.newPage();
const only = process.env.ONLY;       // for example ONLY=book1 while experimenting

let totalBytes = 0;
let totalPages = 0;
for (const book of BOOKS) {
  if (only && only !== `book${book.n}`) continue;
  const id = `10000000-0000-4000-8000-${String(book.n).padStart(12, '0')}`;
  totalBytes += await render(page, {
    kind: 'book', title: book.title, byline: `by ${book.author}`, kicker: 'Sample edition', pages: book.pages,
    detail: 'Original sample text for the E-Library demo',
    runningLeft: book.title, runningRight: book.author,
  }, `books/${id}/v1`);
  totalPages += book.pages;
}
for (const journal of JOURNALS) {
  const id = `20000000-0000-4000-8000-${String(journal.n).padStart(12, '0')}`;
  for (let position = 1; position <= ARTICLES_PER_JOURNAL; position++) {
    if (only) continue;
    const pages = articlePages(journal.n, position);
    totalBytes += await render(page, {
      kind: 'article', title: `Sample article ${position} of ${journal.title}`, byline: ARTICLE_AUTHORS, kicker: journal.title,
      detail: `Published by ${journal.publisher}`, pages,
      runningLeft: journal.title, runningRight: `Article ${position}`,
    }, `journals/${id}/articles/${position}/v1`);
    totalPages += pages;
  }
}
await chrome.close();
console.log(`${totalPages} pages, ${(totalBytes / 1024).toFixed(0)} KB (${(totalBytes / totalPages / 1024).toFixed(1)} KB a page) at scale ${SCALE}`);
