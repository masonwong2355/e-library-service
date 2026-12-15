# E-Library Service: design notes

The full design discussion behind the [README](../README.md): run options, the whole API and error list, the database,
content delivery in depth, consistency, caching and limits, trade-offs, a possible split into two services, and what is
not done. The README is the short version; this is the reference.

Contents: [Run](#run) · [API](#api) · [Architecture](#architecture) · [Database](#database) ·
[Content delivery](#content-delivery) · [Caching and limits](#caching-and-limits) · [Assumptions](#assumptions) ·
[Consistency](#consistency) · [Trade-offs](#trade-offs) · [Splitting into two services](#splitting-into-two-services-later) ·
[Not done](#not-done-and-what-i-would-do-next)

## Run

Needs Docker. Ports 3100, 8080, 8081 and 5432 must be free.

```bash
docker compose up -d --build
```

| What | Where |
|---|---|
| Web app | http://localhost:3100 (`alice` or `bob`, password `password`) |
| Swagger UI | http://localhost:8080/swagger-ui.html |
| Health | http://localhost:8080/actuator/health |

Keycloak takes about half a minute to start. The credentials are for local demo only.
The content files are mounted read-only from `sample-content/`; nothing else needs to be set up.
The database is created and filled with sample data on first start; `docker compose down -v` resets it.

**Without Docker for the application.** Start only the database and Keycloak, then run the backend and the web app
on your machine (JDK 21 and Node needed):

```bash
docker compose up -d postgres keycloak
(cd backend && ./mvnw spring-boot:run)      # the content folder defaults to ../sample-content
(cd web && npm install && npm run dev)       # http://localhost:3100
```

Set `CONTENT_STORAGE_ROOT` to use another folder of page images (it is the folder that the pages' prefixes are relative to).

Get a token for curl or Swagger's **Authorize** button (the password grant is enabled only to make this demo easy):

```bash
TOKEN=$(curl -s http://localhost:8081/realms/elibrary/protocol/openid-connect/token \
  -d grant_type=password -d client_id=elibrary-web -d username=alice -d password=password \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])')

# Pride and Prejudice. Any book id or journal id from the browse endpoints works.
curl -s -X POST http://localhost:8080/api/v1/loans \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"itemId": "10000000-0000-4000-8000-000000000001"}'
```

Tests (JDK 21 and a running Docker daemon): `cd backend && ./mvnw verify`.
The coverage report is written to `backend/target/site/jacoco/`.

## API

| Method and path | Auth | Purpose |
|---|---|---|
| `GET /api/v1/books?q=&page=&size=` | none | Browse and search books |
| `GET /api/v1/books/{id}` | none | Book details |
| `GET /api/v1/journals?q=&page=&size=` | none | Browse and search journals |
| `GET /api/v1/journals/{id}` | none | Journal details and the list of its articles (titles and abstracts; never the files) |
| `GET /api/v1/availability?itemIds=a,b,c` | none | Free licences for up to 50 books or journals. A licence held by an expired loan counts as free, because the next borrower takes it over at once |
| `POST /api/v1/loans` | token | Borrow a book or a journal (`201`). Optional `Idempotency-Key` header makes retries safe |
| `GET /api/v1/loans?status=&page=&size=` | token | My loans: `ACTIVE` (default), `ENDED` or `ALL`, paged |
| `POST /api/v1/loans/{id}/return` | token | Return |
| `GET /api/v1/loans/{id}` | token | One of my loans. This is where the `Location` header of a borrow points |
| `GET /api/v1/loans/{id}/content` | token | What there is to read on an active loan, as JSON: a **book** (title, author, `totalPages`, due date) or a **journal** (its articles, each with `totalPages`). Never a file reference |
| `GET /api/v1/loans/{id}/pages/{pageNumber}` | token | One page image (`image/webp` or `image/png`) of a borrowed **book**, only while the loan is active |
| `GET /api/v1/loans/{id}/articles/{articleId}/pages/{pageNumber}` | token | One page image of an **article** of a borrowed journal, only while the loan is active and only if the article belongs to that journal |

There is no endpoint that returns a whole book, article or PDF.

Every list takes `page` (0 to 10,000) and `size` (1 to 50), so the offset (`page` times `size`) can never overflow: an absurd page is a
`400 VALIDATION_FAILED` naming `page`, not a 500.

Every error is an RFC 9457 problem detail with a stable `code` and a `requestId`, including the ones that never reach a
controller (a missing or invalid token):

```json
{ "status": 400, "title": "Bad Request", "code": "VALIDATION_FAILED", "detail": "Request validation failed",
  "requestId": "be77231969b6", "errors": [ { "field": "itemId", "message": "must not be null" } ] }
```

`errors` (the failing fields) appears for `VALIDATION_FAILED` and for a value of the wrong type. The same id is sent in
the `X-Request-Id` response header and is on the server's log lines for that request, so a reported id leads to the
full exception. The id is made by the server, never taken from the client.

| Status | `code` |
|---|---|
| 400 | `VALIDATION_FAILED` (a field or parameter is invalid; `errors` names it), `INVALID_REQUEST` (malformed JSON, a value of the wrong type such as an invalid UUID) |
| 401 | `UNAUTHORIZED` (missing, expired or invalid token; the `WWW-Authenticate: Bearer` challenge is kept) |
| 403 | `ACCESS_DENIED` |
| 404 | `BOOK_NOT_FOUND`, `JOURNAL_NOT_FOUND`, `ITEM_NOT_FOUND`, `LOAN_NOT_FOUND`, `ARTICLE_NOT_FOUND`, `PAGE_NOT_FOUND` (no such page for this loan); an unknown route is `INVALID_REQUEST` |
| 409 | `NO_LICENCE_AVAILABLE`, `ALREADY_BORROWED`, `LOAN_LIMIT_REACHED`, `LOAN_NOT_ACTIVE` |
| 422 | `IDEMPOTENCY_KEY_REUSED` |
| 500 | `CONTENT_UNAVAILABLE` (a valid loan whose page file is missing or not the image its name says, or a work with no pages prepared; says nothing about why or where), `INTERNAL_ERROR` (anything unexpected) |

**Unexpected errors.** A last-resort handler turns any exception nothing else claims (a bug, a database outage, an
inconsistency) into a generic `500 INTERNAL_ERROR` with the request id. The exception itself, with its stack trace, goes
only to the server log. Spring MVC's own errors (a bad method, an unsupported media type, an unknown route) keep their
4xx status, and Spring Security's own exceptions are passed on to its filters, so a 401 is never turned into a 500.
Every endpoint documents its errors, with examples, in Swagger UI. They are generated from the `ErrorCode` enum, so the docs follow the code.
The API is versioned in the path (`/api/v1`); a breaking change would go to `/api/v2` and run alongside.

## Architecture

One deployable service, split into three modules (`catalog`, `lending`, `content`) and a small `shared` package. Catalog and lending share one PostgreSQL database and each owns its own tables; content owns none.

```mermaid
flowchart LR
    Web[Next.js] -->|/api proxy + JWT| API
    Web -->|login, PKCE| KC[Keycloak]
    subgraph API[Spring Boot, one deployable]
        lending -->|CatalogService: labels, page references| catalog
        lending -->|ContentStorage: load a page| content
        lending --> shared
        catalog --> shared
        content --> shared
    end
    subgraph DB[PostgreSQL]
        CT[("catalog_item, book,<br/>journal, article<br/>(metadata and page references)")]
        LT[("licence, loan, users,<br/>idempotency_key")]
        LT -. "foreign key: licence.item_id" .-> CT
    end
    FS[("sample-content/<br/>page images, read-only")]
    catalog --> CT
    lending --> LT
    content --> FS
    API -.->|signing keys| KC
```

- `catalog` knows **what exists**: books, journals and the articles in a journal. It owns `catalog_item`, `book`,
  `journal` and `article`, including the page reference of each work (an object prefix, a page count and a page format). It is
  read-only and says nothing about who may borrow or read what.
- `lending` knows **who may read what**: it owns `licence`, `loan`, `users` and `idempotency_key`, and the borrowing and
  reading rules. A borrow is one local transaction. Lending asks the catalog (through `CatalogService`) for an item's
  title and kind, and for where a page is, and asks the content storage to load it.
- `content` only opens a file by object key. It knows nothing about loans, users or tokens, and no other module's
  tables; swapping local disk for S3 means another implementation of one small interface.
- `shared` holds errors, security and configuration.
- The one foreign key that crosses the line, `licence.item_id -> catalog_item.id`, is a database constraint only. In
  code, lending never touches catalog repositories or entities, and `Loan` and `Licence` hold a plain UUID, not a
  reference to a catalog entity.

### Code layout

Each module has the same shape, the familiar controller / service / repository / model layers:

```
backend/src/main/java/com/example/elibrary/
├─ catalog/                     what exists (read-only)
│  ├─ CatalogService            the front door: the only class other modules call
│  ├─ api/                      types other modules may use (Books, Journals, Items)
│  ├─ controller/               REST controllers
│  ├─ repository/               database access
│  └─ model/                    entities (CatalogItem, Book, Journal, Article)
├─ lending/                     who may read what
│  ├─ LoanService               the front door, and where the borrowing and reading rules are
│  ├─ LoanContentService        hands a reader the page they asked for (loads it after the rules pass)
│  ├─ OverdueLoanJob            returns overdue loans
│  ├─ LoanEvents                logs a borrow or a return once it has committed
│  ├─ api/                      what goes in and out of the service (Loans)
│  ├─ controller/               REST controllers
│  ├─ repository/               loans, licences, users, idempotency keys
│  └─ model/                    entities (Loan)
├─ content/                     how a file is opened
│  ├─ ContentStorage            the small interface other modules use
│  └─ local/                    LocalContentStorage: files on the local disk
└─ shared/                      errors, security, OpenAPI setup
```

Files directly in a module's folder are its public surface. A sub-folder is private to the module, except
`catalog/api`, which is exposed on purpose (`@NamedInterface`) because lending needs those types.
`content` exposes only its interface, `ContentStorage`; the implementation is in its private `local/` folder.
`api/` holds what goes in and out of the module's front door; `lending/api` is not shared with other modules,
so it needs no such exposure. Related small types are grouped in one file (`Books`, `Journals`, `Items`,
`Loans`) so there are fewer files to open.

Dependencies run one way, lending to catalog. That is why availability is a lending endpoint
(`/availability`) and not a field on a book: the catalog cannot know it without depending back on lending.
`ModularityTest` fails the build on a dependency cycle or on access to a package another module has not exposed.
Inside a module the layering is ordinary controller, service, repository.

### Domain model

- **Catalog item**: the identity and shared metadata (id, type, title, description) of everything that can be
  borrowed. A **book** or a **journal** is a catalog item plus what is specific to it, and shares its id, so an id
  is unique across both and the database knows which kind it is.
- **Book**: an item with an author and its pages, kept as images.
- **Journal** and **Article**: an item with a publisher and several articles, each article having its own pages. A new issue is a new journal with the
  issue in the title (for example "Journal of Sample Computing - Issue 2"), which keeps the model small.
- **What is borrowed**: a book, or a journal. Its articles are read through the loan.
- **Licence**: how many readers may hold a catalog item at once.
- **Loan**: a user, an item, borrowed, due and returned times. Active while not returned and not past due.
- **User**: a small local record of a Keycloak user, created on their first borrow. Keycloak stays the source of
  truth. We keep the token's subject, the latest username and our own `user_uuid`; other tables point at
  `user_uuid`, not at the identity provider's id. No email or other personal data is copied, so there is little
  to erase if a user leaves.

### Database

```mermaid
erDiagram
    catalog_item ||--o| book : "is a BOOK"
    catalog_item ||--o| journal : "is a JOURNAL"
    journal ||--o{ article : contains
    catalog_item ||--o| licence : "can be lent under"
    licence ||--o{ loan : "held by"
    users ||--o{ loan : borrows
    users ||--o{ idempotency_key : owns

    catalog_item {
        uuid id PK
        varchar item_type "BOOK or JOURNAL"
        varchar title
        text description
    }
    book {
        uuid item_id PK "FK (item_id, item_type)"
        varchar item_type "always BOOK"
        varchar author
        varchar object_prefix "relative folder of the pages, or null"
        int total_pages "1 to 9999, or null"
        varchar page_format "WEBP or PNG, or null"
    }
    journal {
        uuid item_id PK "FK (item_id, item_type)"
        varchar item_type "always JOURNAL"
        varchar publisher
    }
    article {
        uuid id PK
        uuid journal_id FK
        varchar title
        varchar authors
        text abstract
        varchar object_prefix "relative folder of the pages, or null"
        int total_pages "1 to 9999, or null"
        varchar page_format "WEBP or PNG, or null"
        int start_page
    }
    licence {
        uuid item_id PK "FK to catalog_item"
        int total_licences
        int available_licences
    }
    loan {
        uuid id PK
        uuid user_uuid FK
        uuid item_id FK "to licence"
        timestamptz borrowed_at
        timestamptz due_at
        timestamptz returned_at "null while out"
    }
    users {
        uuid user_uuid PK
        varchar subject "Keycloak sub, unique"
        varchar username
    }
    idempotency_key {
        uuid user_uuid PK "FK to users"
        varchar key_value PK
        varchar operation
        char request_hash
        uuid resource_id
    }
```

Ownership: `catalog_item`, `book`, `journal`, `article` belong to the catalog. `licence`, `loan`, `users`,
`idempotency_key` belong to lending.

Foreign keys: `book` and `journal` to `catalog_item (id, item_type)`; `article.journal_id` to `journal`;
`licence.item_id` to `catalog_item` (the only cross-module one); `loan.item_id` to `licence`;
`loan.user_uuid` and `idempotency_key.user_uuid` to `users`. Nothing cascades, so deleting something that is
still referenced fails instead of silently orphaning rows.

**Subtype integrity.** `book` and `journal` each carry an `item_type` column fixed by a CHECK (`'BOOK'` or
`'JOURNAL'`), and a composite foreign key `(item_id, item_type) -> catalog_item (id, item_type)`. What the database
therefore guarantees:

- a `book` row can exist only for a catalog item of type `BOOK`, and a `journal` row only for `JOURNAL`;
- one item cannot be both: a second subtype row is refused, and the item's type cannot be changed while its
  subtype row exists;
- a licence needs an existing catalog item, and a loan needs an existing licence.

What it does **not** guarantee: that every catalog item *has* a subtype row. A foreign key says "this row must point
at that kind of item", not "every item must be pointed at". So an item inserted on its own is accepted by the database, but it cannot be borrowed: the borrow names the item through its book or journal row, so a half-created item is reported as not found before any licence is taken. The catalog
is read-only for the application, and items are created together with their subtype row in one transaction (today
only the sample data does so; there is no import path yet). `db/catalog-orphans.sql` lists any item left without
one, and a test shows both the gap and the query. Closing the gap in the database would need a deferred constraint
trigger; that is not worth the complexity until there is an import path to protect.

**Indexes.** Each one answers a query that exists.

- `catalog_item`: the primary key; `unique (id, item_type)`, required by the composite foreign keys; a trigram index
  on `lower(title)` for search; and `(item_type, title, id)` for browsing in title order, one type at a time. There is
  deliberately no index on `item_type` alone: two values have too little selectivity, and the composite one covers it.
- `book (lower(author))` and `journal (lower(publisher))`: trigram indexes for search. User-supplied `%` and `_`
  are escaped, so they match literally.
- `article (journal_id, start_page)`: a journal's articles in page order.
- `loan`: a unique partial index on `(user_uuid, item_id) where returned_at is null` (one open loan per user and
  item); `(user_uuid, borrowed_at desc)` for "my loans"; a partial index on `due_at` for the overdue job;
  `(item_id)` for the foreign key and "who has this".
- `idempotency_key`: the primary key, and `created_at` for the 24-hour cleanup.
- Every id is a UUID, so ids cannot be guessed or counted and can be created outside the database. Random UUIDs
  spread inserts across an index; PostgreSQL 18's time-ordered `uuidv7()` would be the upgrade for the
  fast-growing `loan` table.
- A request carries only the token's subject, so a loan lookup joins `users` on the unique `subject` index in the same
  query, and a borrow first upserts the user row.

**Browse and search are different queries**, because they need different indexes. Measured with the SQL Hibernate
actually generates, on 300,000 books and 100,000 journals (PostgreSQL 17 in Docker on a laptop; one run each, so read
the ratios, not the milliseconds):

- *No search term* filters on `item_type` and orders by title, so PostgreSQL reads `catalog_item_browse` in order and
  stops after one page: about 0.6 ms. Without the type condition, or without the index, it scanned and sorted everything
  (about 230 ms), so the index only helps because the query is written to use it.
- *Three or more characters* finds the matching ids in `catalog_item` (title) and in `book` (author) separately and then
  joins. Title and author are now in different tables, so one `OR` across them could use neither trigram index; this
  shape uses both: about 5 to 7 ms, against about 120 ms for the `OR`.
- *One or two characters* keeps the plain `OR` filter. A trigram index cannot narrow so short a term, and the
  index-friendly shape was slower there (270 ms against 140 ms).

At the demo's 14 rows none of this matters and the planner scans the table anyway; it is there for when the
catalogue grows. Moving title to `catalog_item` would otherwise have quietly lost the search index, which is why
this was measured.

**Loan times.** The database also refuses a loan that is due before it was borrowed, or returned before it was
borrowed (`V4__loan_time_checks.sql`, which first checks existing rows and names any that break the rule).
Closing a loan records `greatest(now, borrowed_at)`, so two servers with slightly different clocks cannot produce a
return that predates its borrow.

**Content references.** The current content is not in the database: no page image, no document text and no row per page (the sample text from before V5 is kept, unused, in `legacy_content`). A book and an article each
carry three columns that are set together or not at all: `object_prefix`, `total_pages` and `page_format`. The prefix is a
*relative* folder such as `books/<id>/v1`, never an absolute path, a host or a signed URL, and the page key is derived from
it (`<prefix>/page-0001.webp`). Constraints refuse anything else (a prefix must start with a letter or digit, use only letters,
digits and `. _ - /`, have no `..`, `.`, empty segment or trailing slash; a page count is 1 to 9999; a format is `WEBP` or
`PNG`). `V5__content_files.sql` introduced a whole-file reference and kept the old text as `legacy_content`.
`V6__page_content.sql` (V5 was already applied, so it is not edited) renames V5's `object_key` and `content_type` to
`legacy_object_key` and `legacy_content_type`, adds the three page columns, and fills them **only** for rows whose V5 key is a
sample file's key; every other row keeps its data and has no pages until some are prepared (the migration prints their ids).
Nothing is deleted. Dropping the legacy columns is a later, separate step.

**Migrations.** `V3__catalog_item.sql` upgrades a database that already holds data, in one transaction. It refuses
to start if any id is used by both a book and a journal, or any licence points at neither, naming the ids and
changing nothing; it never merges or guesses. Then it creates `catalog_item`, copies the metadata, adds the
subtype keys, drops the old columns and moves the indexes, and checks the result last. Because it is one
transaction, a failed check undoes all of it, including the drops. Existing ids, loans,
licence counts, users and idempotency keys are untouched. `MigrationUpgradeTest` runs it on a version-2 database
that holds a loan, a key and a user, and on both kinds of bad data.

## Content delivery

A borrowed work is read **one page at a time**. Each page is a pre-rendered image (WebP) in private storage, the
backend serves a page only to a user whose loan allows it, and the database keeps only metadata and a reference to the
pages. There is no endpoint that returns a whole book, article or PDF.

### Why page-based content delivery?

**Problem.** A licence is a right to read for a limited time. If the service hands over the complete document, that right
ends up as a file in the reader's browser cache or downloads folder, where an expired or returned loan cannot touch it.

**Decision.** Pre-render every book and article into page images. A page is requested by *loan id, optionally article
id, and page number*, and is authorised again on every request, so the access check runs for every page the reader sees
and not once per document.

**Benefits**

- The access decision is enforced much more often: returning the book or the loan expiring stops the **next** page, not
  merely the next download.
- Nothing ever holds the complete work: the server sends one page, and the web app holds one page at a time.
- The first page appears quickly and a long book costs the browser no more than a short one.
- A page is a small file served by the backend from disk, so there is no document engine, PDF renderer or conversion
  step in the application. Pages are prepared **offline**.
- Metadata (title, author, page count) stays in PostgreSQL and the page images stay out of it, so the database stays small.

**Trade-offs (said plainly)**

- This is **not DRM**. A page that has been delivered is delivered: it can be screenshotted, and it cannot be revoked.
  The design limits how much a user can keep and for how long they can keep getting it, not what they do with a page they
  were entitled to see. A stolen token is usable until the loan ends or the token expires.
- Page images do not carry selectable text, search or accessibility features that a document would; a production
  system would add a text layer or an accessible alternative.
- Pages are rendered ahead of time, so they must be re-prepared when a work changes, and each page request costs a
  database read for the authorisation.
- Page-by-page requests are more requests than one download, and there is no rate limit in the app to bound them (see Assumptions). A page request needs one database query when the catalog facts it needs are already cached, and three for the first request for a book (see [Caching and limits](#caching-and-limits)).

**Future production architecture** (not built): private S3 bucket (no public access) behind CloudFront with origin access
control; the backend keeps the decision and issues **short-lived signed access for one page** (or a small number of
pages), capped by the loan's remaining time; versioned prefixes (`v1`, `v2`) for re-rendered works; watermarking per
reader and an audit trail of page access as a deterrent; and DRM or a licensed reader where the publishers' contracts
require it. The trade-off is a CDN that scales against revocation that is not immediate: a signed URL stays valid until
it expires, so its lifetime (short) is the control. Serving from the backend revokes at the next request but does not
scale. The database already holds *references* (`object_prefix`), so moving the storage changes the storage
implementation and adds a URL-issuing endpoint; the lending rules do not change.

### Architecture

```mermaid
flowchart LR
    B["Browser<br/>(Next.js page reader)"] -->|"GET /loans/{id}/pages/{n}<br/>Bearer token"| LC["lending<br/>LoanContentController<br/>LoanService: who, which loan, still active"]
    LC -->|"catalog.api: valid page reference"| CAT["catalog<br/>object_prefix, total_pages, page_format"]
    LC -->|"trusted key only"| ST["content<br/>ContentStorage.loadPage(key)"]
    CAT --> DB[("PostgreSQL<br/>metadata and references")]
    LC --> DB
    ST --> FS[("sample-content/<br/>page images, read-only")]
```

- **catalog** owns the metadata and the page references: title, author, `total_pages`, `page_format` and `object_prefix`.
  It also works out whether a page number is valid and builds the page's key (`<prefix>/page-0001.webp`).
- **lending** owns authorisation: whose loan, returned or expired, and that the article belongs to the loan's journal.
- **content** knows nothing about users or loans: it loads a file by a key that the backend has already approved.
- The frontend never sends a key, a path or a prefix.

### Where the pages are

```
sample-content/
├─ books/<book id>/v1/page-0001.webp … page-000N.webp
└─ journals/<journal id>/articles/<n>/v1/page-0001.webp …        n = 1, 2, 3, by position in the journal
```

108 small WebP pages (8 books of 5 to 8 pages, 18 articles of 2 to 4 pages, about 49 KB a page, 5 MB in all) are
committed, so a reviewer generates and downloads nothing. They hold original sample text laid out as pages.
`scripts/generate-sample-pages.mjs` regenerates them deterministically (it needs Node, `npm install` in `scripts/`,
Chrome and `cwebp`; none of that is needed to run the service). Articles are numbered by position, not named by id,
because their ids are made up when a database is first created.

The storage root is `elibrary.storage.root` (environment variable `CONTENT_STORAGE_ROOT`). Docker Compose mounts
`./sample-content` at `/app/sample-content` **read-only**, readable by the non-root `app` user, and the folder is **not**
a served static resource and is not under Next.js `public`. Tests use temporary folders of their own.

### Reading a page

```mermaid
sequenceDiagram
    participant B as Browser
    participant C as LoanContentController
    participant L as LoanService
    participant K as CatalogService
    participant D as PostgreSQL
    participant S as ContentStorage
    B->>C: GET /loans/{id}/pages/{n}, Bearer token
    Note over C: Spring Security validates the token. The user is its subject.
    C->>L: bookPageRef(subject, loanId, n)
    L->>D: this user's loan? returned? expired? a book?
    L->>K: bookPage(itemId, n)
    K->>D: object_prefix, total_pages, page_format
    Note over K: 1 <= n <= total_pages, else PAGE_NOT_FOUND
    K-->>L: key and media type
    L-->>C: page reference. The transaction has ended.
    C->>S: loadPage(key)
    Note over S: plain relative key, page-NNNN.webp or .png, real path inside the root, a regular file with the right signature
    S-->>C: a handle to the file
    C-->>B: 200, image bytes, Cache-Control: no-store, private
```

For a journal the reader first gets the articles and their page counts from `GET /loans/{id}/content`, then asks for
`GET /loans/{id}/articles/{articleId}/pages/{n}`. The article must belong to the journal the loan is for.

### Who may read a page

Every page request passes these checks, in order: (1) the token is valid; (2) the user is the token's subject, never
something the client supplies; (3) the loan is theirs, and anyone else's is "not found"; (4) it has not been returned;
(5) it has not expired (`isActiveAt`, the same rule as everywhere, so it is refused the moment it expires even before
the job closes it, and at exactly the due time); (6) the content type matches (book pages for a book loan, articles of
that journal for a journal loan); (7) the page number is valid for this work; (8) the file exists and is a real image.
Nothing is cached: no authorisation decision is reused between requests.

| Situation | Status |
|---|---|
| Active loan, own book or article, page in range | 200 (`image/webp` or `image/png`) |
| No token, or an invalid or expired one | 401 |
| Someone else's loan, or an unknown loan | 404 `LOAN_NOT_FOUND` |
| Returned loan, or expired loan | 409 `LOAN_NOT_ACTIVE` |
| Page number below 1, above 9999 or not a number | 400 |
| Page beyond the work's last page, or a journal loan on the book endpoint | 404 `PAGE_NOT_FOUND` |
| Article of another journal, unknown article, or a book loan on the article endpoint | 404 `ARTICLE_NOT_FOUND` |
| Page file missing or not the image its name says | 500 `CONTENT_UNAVAILABLE`, with no path or reason |

### Why a copied link gives nothing

The URL contains a loan id and a page number, neither of which is a key. Alice can send Bob her link: without a token Bob
gets 401; with his own token he gets 404, because the loan is not his. The token travels only in the `Authorization`
header (never in the URL, where it would be ignored), there are no public page URLs, and there is no route to a file:
static resources are switched off and the pages are under no served path.

### Keeping the files safe

A key is treated as untrusted even though it comes from the database. `LocalContentStorage` accepts it only if it is a
plain relative path (no leading `/`, backslash, `:`, NUL, or empty, `.` or `..` segment), its last segment is
`page-NNNN.webp` or `page-NNNN.png`, the real file it points at (after following symbolic links) is inside the real root,
and it is a readable regular file whose first bytes are the signature of the format its name claims (WebP `RIFF…WEBP`,
PNG). Whatever is wrong, the client sees the same `CONTENT_UNAVAILABLE`; the reason goes to the log, without any token,
path or file content. The database refuses malformed prefixes, page counts and formats too.

### Serving, and the database

A page is a Spring `Resource` streamed from disk (no Base64, no JSON, no bytes in the database). Headers are the image
type, `Content-Disposition: inline`, `Cache-Control: no-store, private` and `X-Content-Type-Options: nosniff`. **No
database transaction or connection is held while the bytes go out:** the authorisation and the reference lookup finish
first, and `LoanContentService` is deliberately not transactional. `spring.jpa.open-in-view` stays `false`.
`ContentStorageUseTest` checks that the file is opened outside any transaction with no connection in use, and that the
reading metadata never touches the storage.

### The reader in the web app

`PageReader` is one component used for a book and for each article of a journal. It shows the title, author or authors,
due date, `Page n of N`, previous and next, a page-number box, a progress bar and a close button; the arrow keys turn the
page; on a phone it fills the screen. It fetches the page with the user's token (an `<img>` cannot send an
`Authorization` header), shows it from an object URL, and **revokes that URL** when the page changes, the reader closes
or unmounts, or the user signs out. A request for a page that is no longer wanted is aborted. It never fetches ahead,
and stores nothing in localStorage, IndexedDB or Cache Storage. If the loan ends while it is open, the next page is
refused, the reader says so, stops showing the page and refreshes the loan list. A session that has expired, a missing
page, an unavailable page and a network failure each have a message.

### Try it with curl

```bash
token() { curl -s http://localhost:8081/realms/elibrary/protocol/openid-connect/token \
  -d grant_type=password -d client_id=elibrary-web -d username=$1 -d password=password \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])'; }
ALICE=$(token alice); BOB=$(token bob); API=http://localhost:8080/api/v1

# Alice borrows a book (Great Expectations) and asks what there is to read
LOAN=$(curl -s -X POST $API/loans -H "Authorization: Bearer $ALICE" -H 'Content-Type: application/json' \
  -d '{"itemId": "10000000-0000-4000-8000-000000000006"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -s -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/content        # title, author, totalPages, dueAt

# She reads pages 1, 2 and 1 again: each request is one page
curl -s -D - -o page1.webp -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/pages/1 | head -8
curl -s -o page2.webp -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/pages/2     # 200
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/pages/99     # 404 PAGE_NOT_FOUND
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/pages/0      # 400

# Bob, with the same URL
curl -s -o /dev/null -w '%{http_code}\n' $API/loans/$LOAN/pages/1                                   # 401 no token
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $BOB" $API/loans/$LOAN/pages/1   # 404 not his loan

# Alice returns it, and the next page is refused
curl -s -X POST -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/return > /dev/null
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/pages/1     # 409

# A journal: borrow it, list its articles, read a page of one, try an article of another journal
JOURNAL=20000000-0000-4000-8000-000000000002
JLOAN=$(curl -s -X POST $API/loans -H "Authorization: Bearer $ALICE" -H 'Content-Type: application/json' \
  -d "{\"itemId\": \"$JOURNAL\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -s -H "Authorization: Bearer $ALICE" $API/loans/$JLOAN/content | python3 -m json.tool       # articles and their totalPages
curl -s -o page.webp -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$JLOAN/articles/<an article id>/pages/1   # 200
```

### Limitations

- Delivered pages cannot be revoked and can be screenshotted. This is **not DRM**, watermarking or copy protection.
- A compromised bearer token is usable until it expires or the loan ends.
- Local disk does not suit independently scaled instances without shared storage, and the backend carries every byte.
- Page images have no selectable text; a production reader would need an accessible text alternative.
- Rendering is offline. The service has no upload, admin or conversion path, so new works are prepared separately.

### Logging and retries

- **Success is logged after the commit.** "Item borrowed" and "Loan closed" are published as events from inside the
  transaction and logged by an `AFTER_COMMIT` listener, so the log cannot say a loan was made when the database rolled it
  back (`LoanEventLogTest`). This is operational logging. A compliance audit trail would be a record written in the same
  transaction, which is not built; Kafka or an outbox is not needed for this project.
- **The overdue job isolates its failures.** Each loan is expired on its own, and cleaning up old idempotency keys is
  separate housekeeping: if it fails it is logged and the loans that are due are still returned.
- **The web app keeps the Idempotency-Key as long as a borrow could have succeeded.** A network failure, a timeout or a
  5xx keeps it; so does a `401` (the session ended), because that means the server did not look at the request and says
  nothing about an earlier attempt whose reply was lost. Only a definite answer (success, or a rejection such as
  `ALREADY_BORROWED`) drops it. Otherwise a borrow that went through, followed by a `401`, would be retried with a new key
  and reported as "already borrowed".
- **The key survives a reload and a sign-in.** It is kept in `sessionStorage` (this tab only), scoped to the signed-in user
  and the item, and it expires after 24 hours, the same as the backend keeps keys. After a reload, a remount or the
  sign-in redirect, the page opens saying an earlier attempt may have gone through, and Borrow retries with the same key.
  On a `401` the page offers **Sign in again**. Another user, or another item, never reuses the key. If storage is
  unavailable the key is kept in memory only.
- **Browsing does not depend on availability.** The list is shown as soon as the catalog answers; availability comes from
  lending in a separate call, and if it fails each item says "Availability unknown" (Borrow is still decided by the backend).
- **A page that fails to load clears the previous page**, so the page number and the image on screen always agree.

## Caching and limits

**What is cached** (Caffeine, in each instance's memory, at most 10,000 entries, 10 minutes): an item's kind and title
(`CatalogService.label`) and where a work's pages are (prefix, page count and format). The page location is cached **once
per book or article, not once per page**, so turning to another page, or another reader opening the same book, reuses it.
These almost never change. A changed work is seen after at most 10 minutes; a re-rendered work uses a new prefix (`v2`)
and would need the entry evicted if it must show at once. A missing book or article is never cached.

**What is never cached:** whether a loan may be read. Every page request asks the database "is this loan this user's, and
active", so a returned or expired loan stops the next page at once. What a page costs in queries:

| Request | Queries |
|---|---|
| First page anyone reads of a book (cold) | 3: the loan, the item's kind, where the pages are |
| Another page of the same book | 1: the loan |
| Another reader, any page of that book | 1: the loan |
| After the entries expire (10 minutes) | back to 3 for the next request |

Before the cache, every page cost four queries (the user by subject, the loan, the item's kind, the page reference); now the
user and the loan are one join. `PageQueryCountTest` counts these numbers and checks that a returned loan is still refused.
Not cached: availability (it changes with every borrow and return), search results (too many keys), and book and
journal details (an HTTP `Cache-Control` and `ETag` would be cheaper than a server cache, and nothing measured needs it).

**Limits.** A stuck query or lock should not hold a connection for ever, or the pool runs dry and everything queues
behind one request. Every connection waits at most 3 s for a pool slot (`hikari.connection-timeout`), 5 s per
statement and 2 s for a lock (set when the connection is made; `DatabaseLimitsTest` checks them), and a transaction
is cut off after 10 s. The 2 s lock limit is the one that matters for a borrow: it takes a per-user advisory lock.
These numbers are starting points, not measurements. They also apply to Flyway, which shares the pool, so a large
migration would need a longer `statement_timeout`.

**An index that was not added.** A partial index on `loan (item_id, due_at) where returned_at is null` was measured for a
hot book with a million returned loans and 100 open ones, plus 100,000 overdue loans on other items. The existing partial
index `loan_overdue` already leaves out returned loans, so the million are never read; the overdue lookup and the
availability query took about 25 ms with that backlog. The new index did not help: the planner kept choosing `loan_overdue`
(32 ms and 21 ms), because the statistics for `item_id` are dominated by the returned loans. It would cost every write for
nothing. Such a backlog is not a normal state (the job closes up to 10,000 overdue loans a minute). Revisit it if `EXPLAIN`
on production data shows the overdue lookup reading many rows of other items.

## Assumptions

- A book or a journal has a limited number of licences, like a real e-lending agreement.
- A loan lasts 14 days. A user may hold 5 at once, and one per item.
- Overdue loans are returned automatically. There are no fines or renewals.
- The content is sample page images written for this project (5 to 8 pages a book, 2 to 4 pages an article), standing in for licensed works that a publisher would supply already rendered.
- A journal is borrowed as a whole and its articles are readable while it is on loan. Each issue of a magazine is a separate journal, named in its title.
- Browsing is public. Everything about loans needs a signed-in user.
- A retried borrow with the same `Idempotency-Key` returns the original loan. Keys are per user, kept 24 hours, and only successful borrows are remembered. Reusing a key for a different request is a `422`.
- The `idempotency_key` table is not tied to loans: it stores the operation, a hash of the request and the id of what was created, so a future operation adds a value, not a table.
- Rate limiting is not in the app. It belongs at the gateway or edge, where the real client address and a limit shared by all instances are available.

## Consistency

| Risk | Guard |
|---|---|
| Two users take the last licence | `UPDATE licence ... WHERE available_licences > 0` checks and decrements in one statement |
| One user's parallel requests pass the limit | A per-user PostgreSQL advisory lock for the length of the borrow |
| Duplicate open loan | Partial unique index, as a backstop to the service check |
| Licence given back twice (user and job together) | Closing is `UPDATE ... WHERE returned_at IS NULL`; only the winner releases |
| Two borrowers deadlock on each other's licences | A borrow touches one item's licence row only, which removes the cycle we found (each freeing a different item's licence first). Not a proof: the normal path takes the licence and then inserts the loan, while reclaiming an expired loan locks that loan first and then releases its licence. The concurrency tests run these paths against each other repeatedly |
| A loan has expired but still holds the last licence | The next borrower frees it on the spot (below), so nobody waits for the job |

**Transaction boundary.** A borrow is one local transaction, entirely inside lending and one database: lock the user,
check the loan limit, take the licence (one conditional `UPDATE`), insert the loan and the idempotency key. Any failure
rolls all of it back, including the licence. The only catalog access in it is one in-process primary-key read for the
item's title and kind (it also gives a clear 404 before any limit is checked). The licence's foreign key now guarantees
a licence belongs to a catalog item, so that read is no longer what protects consistency, only what the response
needs. No network call happens inside the transaction.

**Expired loans.** Access stops at the due time. The licence comes back in one of two ways, whichever is first:
a borrower who finds the item out of licences closes one expired loan of that item right then (`SELECT ... FOR UPDATE
SKIP LOCKED`, so a loan already being closed is passed over, never waited for), or the overdue job does it. The job
runs every minute. It walks the overdue loans oldest first in pages of 500, up to 20 pages a run, so one run is bounded. A loan
that fails is logged and passed over for that run, without holding up the ones after it, and is tried again in the
next run; a run reports how many it closed, how many it skipped (someone else, usually the user, closed the loan first, which is normal) and how many failed, and whether it stopped at the cap with more to do. Only a loan this run really closed counts as closed. Closing is
atomic, so the job is safe on several instances.

**What a user sees.** The availability endpoint counts a licence held by an expired loan as free, so the page agrees
with what a borrow will do and nobody is shown "0 available" for something they can borrow. It can still be stale by
the time someone clicks, so after a failed borrow the page asks again.

### Reconciliation

[`db/reconciliation.sql`](../backend/src/main/resources/db/reconciliation.sql) lists every item whose licences have
drifted from its loans. A healthy database returns no rows:

```sql
select l.item_id, l.total_licences, l.available_licences, count(o.id) as open_loans
from licence l
left join loan o on o.item_id = l.item_id and o.returned_at is null
group by l.item_id, l.total_licences, l.available_licences
having l.total_licences <> l.available_licences + count(o.id);
```

A loan past its due date still counts as open until it is closed, because its licence has not come back yet.
`ReconciliationTest` runs this query after borrows, returns, expiries and the job, and also checks that it does
report an item whose counter was changed by hand.

### Reading a lot of text

Browsing, details and article lists select only the columns they show (projections), and none of them touches a file
or even a page reference: the reference is read only when a reader with a loan asks for a page.
`CatalogQueriesTest` records the SQL Hibernate runs and fails if browsing selects `object_prefix`, and
`ContentStorageUseTest` fails if browsing or metadata ever call the storage.

Hand-written SQL is limited to lending: the licence counter (take and give back one licence), the user and idempotency-key
rows, and three loan queries (lock a user, lock one overdue loan, find a loan by token subject), where correctness depends on
one atomic statement or a lock. The catalog uses JPA only. The schema is owned by Flyway migrations (Hibernate only validates it).

## Trade-offs

| Choice | Why | Cost |
|---|---|---|
| Modular monolith | One team, one database, borrow must be atomic | Modules cannot scale separately |
| One `catalog_item` identity for books and journals | An id is unique across both; one query names any item; a new type is a new subtype table | An extra join for title and description |
| Composite foreign key for subtypes | The database enforces "a book row belongs to a BOOK item" with plain constraints, no triggers | It cannot enforce "every item has a subtype row"; creation is transactional instead |
| `licence.item_id` has a foreign key into `catalog_item` | The database refuses a licence for nothing | A cross-module constraint that must be dropped if the modules get separate databases |
| Licences live in `lending`, not `catalog` | A borrow is one local transaction, and the catalog stays read-only and cacheable | A list page needs a second call for availability |
| No foreign key across modules | Modules stay separable | Existence is checked in code, not by the database |
| Licence counter on one row per item | Availability is cheap to read and safe to update | A very popular item contends on one row |
| Books and journals as separate tables | Each has the fields it needs | Two lookups to resolve an id that could be either |
| Page images, one request per page, not a whole document | The licence is re-checked for every page, nothing complete is ever delivered, and the first page is quick | Not DRM (a delivered page can be kept); no selectable text; more requests; works must be rendered ahead of time |
| Page images on local disk, served by the backend | Self-contained for a reviewer: no cloud account, credentials or extra service, and the existing JWT and loan rules apply to every byte | The backend carries the bandwidth; local disk does not suit several instances without shared storage |
| The browser fetches each page as a Blob | The simplest way to send a Bearer token with the request, and the object URL is revoked when the page is replaced | One page is held in memory at a time; there is no preloading, so each turn waits for the network |
| Object prefixes in the database, not URLs or per-page rows | A store can change without touching rows; one row per work, not per page; nothing secret or machine-specific is stored | One more thing to keep in step with the files (a test checks it for the samples) |
| PostgreSQL trigram search | No second system to keep in sync | No ranking or typo tolerance |
| No cache for browse and search | Nothing measured needs one; only an item's kind and a page's location are cached (see Caching and limits) | Every browse reaches the database |
| Keycloak | No password handling in this code | One more container to run |
| Offset paging, fixed sort | Small catalogue, simple client | Slow for very deep pages |
| No rate limit in the app | A limit needs the real client address and a count shared by all instances, which only a gateway has | An unprotected API until a gateway is in front |

## Splitting into two services later

Not built, and not needed now. The boundaries are drawn so that it is practical:

1. **Own your data.** Give catalog and lending separate databases. Drop `licence_catalog_item_fk`, the only
   cross-module constraint; `licence.item_id` and `loan.item_id` are already plain UUIDs, with no entity
   relationship across the line.
2. **Replace the in-process call.** `CatalogService` is already the only door. Put a REST or gRPC client behind the
   same operations (`labels(ids)` in batches, and the page reference of a book or article), with timeouts, retries and a circuit breaker.
3. **Keep the borrow local.** A borrow must not wait on another service. Lending would keep a small local copy of
   `(id, type, title)` for the items it lends, filled from catalog events (published through an outbox), so naming
   and existence checks stay local. Reading a page is outside the transaction and can stay a remote call.
4. **Licences need to learn about new items.** Today a licence row is created with the item. After a split, an
   `ItemCreated` event, or an explicit lending-side action, creates it.
5. **Move carefully.** Put the two schemas side by side in one database first, with separate roles, then copy to
   separate databases (for example with logical replication), and switch over once reads agree.
6. **Consistency and failure.** Loans and licences keep their local transactions, so the invariant
   (`total = available + open loans`) is unaffected. The copied titles are eventually consistent, which is harmless
   because correctness never depends on a title. If the catalog is down, borrowing and returning still work;
   browsing and reading degrade. The checks that today run inside one database become per-service: orphaned items in
   the catalog, and licences for items the catalog no longer has, found by a periodic reconciliation.

## Not done, and what I would do next

Before production:

- A gateway with rate limiting (per user from the token, per IP for anonymous traffic); there is none in the app.
- Keycloak outside dev mode, HTTPS, and secrets from a secret manager.
- Request tracing and metrics (only health and structured logs exist today).
- Page images in a private object store (S3) behind a CDN with short-lived, per-page signed access, plus watermarking and an access audit trail if licences require it; see [Why page-based content delivery?](#why-page-based-content-delivery).
- A way to create catalog items together with their subtype row and licences, in one transaction (admin or an import). Today only the sample data does it.

Deliberately out of scope: admin and catalogue management, content upload and conversion, DRM, holds and waiting lists, renewals, web tests.

At larger scale, in the order I would expect to need it:

1. More app instances (the service is stateless).
2. HTTP caching of the catalog at the CDN, since it is read-only and separate from availability.
3. Read replicas for catalog queries.
4. `loan` partitioned by time, or ended loans moved to a history table; cursor paging for deep lists.
5. A search engine, fed through an outbox.
6. Separate services, only if teams or load actually diverge. Catalog is already read-only and independent.
