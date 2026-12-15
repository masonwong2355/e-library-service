# E-Library Service

A backend service for an online library, with a small web app on top. Readers browse and search books and journals,
borrow them while licences last, read them on loan, and return them.

## Contents

- [Features](#features)
- [Assumptions](#assumptions)
- [In 30 seconds](#in-30-seconds)
- [Tech stack](#tech-stack)
- [Run](#run)
- [Architecture](#architecture)
- [Database design](#database-design)
- [APIs Design and Doc](#apis-design-and-doc)
- [Main flows](#main-flows): [browse, borrow and return](#1-browse-borrow-and-return) · [read a book](#2-read-a-book)
- [Key design decisions](#key-design-decisions)
- [Testing](#testing)
- [Limitations and what I would do next](#limitations-and-what-i-would-do-next)
- [More detail](#more-detail)

## Features

- **Browse and search** books and journals (public, no sign-in), with free licences shown for each.
- **Borrow** a book or a journal under a licence limit: 14 days, up to 5 loans at once, one per item. A retry with
the same `Idempotency-Key` returns the original loan instead of borrowing twice.
- **Return**, or let it expire: overdue loans are returned automatically and their licences freed.
- **Read what you have on loan**, one page at a time, in the web reader. A journal lists its articles first. After a return or expiry, the next page is refused.
- **Sign in with Keycloak**; the API only checks the token.
- **Swagger UI** for the whole API, with every error documented.

## Assumptions

- **Users:** about 50,000 registered readers.
- **Online at once:** about 5,000 (10%).
- **Peak requests:** about 600 a second (around 500 page turns plus about 100 borrows, returns and searches).
- A licence count limits how many people can borrow an item at once, like a real e-lending agreement.
- A loan lasts 14 days; a user may hold 5 and one per item. There are no fines or renewals.
- Browsing is public; everything about loans needs a signed-in user.



## In 30 seconds

A **modular monolith** with three modules:

- `catalog` (what exists, read-only)
- `lending` (licences, loans and who may
read) 
- `content` (loads a page by a key it is given).

One database, one deployable. Three things are worth checking:

1. **The last licence cannot be lent twice.** A borrow is one local transaction: an atomic
`UPDATE licence … WHERE available_licences > 0`, a per-user advisory lock so one user's parallel requests cannot pass
the 5-loan limit, and an `Idempotency-Key` so a retry returns the original loan.
2. **The loan decides access on every page.** A work is never delivered as a whole file. It is pre-rendered into page
images, and each page request re-checks the token, the loan's owner, return, expiry and that the page belongs to
that loan. Returning a book, or it expiring, stops the next page.
3. **Errors and failures are predictable.** Every error is an RFC 9457 problem detail with a stable `code` and a
`requestId`; unexpected exceptions become a generic 500 and the detail stays in the log.



## Tech stack


| Area       | Used                                                                                                            |
| ---------- | --------------------------------------------------------------------------------------------------------------- |
| Backend    | Java 21, Spring Boot 4.2, Spring Modulith (module boundaries), Spring Data JPA with `JdbcClient` for atomic SQL |
| Database   | PostgreSQL 17, Flyway migrations, pg\_trgm search indexes                                                       |
| Auth       | Keycloak 26 (OIDC, PKCE); the API is a Spring Security resource server that validates JWTs                      |
| Web        | Next.js 16, React 19, TypeScript, Mantine 9                                                                     |
| API docs   | springdoc OpenAPI (Swagger UI), RFC 9457 problem details                                                        |
| Cache      | Caffeine (item facts and page locations only)                                                                   |
| Tests      | JUnit 5, Testcontainers (real PostgreSQL), MockMvc, JaCoCo                                                      |
| Run        | Docker Compose                                                                                  |




## Run

Needs Docker. Ports 3100, 8080, 8081 and 5432 must be free.

```bash
docker compose up -d --build
```


| What       | Where                                                                                                                                                          |
| ---------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Web app    | [http://localhost:3100](http://localhost:3100)<br><br>account 1:<br>user: `alice`<br>password: password<br><br>account 2:<br>user: `bob`<br>password: password |
| Swagger UI | [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)                                                                                 |
| Health     | [http://localhost:8080/actuator/health](http://localhost:8080/actuator/health)                                                                                 |


Keycloak takes about half a minute to start. The database is created and filled with sample data on first start
(`docker compose down -v` resets it). The credentials are for local demo only. To run the backend and web app without
Docker for them, and to get a token for curl, see [Run in the design notes](docs/design.md#run).

Tests (JDK 21 and a running Docker daemon): `cd backend && ./mvnw verify`.



## Architecture

![A user opens the web app in a browser, which logs in with Keycloak and calls one Spring Boot app of three modules: catalog and lending use PostgreSQL, content reads page images. The app checks Keycloak's tokens.](docs/architecture.png)

`lending` calls `catalog` and `content`, never the other way round; `ModularityTest` fails the build if that is broken.

### Detailed system map

![Detailed system map: the reader signs in with Keycloak and uses the Next.js web app, which proxies /api to the Spring Boot backend. A shared layer validates tokens. Inside it, lending depends one way on catalog and content, and owns the overdue job and after-commit events. Data lives in PostgreSQL and a read-only folder of page images.](docs/architecture-detail.png)

The thick line is the borrow path (one local transaction); the dotted line is the occasional fetch of Keycloak's signing keys.
[docs/elibrary-architecture.html](https://masonwong2355.github.io/e-library-service/elibrary-architecture.html) adds the reasoning behind each decision and the two main flows;
the simple diagram's source is [docs/architecture-simple.html](https://masonwong2355.github.io/e-library-service/architecture-simple.html).



&nbsp;

## Database design

```mermaid
erDiagram
    catalog_item ||--o| book : "is a BOOK"
    catalog_item ||--o| journal : "is a JOURNAL"
    journal ||--o{ article : contains
    catalog_item ||--o| licence : "lent under"
    licence ||--o{ loan : "held by"
    users ||--o{ loan : borrows
    users ||--o{ idempotency_key : owns

    catalog_item {
        uuid id PK
        varchar item_type "BOOK or JOURNAL"
        varchar title
    }
    book {
        uuid item_id PK
        varchar author
        varchar object_prefix "where the pages are"
        int total_pages
    }
    journal {
        uuid item_id PK
        varchar publisher
    }
    article {
        uuid id PK
        uuid journal_id FK
        varchar title
        varchar object_prefix
        int total_pages
    }
    licence {
        uuid item_id PK
        int total_licences
        int available_licences
    }
    loan {
        uuid id PK
        uuid user_uuid FK
        uuid item_id FK
        timestamptz due_at
        timestamptz returned_at "null while out"
    }
    users {
        uuid user_uuid PK
        varchar subject "Keycloak sub"
    }
    idempotency_key {
        uuid user_uuid PK
        varchar key_value PK
        uuid resource_id
    }
```

`catalog_item`, `book`, `journal` and `article` belong to the catalog; `licence`, `loan`, `users` and `idempotency_key` to lending.

- **One identity for books and journals.** A book or journal shares its id with a `catalog_item`, through a composite foreign key
`(item_id, item_type)`, so an id cannot be both and a licence must point at a real item.
- **The database guards the rules that matter.** `available_licences` is checked between 0 and the total; a partial unique
index allows one open loan per user and item; loan times are checked so a return cannot predate its borrow.
- **Pages are references, not data.** A book or article stores a prefix, a page count and a format; no image and no
row per page is in the database.
- **Schema by Flyway** (V1 to V6, never edited once applied); Hibernate only validates it. All ids are UUIDs.

Indexes, constraints and migrations in full: [docs/design.md](docs/design.md#database).



## APIs Design and Doc

Full reference: [docs/api.html](https://masonwong2355.github.io/e-library-service/api.html) (opens in the browser) and [docs/openapi.json](docs/openapi.json) (OpenAPI 3.1).



## Main flows

### 1. Browse, borrow and return

```mermaid
sequenceDiagram
    actor U as User
    participant W as Web app
    participant L as Lending
    participant C as Catalog
    participant D as PostgreSQL
    U->>W: browse or search
    W->>+C: GET /books?q=
    C->>+D: matching books
    D-->>-C: rows
    C-->>-W: a page of books
    W->>+L: GET /availability?itemIds=
    L->>+D: free licences (an expired loan counts as free)
    D-->>-L: counts
    L-->>-W: availability
    W-->>U: list with availability
    U->>W: Borrow
    W->>+L: POST /loans, Bearer token, Idempotency-Key
    rect rgb(235, 245, 235)
    Note over L,D: one local transaction
    L->>+D: lock this user, check the key was not used
    D-->>-L: not used
    L->>+C: does the item exist?
    C-->>-L: title and kind
    L->>+D: already borrowed? fewer than 5 loans?
    D-->>-L: ok
    L->>+D: take one licence (atomic update), or reclaim an expired loan's
    D-->>-L: one licence taken
    L->>+D: insert the loan (14 days)
    D-->>-L: saved, committed
    end
    L-->>-W: 201 loan
    W-->>U: loan shown
    U->>W: Return
    W->>+L: POST /loans/{id}/return
    L->>+D: close the loan and give the licence back (atomic)
    D-->>-L: done
    L-->>-W: the loan, now ended
    W-->>U: loan ended
```

- **Last licence:** two people borrowing at once cannot both get it; the update only succeeds while a licence is free.
- **Retry:** the same `Idempotency-Key` returns the original loan, so a lost reply never borrows twice.
- **Forgot to return:** the loan expires after 14 days; the next borrower, or a job that runs every minute, frees the licence.
- **Refusals:** `409` for no licence, already borrowed or the 5-loan limit; `404` for an unknown item.

### 2. Read a book

```mermaid
sequenceDiagram
    actor U as User
    participant W as Web app
    participant A as Spring Security
    participant L as Lending
    participant C as Catalog
    participant D as PostgreSQL
    participant S as Storage
    U->>W: Read
    W->>+L: GET /loans/{id}/content
    L-->>-W: title, author, page count (no file named)
    W-->>U: reader opens
    loop each page the user turns to
        W->>+A: GET /loans/{id}/pages/{n}, Bearer token
        Note over A: signature, issuer, audience, expiry
        A->>+L: the user is the token's subject
        L->>+D: this user's loan? returned? expired?
        D-->>-L: the loan
        L->>+C: item kind, and page n to a key (cached)
        C-->>-L: the key
        Note over L: checks done, database connection released
        L->>+S: load the page by that key
        Note over S: relative path, inside the root, real WebP or PNG
        S-->>-L: the file
        L-->>-A: the page
        A-->>-W: image, Cache-Control: no-store
        W-->>U: page shown
    end
```

The web reader asks only for the page on screen, shows it from an object URL, releases it when the page changes and stores
nothing. The loan is checked on every page, so a return or expiry stops the next one. A journal works the same way, with
`/articles/{articleId}/pages/{n}` after the user picks an article.


| Situation                               | Answer                                            |
| --------------------------------------- | ------------------------------------------------- |
| No token, or an invalid or expired one  | `401 UNAUTHORIZED`                                |
| Someone else's loan, or an unknown loan | `404 LOAN_NOT_FOUND` (ids reveal nothing)         |
| Returned or expired loan                | `409 LOAN_NOT_ACTIVE`                             |
| Page out of range                       | `404 PAGE_NOT_FOUND`                              |
| Page file missing or not a real image   | `500 CONTENT_UNAVAILABLE`, with no path or reason |


## Key design decisions


| Decision                                                      | Why                                                                                                | Cost                                                                                 |
| ------------------------------------------------------------- | -------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------ |
| Modular monolith, one database                                | One team; a borrow must be atomic across licence and loan                                          | Modules cannot scale separately; split path is in the design notes                   |
| Licences in `lending`, catalog read-only                      | A borrow is one local transaction; the catalog stays simple and cacheable                          | A list page needs a second call for availability                                     |
| Atomic licence update plus per-user advisory lock             | Correct under concurrency without serialising everyone                                             | A very popular item contends on one row                                              |
| Expired loans are reclaimed by the next borrower, or by a job | Availability and borrow agree; no waiting for a sweep                                              | A little extra logic in the borrow path                                              |
| Page images, one authorised request per page                  | The licence is re-checked on every page; nothing complete is ever delivered                        | **Not DRM**; more requests; no selectable text; works must be rendered ahead of time |
| Page references in the database, files on local disk          | One row per work, no images in the database; self-contained for a reviewer                         | The backend carries the bandwidth; one disk, so one instance without shared storage  |
| Loan authorisation is never cached; item facts are            | A returned loan must stop the next page at once, while a title or a page's location barely changes | A changed work shows after at most 10 minutes                                        |
| Keycloak for identity                                         | No password handling in this code                                                                  | One more container                                                                   |
| Timeouts on connection, statement, lock and transaction       | One stuck query cannot drain the pool                                                              | The numbers are starting points, not measurements                                    |


More, with the reasoning, in [docs/design.md](docs/design.md#trade-offs).



## Testing

**170 automated tests, about 94% line and 82% branch coverage** (JaCoCo). Run them with `cd backend && ./mvnw verify`;
there is no CI pipeline, so they are run locally (a fresh clone of this repo passes them).

- **Unit tests: 18**
- **Integration tests: 151** (Spring Boot with a real PostgreSQL), plus 1 architecture test for module boundaries

How the tests are built:

**A real PostgreSQL** (Testcontainers), not an in-memory database or mocks, because the important rules live in SQL,
constraints and locks.

- **The whole HTTP path** (MockMvc): security, validation, error format and the response itself. Most tests stand in for
a signed-in user; `JwtValidationTest` sends real signed tokens through the real decoder.
- **Real threads** for concurrency: many borrows at once against the same database, repeated, not one lucky run.
- **Guards were checked by breaking them on purpose** (for example the loan check on a page, the storage path check, the
exported API file), to confirm a test goes red.



## Limitations and what I would do next

- **Not DRM.** A page that has been delivered can be screenshotted and cannot be revoked; a stolen token works until it
expires or the loan ends. The design limits how much a user can get and for how long, not what they do with it.
- **No rate limiting in the app.** It belongs at a gateway, where the real client address and a shared count exist.
- **No renewals, admin, upload or catalogue management.** The sample data creates the catalogue.
- **Local disk storage.** Production would use a private S3 bucket behind a CDN with short-lived per-page access,
watermarking and an access audit trail. The trade-off is revocation that is no longer immediate.
- **Page images have no selectable text**, which production would need for accessibility.
- **Observability** is health, structured logs and a request id; there are no metrics or tracing.

## More detail

Everything in [docs/](docs/):

| File | What it is |
|---|---|
| [design.md](docs/design.md) | The full design notes: database and migrations, content delivery in depth, consistency and reconciliation, caching and limits, trade-offs, splitting into two services |
| [api.html](https://masonwong2355.github.io/e-library-service/api.html) | API reference with every error and example (opens in the browser) |
| [openapi.json](docs/openapi.json) | The same API as OpenAPI 3.1, for Postman or Swagger Editor; `OpenApiTest` keeps it in step with the code |
| [elibrary-architecture.html](https://masonwong2355.github.io/e-library-service/elibrary-architecture.html) | The architecture walkthrough, with the reasoning behind each decision and the two main flows |
| [architecture-simple.html](https://masonwong2355.github.io/e-library-service/architecture-simple.html) | Source of the simple architecture diagram in this README |
| [architecture.png](docs/architecture.png) | The simple architecture diagram, as shown above |
| [architecture-detail.png](docs/architecture-detail.png) | The detailed system map, as shown above |

