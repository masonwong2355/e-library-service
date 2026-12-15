-- Gives every borrowable thing one shared identity: catalog_item.
--
-- Before: book and journal each generated their own ids, and licence.item_id pointed at "a book id or a journal id"
-- with no foreign key, so nothing stopped one UUID being both, or a licence pointing at nothing.
-- After:  catalog_item holds id, type, title and description. book and journal hold only what is specific to
-- them and share the item's id. licence and loan keep working on the same ids, so nothing outside the catalog
-- changes. Existing ids, loans, licence counts, users and idempotency keys are preserved.
--
-- This runs in one transaction. If any check fails, nothing is changed.

-- 1. Refuse to continue if the data is ambiguous. We never merge or guess.
do $$
declare
    conflicts text;
    orphans   text;
begin
    select string_agg(b.id::text, ', ') into conflicts
    from book b join journal j on j.id = b.id;
    if conflicts is not null then
        raise exception 'Cannot migrate: these ids are used by both a book and a journal: %', conflicts;
    end if;

    select string_agg(l.item_id::text, ', ') into orphans
    from licence l
    where not exists (select 1 from book b where b.id = l.item_id)
      and not exists (select 1 from journal j where j.id = l.item_id);
    if orphans is not null then
        raise exception 'Cannot migrate: licences refer to items that are neither a book nor a journal: %', orphans;
    end if;
end $$;

-- 2. The shared identity and metadata.
create table catalog_item (
    id          uuid primary key,
    item_type   varchar(20) not null check (item_type in ('BOOK', 'JOURNAL')),
    title       varchar(255) not null,
    description text not null,
    -- Lets book and journal reference (id, item_type), so a subtype row can only exist for an item of its own type.
    unique (id, item_type)
);

insert into catalog_item (id, item_type, title, description)
select id, 'BOOK', title, description from book;
insert into catalog_item (id, item_type, title, description)
select id, 'JOURNAL', title, description from journal;

-- 3. book and journal become subtypes that share the item's id.
--    The item_type column exists only so the composite foreign key can pin each table to one type: a book row
--    can only point at an item of type BOOK, a journal row only at JOURNAL. Together with the primary keys that
--    also means one item cannot have both a book row and a journal row.
alter table book rename column id to item_id;
alter table book alter column item_id drop default;
alter table book add column item_type varchar(20) not null default 'BOOK' check (item_type = 'BOOK');
alter table book add constraint book_catalog_item_fk
    foreign key (item_id, item_type) references catalog_item (id, item_type);

alter table journal rename column id to item_id;
alter table journal alter column item_id drop default;
alter table journal add column item_type varchar(20) not null default 'JOURNAL' check (item_type = 'JOURNAL');
alter table journal add constraint journal_catalog_item_fk
    foreign key (item_id, item_type) references catalog_item (id, item_type);

-- 4. The metadata now lives only in catalog_item.
drop index book_title_search;
drop index journal_title_search;
alter table book drop column title, drop column description;
alter table journal drop column title, drop column description;

-- 5. A licence must belong to a catalog item. (article.journal_id keeps pointing at the journal's id.)
alter table licence add constraint licence_catalog_item_fk
    foreign key (item_id) references catalog_item (id);

-- 6. Indexes. Title search moves to catalog_item, where the title now is. Author and publisher search stay.
create index catalog_item_title_search on catalog_item using gin (lower(title) gin_trgm_ops);
-- Serves browsing in title order without a search term, one type at a time. The catalogue is read far more
-- than it is written, so the extra write cost is small; at the demo's size the planner will not need it.
create index catalog_item_browse on catalog_item (item_type, title, id);

-- 7. Check the result before committing.
do $$
begin
    if (select count(*) from catalog_item) <> (select count(*) from book) + (select count(*) from journal) then
        raise exception 'Migration check failed: catalog_item does not match book plus journal';
    end if;
    if exists (select 1 from licence l where not exists (select 1 from catalog_item i where i.id = l.item_id)) then
        raise exception 'Migration check failed: a licence has no catalog item';
    end if;
end $$;
