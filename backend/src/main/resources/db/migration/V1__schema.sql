create extension if not exists pg_trgm;

-- ============ catalog: what exists (read-only for the application) ============

create table book (
    id          uuid primary key default gen_random_uuid(),
    title       varchar(255) not null,
    author      varchar(255) not null,
    description text not null,
    content     text not null
);

create table journal (
    id          uuid primary key default gen_random_uuid(),
    title       varchar(255) not null,   -- includes the issue, e.g. "Journal of Sample Computing - Issue 2"
    publisher   varchar(255) not null,
    description text not null
);

create table article (
    id         uuid primary key default gen_random_uuid(),
    journal_id uuid not null references journal (id),
    title      varchar(255) not null,
    authors    varchar(255) not null,
    abstract   text not null,
    content    text not null,
    start_page integer not null check (start_page > 0)
);

-- Trigram indexes serve the "contains" search without a separate search engine.
create index book_title_search on book using gin (lower(title) gin_trgm_ops);
create index book_author_search on book using gin (lower(author) gin_trgm_ops);
create index journal_title_search on journal using gin (lower(title) gin_trgm_ops);
create index journal_publisher_search on journal using gin (lower(publisher) gin_trgm_ops);
create index article_by_journal on article (journal_id, start_page);

-- ============ lending: who may read what, and for how long ============

-- Licences for a book or a journal. item_id is the catalog's id, with no foreign key: the two modules
-- could one day live in separate databases, so the borrow checks the catalog in code instead.
-- A catalog item with no row here cannot be borrowed.
create table licence (
    item_id            uuid primary key,
    total_licences     integer not null check (total_licences > 0),
    available_licences integer not null check (available_licences between 0 and total_licences)
);

-- A local record of each Keycloak user who has borrowed. Keycloak stays the source of truth: subject is the
-- token's "sub" and the username is refreshed whenever the user borrows. No other personal data is copied.
-- Other tables point at user_uuid, our own key, so they do not depend on the identity provider's id format.
-- (Named "users" because "user" is a reserved word in PostgreSQL.)
create table users (
    user_uuid  uuid primary key default gen_random_uuid(),
    subject    varchar(255) not null unique,
    username   varchar(255),
    created_at timestamptz not null default now()
);

create table loan (
    id          uuid primary key,
    user_uuid   uuid not null references users (user_uuid),
    item_id     uuid not null references licence (item_id),
    borrowed_at timestamptz not null,
    due_at      timestamptz not null,
    returned_at timestamptz
);

-- Last line of defence for "one open loan per user per item".
create unique index loan_one_open_per_user_item on loan (user_uuid, item_id) where returned_at is null;
create index loan_overdue on loan (due_at) where returned_at is null;
-- Serves the paged "my loans" list.
create index loan_by_user on loan (user_uuid, borrowed_at desc);
-- Serves "who has this item", and the foreign key check against licence.
create index loan_by_item on loan (item_id);

-- Remembers what an idempotent request created, so a client retry gets that result instead of doing it twice.
-- Not tied to loans: operation says what was done (today only BORROW) and resource_id is what it created
-- (for BORROW, the loan id), so another operation needs a new value here and no new table. request_hash is a
-- fingerprint of the request, which catches a key reused for a different request.
create table idempotency_key (
    user_uuid    uuid not null references users (user_uuid),
    key_value    varchar(64) not null,
    operation    varchar(50) not null,
    request_hash char(64) not null,
    resource_id  uuid not null,
    created_at   timestamptz not null default now(),
    primary key (user_uuid, key_value)
);
create index idempotency_key_created on idempotency_key (created_at);
