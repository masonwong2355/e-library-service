-- Moves the actual content out of the database and into files. The database keeps only a reference: a relative
-- object key and the content type. The file itself is found, at read time, under a configured storage root.
--
-- Nothing is thrown away. The old text columns are renamed to legacy_content and kept, so the migration can be checked
-- and, if it must be, undone by hand. The application no longer reads them. Dropping them is a later, separate step,
-- once every row that matters has a file (see the notice this migration prints for rows that do not).
--
-- Object keys are relative and never contain a path, a host or a signed URL. Moving to another store later (for
-- example S3) means moving the files, not changing the rows.

-- 1. The reference. Both are null until a file is attached.
alter table book    add column object_key varchar(512), add column content_type varchar(100);
alter table article add column object_key varchar(512), add column content_type varchar(100);

-- 2. Keep the old text.
alter table book    rename column content to legacy_content;
alter table book    alter column legacy_content drop not null;
alter table article rename column content to legacy_content;
alter table article alter column legacy_content drop not null;

-- 3. The sample catalogue gets the keys of the sample files shipped in sample-content/. A row is "sample" only if its
--    text is exactly the placeholder the sample data was created with, so a book or article that someone has written
--    for real is never pointed at a sample file by mistake.
--    A book's file is named by its id. An article's file is named by its position among the sample articles of its
--    journal, because the sample articles' ids are generated when the database is first created and so differ from
--    one installation to the next, while their order in a journal does not.
update book b
set object_key = 'books/' || b.item_id || '/v1/content.pdf', content_type = 'application/pdf'
from catalog_item i
where i.id = b.item_id
  and b.legacy_content = 'Sample content of ' || i.title
      || E'.\n\nThis stands in for the licensed file. It is only served to a reader with an active loan.';

update article a
set object_key = 'journals/' || a.journal_id || '/articles/' || n.position || '/v1/content.pdf',
    content_type = 'application/pdf'
from (select id, row_number() over (partition by journal_id order by start_page, id) as position
      from article
      where legacy_content = 'Sample article text. This stands in for the licensed file and is only served to a reader with an active loan.') n
where n.id = a.id;

-- 4. Say plainly what was not converted. These rows keep their text in legacy_content and have no file yet, so they
--    cannot be read until one is attached (set object_key and content_type).
do $$
declare
    books    text;
    articles text;
begin
    select string_agg(item_id::text, ', ') into books    from book    where object_key is null;
    select string_agg(id::text, ', ')      into articles from article where object_key is null;
    if books is not null then
        raise notice 'Books with no content file yet (text kept in legacy_content): %', books;
    end if;
    if articles is not null then
        raise notice 'Articles with no content file yet (text kept in legacy_content): %', articles;
    end if;
end $$;

-- 5. The database refuses a key that is not a plain relative key, whatever wrote it: it must start with a letter or
--    digit (so not "/" and not "."), use only letters, digits and . _ - /, have no empty or "." or ".." segments and no trailing slash, and
--    be paired with a supported content type.
alter table book add constraint book_object_key_relative
    check (object_key is null or (object_key ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
                                  and object_key !~ '//' and object_key !~ '/$' and object_key !~ '(^|/)\.\.?(/|$)'));
alter table book add constraint book_content_type_pdf check (content_type is null or content_type = 'application/pdf');
alter table book add constraint book_content_reference_complete check ((object_key is null) = (content_type is null));

alter table article add constraint article_object_key_relative
    check (object_key is null or (object_key ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
                                  and object_key !~ '//' and object_key !~ '/$' and object_key !~ '(^|/)\.\.?(/|$)'));
alter table article add constraint article_content_type_pdf check (content_type is null or content_type = 'application/pdf');
alter table article add constraint article_content_reference_complete check ((object_key is null) = (content_type is null));
