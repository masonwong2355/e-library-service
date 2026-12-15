-- Changes the content from one PDF per book or article to one image per page, so that a reader is sent a page at a
-- time and every page is authorised on its own. A complete document is never sent, so a reader cannot borrow, copy
-- the whole file and return it.
--
-- The database holds only a reference: a relative object prefix, the number of pages, and the image format. The
-- file of page n is found by the prefix, a zero-padded page number and the format's extension, for example
-- books/<id>/v1/page-0003.webp, so there is no row per page.
--
-- Nothing is thrown away. The text from before V5 stays in legacy_content, and the PDF reference that V5 added is kept
-- under a legacy name. The application reads neither. A row with no page content yet cannot be read until its pages
-- are prepared and its three new columns are set (the migration prints their ids).

-- 1. V5's PDF reference becomes legacy. Its rules go with it: the new columns carry the rules from here on.
alter table book    drop constraint book_object_key_relative, drop constraint book_content_type_pdf,
                    drop constraint book_content_reference_complete;
alter table article drop constraint article_object_key_relative, drop constraint article_content_type_pdf,
                    drop constraint article_content_reference_complete;
alter table book    rename column object_key to legacy_object_key;
alter table book    rename column content_type to legacy_content_type;
alter table article rename column object_key to legacy_object_key;
alter table article rename column content_type to legacy_content_type;

-- 2. The page reference. All three are set together, or none are.
alter table book    add column object_prefix varchar(1024), add column total_pages integer, add column page_format varchar(20);
alter table article add column object_prefix varchar(1024), add column total_pages integer, add column page_format varchar(20);

-- 3. The sample catalogue gets the pages shipped in sample-content/. Only the rows that V5 pointed at a sample file
--    are converted, so a book or article someone wrote for real is never pointed at a sample page by mistake. The
--    page counts are those of the shipped files; SampleContentTest checks them against the files themselves.
update book b
set object_prefix = 'books/' || b.item_id || '/v1', page_format = 'WEBP', total_pages = s.pages
from (values ('10000000-0000-4000-8000-000000000001'::uuid, 7), ('10000000-0000-4000-8000-000000000002', 8),
             ('10000000-0000-4000-8000-000000000003', 6), ('10000000-0000-4000-8000-000000000004', 8),
             ('10000000-0000-4000-8000-000000000005', 7), ('10000000-0000-4000-8000-000000000006', 6),
             ('10000000-0000-4000-8000-000000000007', 5), ('10000000-0000-4000-8000-000000000008', 7)) as s (id, pages)
where b.item_id = s.id
  and b.legacy_object_key = 'books/' || b.item_id || '/v1/content.pdf';

-- An article's folder is named by its position among its journal's sample articles, because the sample articles' ids
-- are generated when a database is created and so differ from one installation to the next.
update article a
set object_prefix = regexp_replace(a.legacy_object_key, '/content\.pdf$', ''), page_format = 'WEBP', total_pages = s.pages
from (values (1, 1, 4), (1, 2, 2), (1, 3, 3),
             (2, 1, 2), (2, 2, 3), (2, 3, 4),
             (3, 1, 3), (3, 2, 4), (3, 3, 2),
             (4, 1, 4), (4, 2, 2), (4, 3, 3),
             (5, 1, 2), (5, 2, 3), (5, 3, 4),
             (6, 1, 3), (6, 2, 4), (6, 3, 2)) as s (journal_n, position, pages)
where a.journal_id = ('20000000-0000-4000-8000-' || lpad(s.journal_n::text, 12, '0'))::uuid
  and a.legacy_object_key = 'journals/' || a.journal_id || '/articles/' || s.position || '/v1/content.pdf';

-- 4. Say plainly what was not converted. Their old text, and any PDF reference, are kept in the legacy columns.
do $$
declare
    books    text;
    articles text;
begin
    select string_agg(item_id::text, ', ') into books    from book    where object_prefix is null;
    select string_agg(id::text, ', ')      into articles from article where object_prefix is null;
    if books is not null then
        raise notice 'Books with no page content yet (old content kept in the legacy columns): %', books;
    end if;
    if articles is not null then
        raise notice 'Articles with no page content yet (old content kept in the legacy columns): %', articles;
    end if;
end $$;

-- 5. The database refuses a malformed reference, whatever wrote it. The prefix must be a plain relative path: it starts
--    with a letter or digit (so not "/" and not "."), uses only letters, digits and . _ - /, and has no empty, "." or
--    ".." segment and no trailing slash. Pages are numbered from 1 and the file name has four digits, hence 9999.
alter table book add constraint book_object_prefix_relative
    check (object_prefix is null or (object_prefix ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
                                     and object_prefix !~ '//' and object_prefix !~ '/$' and object_prefix !~ '(^|/)\.\.?(/|$)'));
alter table book add constraint book_total_pages_range check (total_pages is null or (total_pages > 0 and total_pages <= 9999));
alter table book add constraint book_page_format_supported check (page_format is null or page_format in ('WEBP', 'PNG'));
alter table book add constraint book_page_content_complete
    check ((object_prefix is null) = (total_pages is null) and (object_prefix is null) = (page_format is null));

alter table article add constraint article_object_prefix_relative
    check (object_prefix is null or (object_prefix ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
                                     and object_prefix !~ '//' and object_prefix !~ '/$' and object_prefix !~ '(^|/)\.\.?(/|$)'));
alter table article add constraint article_total_pages_range check (total_pages is null or (total_pages > 0 and total_pages <= 9999));
alter table article add constraint article_page_format_supported check (page_format is null or page_format in ('WEBP', 'PNG'));
alter table article add constraint article_page_content_complete
    check ((object_prefix is null) = (total_pages is null) and (object_prefix is null) = (page_format is null));
