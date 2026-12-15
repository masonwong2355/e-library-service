# E-Library Service

Browse books and journals, borrow them, read what you have on loan, and return it.
Java 21, Spring Boot 4, PostgreSQL, Keycloak, and a small Next.js front end.

## 5-minute reading path

1. **Run it** (below) and borrow a book and a journal.
2. **Read four files:**
   - [`LoanService`](backend/src/main/java/com/example/elibrary/lending/LoanService.java): the lending rules.
   - [`LicenceRepository`](backend/src/main/java/com/example/elibrary/lending/repository/LicenceRepository.java): how the last licence cannot be lent twice.
   - [`LoanContentService`](backend/src/main/java/com/example/elibrary/lending/LoanContentService.java) and [`LocalContentStorage`](backend/src/main/java/com/example/elibrary/content/local/LocalContentStorage.java): how a borrowed PDF reaches the reader, and how the file is kept safe (see [Content delivery](#content-delivery)).
   - [`LendingRulesTest`](backend/src/test/java/com/example/elibrary/LendingRulesTest.java): concurrency and expiry against a real database.
3. **Skim** [Assumptions](#assumptions) and [Trade-offs](#trade-offs).

The brief asks for the API, the source and this README. The web app, Keycloak, Docker Compose and CI are extras.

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

Set `CONTENT_STORAGE_ROOT` to use another folder of PDFs (it is the folder that object keys are relative to).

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
| `GET /api/v1/loans/{id}/content` | token | A borrowed **book** as a PDF (binary, streamed, supports `Range`), only while the loan is active |
| `GET /api/v1/loans/{id}/articles/{articleId}/content` | token | One **article** of a borrowed journal as a PDF, only while the loan is active and only if the article belongs to that journal |

Errors are RFC 9457 problem details with a stable `code`:

| Status | `code` |
|---|---|
| 400 | `ARTICLE_REQUIRED` (the loan is a journal: read one of its articles) |
| 404 | `BOOK_NOT_FOUND`, `JOURNAL_NOT_FOUND`, `ITEM_NOT_FOUND`, `LOAN_NOT_FOUND`, `ARTICLE_NOT_FOUND` |
| 409 | `NO_LICENCE_AVAILABLE`, `ALREADY_BORROWED`, `LOAN_LIMIT_REACHED`, `LOAN_NOT_ACTIVE` |
| 422 | `IDEMPOTENCY_KEY_REUSED` |
| 429 | `RATE_LIMITED` (with a `Retry-After` header) |
| 500 | `CONTENT_UNAVAILABLE` (a valid loan whose file is missing, empty or not a PDF; says nothing about why or where) |

A `Range` request that cannot be met is `416`, and a satisfiable one is `206`.

Invalid input is a `400`, and a missing or bad token is a `401`.
Every endpoint documents its errors, with examples, in Swagger UI. They are generated from the `ErrorCode` enum, so the docs follow the code.
The API is versioned in the path (`/api/v1`); a breaking change would go to `/api/v2` and run alongside.

## Architecture

One deployable service, split into two modules. They share one PostgreSQL database, and each owns its own tables.

```mermaid
flowchart LR
    Web[Next.js] -->|/api proxy + JWT| API
    Web -->|login, PKCE| KC[Keycloak]
    subgraph API[Spring Boot, one deployable]
        lending -->|CatalogService: labels, file reference| catalog
        lending -->|ContentStorage: open a file| content
        lending --> shared
        catalog --> shared
        content --> shared
    end
    subgraph DB[PostgreSQL]
        CT[("catalog_item, book,<br/>journal, article<br/>(metadata and file references)")]
        LT[("licence, loan, users,<br/>idempotency_key")]
        LT -. "foreign key: licence.item_id" .-> CT
    end
    FS[("sample-content/<br/>PDF files, read-only")]
    catalog --> CT
    lending --> LT
    content --> FS
    API -.->|signing keys| KC
```

- `catalog` knows **what exists**: books, journals and the articles in a journal. It owns `catalog_item`, `book`,
  `journal` and `article`, including the reference to each item's file (an object key and a content type). It is
  read-only and says nothing about who may borrow or read what.
- `lending` knows **who may read what**: it owns `licence`, `loan`, `users` and `idempotency_key`, and the borrowing and
  reading rules. A borrow is one local transaction. Lending asks the catalog (through `CatalogService`) for an item's
  title and kind, and for where its file is, and asks the content storage to open it.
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
│  ├─ LoanContentService        hands a reader the document they borrowed (opens the file after the rules pass)
│  ├─ OverdueLoanJob            returns overdue loans
│  ├─ api/                      what goes in and out of the service (Loans)
│  ├─ controller/               REST controllers
│  ├─ repository/               loans, licences, users, idempotency keys
│  └─ model/                    entities (Loan)
├─ content/                     how a file is opened
│  ├─ ContentStorage            the small interface other modules use
│  └─ local/                    LocalContentStorage: files on the local disk
└─ shared/                      errors, security, rate limiting, OpenAPI setup
```

Files directly in a module's folder are its public surface. A sub-folder is private to the module, except
`catalog/api`, which is exposed on purpose (`@NamedInterface`) because lending needs those types.
`content` exposes only its interface, `ContentStorage`; the implementation is in its private `local/` folder.
`api/` holds what goes in and out of the module's front door; `lending/api` is not shared with other modules,
so it needs no such exposure. Related small types are grouped in one file (`Books`, `Journals`, `Items`,
`Loans`) so there are fewer files to open.

Dependencies run one way, lending to catalog. That is why availability is a lending endpoint
(`/availability`) and not a field on a book: the catalog cannot know it without depending back on lending.
`ModularityTest` fails the build on a dependency cycle or on access to another module's `internal` package.
Inside a module the layering is ordinary controller, service, repository.

### Domain model

- **Catalog item**: the identity and shared metadata (id, type, title, description) of everything that can be
  borrowed. A **book** or a **journal** is a catalog item plus what is specific to it, and shares its id, so an id
  is unique across both and the database knows which kind it is.
- **Book**: an item with an author and one PDF file.
- **Journal** and **Article**: an item with a publisher and several articles, each article being one PDF file. A new issue is a new journal with the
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
        varchar object_key "relative key of the PDF, or null"
        varchar content_type "application/pdf"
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
        varchar object_key "relative key of the PDF, or null"
        varchar content_type "application/pdf"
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
- A request carries only the token's subject, so each call to the loan endpoints first looks up `user_uuid`
  by the unique `subject` index.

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

**Content references.** The database holds no document text. A book and an article each carry an `object_key` and a
`content_type`: a *relative* key such as `books/<id>/v1/content.pdf`, never an absolute path, a host or a signed URL.
Constraints refuse anything else (a key must start with a letter or digit, use only letters, digits and `. _ - /`, have no
`..`, `.`, empty segment or trailing slash, and come with a supported content type). `V5__content_files.sql` moves the
existing catalogue over without losing anything: the old text columns are renamed `legacy_content` and kept; a row
whose text is exactly the sample placeholder gets the key of its sample file, and any other row keeps its text and has
no key until a file is attached (the migration prints their ids). Dropping `legacy_content` is a later, separate step.

**Migrations.** `V3__catalog_item.sql` upgrades a database that already holds data, in one transaction. It refuses
to start if any id is used by both a book and a journal, or any licence points at neither, naming the ids and
changing nothing; it never merges or guesses. Then it creates `catalog_item`, copies the metadata, adds the
subtype keys, drops the old columns and moves the indexes, and checks the result last. Because it is one
transaction, a failed check undoes all of it, including the drops. Existing ids, loans,
licence counts, users and idempotency keys are untouched. `MigrationUpgradeTest` runs it on a version-2 database
that holds a loan, a key and a user, and on both kinds of bad data.

## Content delivery

The documents are real PDF files on disk. PostgreSQL keeps only metadata and a reference to each file.

### Where the files are

```
sample-content/
├─ books/<book id>/v1/content.pdf
└─ journals/<journal id>/articles/<n>/v1/content.pdf        n = 1, 2, 3 in page order within the journal
```

26 small PDFs (8 books, 18 articles; 2 to 5 pages a book) are committed, so a reviewer generates and downloads nothing.
They hold original sample text and page numbers. `scripts/generate_sample_pdfs.py` (Python standard library only)
writes them, deterministically, if they ever need regenerating. Articles are numbered by position, not named by id,
because the sample articles' ids are made up when a database is first created and so differ between installations;
a key is just data in the database, so a real catalogue can name files however it likes.

The storage root is `elibrary.storage.root` (environment variable `CONTENT_STORAGE_ROOT`). Docker Compose mounts
`./sample-content` at `/app/sample-content` **read-only** and the non-root `app` user can read it, so the
application can serve the files but never change them. Tests use a temporary folder of their own.

### Reading a book

```mermaid
sequenceDiagram
    participant B as Browser
    participant C as LoanContentController
    participant L as LoanService
    participant D as PostgreSQL
    participant S as ContentStorage
    B->>C: GET /loans/{id}/content, Bearer token, optional Range
    Note over C: Spring Security validates the token. The user is its subject.
    C->>L: bookContentRef(subject, loanId)
    L->>D: this user's loan? returned? expired? a book?
    L->>D: the book's object key and content type
    L-->>C: file reference. The transaction has ended.
    C->>S: open(objectKey)
    Note over S: plain relative key, real path inside the root, a non-empty regular PDF
    S-->>C: a handle to the file (no bytes read yet)
    C-->>B: 200 or 206, bytes streamed from disk as they are written
```

For a journal the reader first lists its articles with the ordinary `GET /journals/{id}`, then asks for one with
`GET /loans/{id}/articles/{articleId}/content`. The article must belong to the journal that the loan is for.

### Who may read

Every request, including each range of a download, passes these checks in order: (1) the token is valid; (2) the user
is the token's subject, never something the client supplies; (3) the loan is theirs, and anyone else's is "not found";
(4) it has not been returned; (5) it has not expired (`isActiveAt`, the same rule as everywhere, so a loan is refused
the moment it expires even before the job has closed it); (6) the content is part of that loan (a book loan reads the
book; a journal loan reads only that journal's articles); (7) the file exists and is a readable PDF.

| Situation | Status |
|---|---|
| Active loan, own book or article | 200 (206 for a range) |
| No token, or an invalid or expired one | 401 |
| Someone else's loan, or an unknown loan | 404 |
| Returned loan, or expired loan | 409 `LOAN_NOT_ACTIVE` |
| Article of another journal, or unknown article | 404 `ARTICLE_NOT_FOUND` |
| Journal loan on the book endpoint | 400 `ARTICLE_REQUIRED` |
| File missing, empty or not a PDF | 500 `CONTENT_UNAVAILABLE`, with no path or reason |

### Why a copied link gives nothing

The URL contains only a loan id, which is not a key. Alice can send Bob her link: without a token Bob gets 401; with
his own token he gets 404, because the loan is not his. The token travels only in the `Authorization` header (never in
the query string, which is not read), and there is no public route to a file: static resources are switched off, and
the files are not under any served path. What this does *not* do: a bearer token must still be kept safe;
authorisation applies when a request is made, so content already downloaded or buffered cannot be taken back; and
there is no DRM.

### Keeping the files safe

An object key is treated as untrusted even though it comes from the database. `LocalContentStorage` accepts it only if
it is a plain relative path (no leading `/`, backslash, `:`, NUL, or empty, `.` or `..` segment); the real file it
points at, after following any symbolic links, is still inside the real root (so a link cannot lead out); and that file
is a readable regular file, named `.pdf`, non-empty, and starting with `%PDF-`. Whatever is wrong, the client sees the
same `CONTENT_UNAVAILABLE`; the reason goes to the log, without any token or file content. The frontend never names a
file: it names a loan (and an article of that loan's journal). The database refuses malformed keys as well.

### Streaming, and the database

The body is a Spring `Resource`, so the file is streamed from disk as the response is written and never read into
memory (no `readAllBytes`, no Base64, no JSON). Spring answers a `Range` header with `206 Partial Content`, or `416`,
without a custom parser. Headers are `Content-Type: application/pdf`, `Content-Disposition: inline`,
`Cache-Control: no-store, private`, `X-Content-Type-Options: nosniff` and the length. **No database transaction or
connection is held while the bytes go out:** the authorisation and the lookup of the reference finish first, and
`LoanContentService` is deliberately not transactional. `ContentStorageUseTest` checks that the file is opened outside
any transaction and with no connection in use.

### The reader in the web app

The page cannot put an `Authorization` header on an iframe or a plain link, so it fetches the PDF with the user's
token, turns the response into a Blob and shows it in an iframe from an object URL. The URL is released when the
document is replaced, the reader is closed or unmounted, and the user signs out. It handles an expired session, an
ended loan, a missing file and a network failure with a message each. Because the file is read as a Blob, the browser
holds the whole PDF in memory and does not load it a range at a time, although the backend would serve ranges.

### Try it with curl

```bash
token() { curl -s http://localhost:8081/realms/elibrary/protocol/openid-connect/token \
  -d grant_type=password -d client_id=elibrary-web -d username=$1 -d password=password \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])'; }
ALICE=$(token alice); BOB=$(token bob); API=http://localhost:8080/api/v1

# Alice borrows a book (Great Expectations) and reads it
LOAN=$(curl -s -X POST $API/loans -H "Authorization: Bearer $ALICE" -H 'Content-Type: application/json' \
  -d '{"itemId": "10000000-0000-4000-8000-000000000006"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -s -D - -o book.pdf -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/content | head -8
head -c 8 book.pdf                                                    # %PDF-1.4
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" -H 'Range: bytes=0-99' $API/loans/$LOAN/content   # 206

# Bob, with the same URL
curl -s -o /dev/null -w '%{http_code}\n' $API/loans/$LOAN/content                                   # 401 no token
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $BOB" $API/loans/$LOAN/content   # 404 not his loan

# Alice returns it, and a new request is refused
curl -s -X POST -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/return > /dev/null
curl -s -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$LOAN/content   # 409

# A journal: list its articles, borrow it, read one, and try an article of another journal
JOURNAL=20000000-0000-4000-8000-000000000002
curl -s $API/journals/$JOURNAL | python3 -m json.tool | grep '"id"'          # the article ids
JLOAN=$(curl -s -X POST $API/loans -H "Authorization: Bearer $ALICE" -H 'Content-Type: application/json' \
  -d "{\"itemId\": \"$JOURNAL\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -s -o article.pdf -w '%{http_code}\n' -H "Authorization: Bearer $ALICE" $API/loans/$JLOAN/articles/<an article id>/content   # 200
```

### Why local storage, and what it costs

It keeps the assignment self-contained: no cloud account, no credentials, no extra infrastructure, one `docker compose up`,
and the existing JWT and loan rules cover every byte because the backend is the one serving them. The costs are real:

- Local disk does not suit independently scaled instances without shared storage.
- The backend carries all file bandwidth.
- The browser's Blob reading buffers the whole PDF.
- A file that has been downloaded cannot be revoked, and there is no DRM.

### Production: S3 and CloudFront

Not built. The same design moves to a private S3 bucket behind CloudFront (origin access control, so the bucket is never
public), with the object keys already in the database. The backend would keep the decision, and stop carrying the bytes:
after the same checks it would issue a short-lived CloudFront signed URL for the key, capped by the loan's remaining time,
and the browser (or its PDF viewer, with ranges) would fetch from the CDN. Adding it is another implementation of the
storage boundary plus a URL-issuing endpoint, and the lending rules do not change. The trade-off is delivery that scales
against immediate revocation: a signed URL stays valid until it expires, so its lifetime, and a short one, is the
control. Backend streaming revokes at the next request but does not scale; the CDN scales but revokes only as fast as the
URL expires.

## Rate limiting

- **In the app:** each user who sends a valid token may make 120 requests per minute to `/api`, browsing included.
  Over that, the API answers `429` with a `Retry-After` header, and every endpoint documents it. It is a
  fixed-window counter held in memory; expired windows are swept once a minute, not on every request.
- **At the edge (Cloudflare):** anything keyed on an IP address, meaning anonymous browsing and sign-in abuse,
  belongs in Cloudflare rate limiting rules. Only there is the real client address known; behind a proxy the
  app would see the proxy's address for everyone.
- Because the count is in memory, each instance counts alone. A shared limit across instances would need
  a gateway or a shared store.

## Assumptions

- A book or a journal has a limited number of licences, like a real e-lending agreement.
- A loan lasts 14 days. A user may hold 5 at once, and one per item.
- Overdue loans are returned automatically. There are no fines or renewals.
- The content is sample PDFs written for this project (2 to 5 pages a book, 1 or 2 pages an article), standing in for licensed files.
- A journal is borrowed as a whole and its articles are readable while it is on loan. Each issue of a magazine is a separate journal, named in its title.
- Browsing is public. Everything about loans needs a signed-in user.
- A retried borrow with the same `Idempotency-Key` returns the original loan. Keys are per user, kept 24 hours, and only successful borrows are remembered. Reusing a key for a different request is a `422`.
- The `idempotency_key` table is not tied to loans: it stores the operation, a hash of the request and the id of what was created, so a future operation adds a value, not a table.
- Rate limits that need a user are done in the app; limits that need an IP address are done at the edge (see [Rate limiting](#rate-limiting)).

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
next run; a run reports how many it closed and failed, and whether it stopped at the cap with more to do. Closing is
atomic, so the job is safe on several instances.

**What a user sees.** The availability endpoint counts a licence held by an expired loan as free, so the page agrees
with what a borrow will do and nobody is shown "0 available" for something they can borrow. It can still be stale by
the time someone clicks, so after a failed borrow the page asks again.

### Reconciliation

[`db/reconciliation.sql`](backend/src/main/resources/db/reconciliation.sql) lists every item whose licences have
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
or even a file reference: the reference is read only when a reader with a loan asks for the document.
`CatalogQueriesTest` records the SQL Hibernate runs and fails if browsing selects `object_key`, and
`ContentStorageUseTest` fails if browsing or metadata ever call the storage.

Plain SQL is used for exactly these statements, where correctness depends on one atomic update. Reads and
mapping use JPA, and the schema is owned by Flyway migrations (Hibernate only validates it).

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
| PDFs on local disk, streamed by the backend | Self-contained for a reviewer: no cloud account, credentials or extra service, and the existing JWT and loan rules apply to every byte | The backend carries the bandwidth; local disk does not suit several instances without shared storage |
| The browser reads the PDF as a Blob | The simplest way to send a Bearer token with the request | The whole file is held in browser memory; no incremental loading, although the backend supports `Range` |
| Object keys in the database, not URLs | A store can change without touching rows; nothing secret or machine-specific is stored | One more thing to keep in step with the files |
| PostgreSQL trigram search | No second system to keep in sync | No ranking or typo tolerance |
| No cache | Nothing measured needs one | Every browse reaches the database |
| Keycloak | No password handling in this code | One more container to run |
| Offset paging, fixed sort | Small catalogue, simple client | Slow for very deep pages |
| In-memory per-user rate limit, IP limits left to Cloudflare | No extra system; the app only knows users, not real IPs | Not shared between instances |

## Splitting into two services later

Not built, and not needed now. The boundaries are drawn so that it is practical:

1. **Own your data.** Give catalog and lending separate databases. Drop `licence_catalog_item_fk`, the only
   cross-module constraint; `licence.item_id` and `loan.item_id` are already plain UUIDs, with no entity
   relationship across the line.
2. **Replace the in-process call.** `CatalogService` is already the only door. Put a REST or gRPC client behind the
   same operations (`labels(ids)` in batches, and the file reference of a book or article), with timeouts, retries and a circuit breaker.
3. **Keep the borrow local.** A borrow must not wait on another service. Lending would keep a small local copy of
   `(id, type, title)` for the items it lends, filled from catalog events (published through an outbox), so naming
   and existence checks stay local. Reading the file is outside the transaction and can stay a remote call.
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

- Cloudflare rules for anonymous traffic, and a shared store if per-user limits must hold across instances.
- Keycloak outside dev mode, HTTPS, and secrets from a secret manager.
- Request tracing and metrics (only health and structured logs exist today).
- Files in a private object store (S3) behind a CDN with short-lived signed URLs; see [Content delivery](#content-delivery).
- A way to create catalog items together with their subtype row and licences, in one transaction (admin or an import). Today only the sample data does it.

Deliberately out of scope: admin and catalogue management, holds and waiting lists, renewals, web tests.

At larger scale, in the order I would expect to need it:

1. More app instances (the service is stateless).
2. HTTP caching of the catalog at the CDN, since it is read-only and separate from availability.
3. Read replicas for catalog queries.
4. `loan` partitioned by time, or ended loans moved to a history table; cursor paging for deep lists.
5. A search engine, fed through an outbox.
6. Separate services, only if teams or load actually diverge. Catalog is already read-only and independent.
